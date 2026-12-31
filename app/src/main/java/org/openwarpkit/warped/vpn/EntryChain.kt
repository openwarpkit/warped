package org.openwarpkit.warped.vpn

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.openwarpkit.warped.engine.AetherEngine
import org.openwarpkit.warped.engine.entryCapacity
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.subscription.HandshakeHelper
import org.openwarpkit.warped.subscription.XrayHandshakeHelper

internal class EntrySlots(capacity: Int) {
    private val occupied = BooleanArray(capacity)

    @Synchronized
    fun acquire(): Int {
        val index = occupied.indexOf(false)
        if (index < 0) throw EntryException(EntryError.UNAVAILABLE)
        occupied[index] = true
        return index
    }

    @Synchronized
    fun release(index: Int) {
        check(occupied[index])
        occupied[index] = false
    }

    companion object {
        val shared by lazy { EntrySlots(entryCapacity) }
    }
}

internal class EntryChain(
    private val plan: EntryPlan,
    private val base: File,
    private val libraries: String,
    private val entryEngine: ((Int) -> AetherEngine)?,
    private val helper: HandshakeHelper = XrayHandshakeHelper(udpHandoff = true),
    private val slots: EntrySlots = EntrySlots.shared,
    private val clock: TimeSource = TimeSource.Monotonic,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private class Active(val slot: Int, val engine: AetherEngine, val profile: WarpProfile) {
        var port = 0
        var handle: Long? = null
        var references = 1
        var ready = false

        fun closeSession() {
            val id = handle ?: return
            ready = false
            handle = null
            try {
                engine.stop(id)
            } finally {
                engine.release(id)
            }
        }
    }

    private val active = linkedMapOf<String, Active>()
    private var started = false
    private var stopped = false
    private var temporary: String? = null
    private val psiphon = PsiphonEntry()

    suspend fun psiphonProxy(profile: WarpProfile, directory: File): String? =
        if (profile.handshake == Handshake.PSIPHON && temporary != null)
            psiphon.start(profile.region, checkNotNull(handshakePort), directory, libraries)
        else null

    var permanentPort: Int? = null
        private set

    var handshakePort: Int? = null
        private set

    suspend fun start() {
        check(!started && !stopped)
        started = true
        plan.error?.let { throw EntryException(it) }
        if (!plan.required) return
        if (entryEngine == null) throw EntryException(EntryError.UNAVAILABLE)
        try {
            withContext(Dispatchers.IO) {
                permanentPort = plan.permanentId?.let { acquire(it) }
                temporary = plan.temporaryId
                handshakePort = temporary?.let { acquire(it) } ?: permanentPort
                checkAlive()
            }
        } catch (failure: Throwable) {
            try {
                stop()
            } catch (cleanup: Throwable) {
                failure.addSuppressed(cleanup)
            }
            when (failure) {
                is CancellationException,
                is EntryException -> throw failure
                is LinkageError -> throw EntryException(EntryError.UNAVAILABLE)
                is Exception -> throw EntryException(EntryError.FAILED)
                else -> throw failure
            }
        }
    }

    private suspend fun acquire(id: String): Int {
        currentCoroutineContext().ensureActive()
        active[id]?.let {
            if (!it.ready) throw EntryException(EntryError.CYCLE)
            it.references++
            return it.port
        }
        val node = plan.nodes[id] ?: throw EntryException(EntryError.MISSING)
        val parent = node.profile.entryProfileId?.let { acquire(it) }
        val through = node.temporaryId?.let { acquire(it) } ?: parent
        checkAlive()
        val slot = slots.acquire()
        val entry =
            try {
                Active(slot, checkNotNull(entryEngine)(slot), node.profile)
            } catch (error: Throwable) {
                slots.release(slot)
                if (error is CancellationException) throw error
                if (error is Exception) throw EntryException(EntryError.UNAVAILABLE)
                throw error
            }
        active[id] = entry
        val directory = File(File(base, id), "entry-$slot")
        check(directory.isDirectory || directory.mkdirs())
        val localPsiphon = PsiphonEntry()
        val helperUrl =
            when (node.profile.handshake) {
                Handshake.SUBSCRIPTION ->
                    helper.start(
                        node.server ?: throw EntryException(EntryError.MISSING),
                        through,
                    )
                Handshake.PROXY -> parent?.let { helper.startProxy(node.profile.proxyUrl, it) }
                else -> null
            }
        try {
            currentCoroutineContext().ensureActive()
            entry.port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
            check(entry.port != parent && entry.port != through)
            val proxy =
                if (node.profile.handshake == Handshake.PSIPHON && node.temporaryId != null)
                    localPsiphon.start(
                        node.profile.region,
                        checkNotNull(through),
                        directory,
                        libraries,
                    )
                else helperUrl
            connect(entry, directory, parent, proxy)
        } finally {
            localPsiphon.stop()
            if (helperUrl != null) withContext(NonCancellable) { helper.stop() }
        }
        currentCoroutineContext().ensureActive()
        node.temporaryId?.let { release(it) }
        return entry.port
    }

    private suspend fun connect(
        entry: Active,
        directory: File,
        upstreamPort: Int?,
        helperUrl: String?,
    ) {
        val profile = entry.profile
        val assisted = profile.handshake != Handshake.DIRECT
        val udp =
            helperUrl != null &&
                helper.udpHandoff &&
                (profile.handshake != Handshake.PSIPHON || upstreamPort != null)
        fun open(target: WarpProfile): Long {
            val launch =
                target.plan(
                    entry.port,
                    directory,
                    libraries,
                    helperUrl,
                    upstreamPort = upstreamPort,
                )
            return entry.engine.start(launch.arguments, launch.manual, udp)
        }
        val primary = profile.initialHandshakeGateway(udp)
        var retry = if (udp) primary.alternateHandshakeGateway() else null
        val progress = HandoffProgress(upstreamPort != null)
        entry.handle = open(primary)
        val start = clock.markNow()
        while (true) {
            currentCoroutineContext().ensureActive()
            checkAlive()
            val snapshot = entry.engine.poll(checkNotNull(entry.handle))
            snapshot.event?.let(progress::observe)
            val transition = snapshot.transition(assisted, false)
            val elapsed = start.elapsedNow()
            if (transition == Transition.FORWARD) {
                entry.ready = true
                return
            }
            if (elapsed >= profile.startupTimeout) throw EntryException(EntryError.TIMEOUT)
            if (retry != null && progress.retryGateway(snapshot, elapsed)) {
                entry.closeSession()
                currentCoroutineContext().ensureActive()
                entry.handle = open(retry)
                retry = null
                continue
            }
            if (transition != Transition.WAIT) throw EntryException(EntryError.FAILED)
            pause(200)
        }
    }

    fun checkAlive() {
        if (stopped && plan.required) throw EntryException(EntryError.DISCONNECTED)
        for (entry in active.values) {
            if (!entry.ready) continue
            val state = entry.engine.poll(checkNotNull(entry.handle))
            if (
                state.transition(entry.profile.handshake != Handshake.DIRECT, true) !=
                    Transition.FORWARD
            )
                throw EntryException(EntryError.DISCONNECTED)
        }
    }

    suspend fun releaseHandshake() {
        psiphon.stop()
        val id = temporary ?: return
        withContext(NonCancellable + Dispatchers.IO) {
            temporary = null
            handshakePort = permanentPort
            release(id)
        }
    }

    private fun release(id: String) {
        val entry = checkNotNull(active[id])
        if (--entry.references > 0) return
        active.remove(id)
        close(entry)
        entry.profile.entryProfileId?.let { release(it) }
    }

    private fun close(entry: Active) {
        try {
            entry.closeSession()
        } catch (_: Exception) {
            throw EntryException(EntryError.CLEANUP)
        } finally {
            slots.release(entry.slot)
        }
    }

    suspend fun stop() {
        if (stopped) return
        stopped = true
        psiphon.stop()
        temporary = null
        permanentPort = null
        handshakePort = null
        if (active.isEmpty()) return
        withContext(NonCancellable + Dispatchers.IO) {
            var first: Throwable? = null
            for (entry in active.values.toList().asReversed()) {
                try {
                    close(entry)
                } catch (failure: Throwable) {
                    if (first == null) first = failure else first.addSuppressed(failure)
                }
            }
            active.clear()
            first?.let { throw it }
        }
    }
}
