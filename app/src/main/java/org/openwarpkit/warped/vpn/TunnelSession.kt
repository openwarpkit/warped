package org.openwarpkit.warped.vpn

import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.openwarpkit.warped.R
import org.openwarpkit.warped.VpnStatus
import org.openwarpkit.warped.control.ConnectionLog
import org.openwarpkit.warped.engine.AetherEngine
import org.openwarpkit.warped.engine.EngineSnapshot
import org.openwarpkit.warped.engine.EngineState
import org.openwarpkit.warped.engine.NativeBinding
import org.openwarpkit.warped.model.Carrier
import org.openwarpkit.warped.model.ExitLocation
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.MASQUE_HANDOFF_PEER
import org.openwarpkit.warped.model.Noise
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.automaticHandoff
import org.openwarpkit.warped.model.preferredEndpoint
import org.openwarpkit.warped.model.validationError
import org.openwarpkit.warped.subscription.HandshakeHelper
import org.openwarpkit.warped.subscription.SubscriptionError
import org.openwarpkit.warped.subscription.SubscriptionException
import org.openwarpkit.warped.subscription.XrayHandshakeHelper

internal class TunnelFailure(val stringId: Int) : Exception()

internal val WarpProfile.startupTimeout
    get() = if (handshake == Handshake.SUBSCRIPTION) 60.seconds else 6.minutes

private const val SECONDARY_HANDOFF_PEER = "162.159.199.1:4500"

internal fun WarpProfile.initialHandshakeGateway(
    udpHandoff: Boolean,
    previous: String? = null,
): WarpProfile =
    if (udpHandoff && automaticHandoff) {
        val peer = if (previous == SECONDARY_HANDOFF_PEER) previous else preferredEndpoint
        copy(endpoint = peer, generatedEndpoint = true)
    } else this

internal fun WarpProfile.alternateHandshakeGateway(): WarpProfile? =
    if (automaticHandoff)
        copy(
            endpoint =
                if (endpoint == MASQUE_HANDOFF_PEER) SECONDARY_HANDOFF_PEER
                else MASQUE_HANDOFF_PEER,
        )
    else null

internal class HandoffProgress(private val throughEntry: Boolean) {
    var switching = false
        private set

    private var failed = false

    fun observe(code: String): String {
        when (code) {
            "HANDSHAKE_REPLY" -> switching = true
            "HANDOFF_FAILED" -> {
                switching = false
                failed = true
                if (throughEntry) return "ENTRY_HANDOFF_FAILED"
            }
            "HANDSHAKE",
            "CORE_MASQUE",
            "GATEWAY_TIMEOUT" -> switching = false
        }
        return code
    }

    fun retryGateway(snapshot: EngineSnapshot, elapsed: kotlin.time.Duration): Boolean =
        when (snapshot.state) {
            EngineState.FAILED ->
                snapshot.error in setOf("CORE_HANDOFF", "CORE_NO_ENDPOINT", "CORE_MASQUE")
            EngineState.STARTING ->
                !switching &&
                    (snapshot.event in
                        setOf(
                            "HANDOFF_FAILED",
                            "CORE_MASQUE",
                            "GATEWAY_TIMEOUT",
                            "NO_ENDPOINT",
                        ) || elapsed >= 20.seconds)
            else -> false
        }

    fun message(default: Int): Int =
        when {
            !failed && !switching -> default
            throughEntry -> R.string.warped_entry_handoff_failed
            else -> R.string.warped_handoff_failed
        }
}

internal fun WarpProfile.startupError(code: String? = null): Int =
    if (
        handshake == Handshake.SUBSCRIPTION &&
            code in setOf(null, "CORE_HANDOFF", "CORE_MASQUE", "CORE_EXIT", "CORE_SOCKS")
    )
        R.string.warped_handshake_failed
    else carrier.startupError(code)

internal fun Carrier.startupError(coreError: String? = null): Int {
    if (coreError != null && coreError !in setOf("CORE_PSIPHON", "CORE_TOR", "CORE_EXIT")) {
        return R.string.warped_failed
    }
    return when (this) {
        Carrier.DIRECT -> R.string.warped_failed
        Carrier.PSIPHON -> R.string.warped_psiphon_failed
        Carrier.TOR -> R.string.warped_tor_failed
    }
}

internal interface TunnelForwarder {
    fun prepareReconnect()

    suspend fun forward(port: Int)

    fun counters(): Pair<Long, Long>

    fun stopForwarding()
}

internal enum class Transition {
    WAIT,
    FORWARD,
    RESTART,
    FAIL,
}

internal fun EngineSnapshot.transition(hasProxy: Boolean, alreadyForwarded: Boolean): Transition =
    when (state) {
        EngineState.STARTING -> if (alreadyForwarded) Transition.RESTART else Transition.WAIT
        EngineState.READY ->
            when {
                !hasProxy || handoffComplete -> Transition.FORWARD
                alreadyForwarded -> Transition.RESTART
                else -> Transition.WAIT
            }
        EngineState.RECONNECTING -> if (alreadyForwarded) Transition.RESTART else Transition.WAIT
        EngineState.FAILED,
        EngineState.STOPPED -> Transition.FAIL
    }

private val recoverableCoreErrors =
    setOf(
        null,
        "CORE_IO",
        "CORE_BUSY",
        "CORE_EXIT",
        "CORE_FAILED",
        "CORE_HANDOFF",
        "CORE_MASQUE",
        "CORE_NO_ENDPOINT",
        "CORE_PSIPHON",
        "CORE_SOCKS",
        "CORE_TOR",
        "CORE_WIREGUARD",
    )

private class WifiRecovery(private val clock: TimeSource) {
    private var connectedSince: TimeMark? = null
    private var retries = 0

    val retrying: Boolean
        get() = retries > 0 && connectedSince == null

    fun connected() {
        val since = connectedSince
        if (since == null) connectedSince = clock.markNow()
        else if (retries > 0 && since.elapsedNow() >= 1.minutes) retries = 0
    }

    fun nextDelay(failure: Exception): Long {
        if ((connectedSince == null && retries == 0) || retries >= 3) throw failure
        connectedSince = null
        return 1_000L shl retries++
    }
}

internal class TunnelSession(
    private val route: Route,
    private val bridge: TunnelForwarder?,
    private val base: File,
    private val libraries: String,
    private val engine: AetherEngine = AetherEngine(),
    private val helper: HandshakeHelper = XrayHandshakeHelper(udpHandoff = NativeBinding.available),
    private val lookup: (suspend (Int) -> ExitLocation)? = null,
    private val clock: TimeSource = TimeSource.Monotonic,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val isWifiAccessBlocked: () -> Boolean = { false },
    private val awaitWifiAccess: suspend () -> Unit = {},
    private val entryEngine: ((Int) -> AetherEngine)? = null,
    private val log: ConnectionLog? = null,
    private val report: (VpnStatus) -> Unit,
) {
    init {
        require((route.proxyPort == null) == (bridge != null))
    }

    private val profile = checkNotNull(route.profile)
    private var connectedGateway: String? = null

    private fun event(code: String) = log?.addForProfile(code, profile)

    suspend fun run() {
        if (profile.entryProfileId != route.entries.permanentId && route.entries.valid)
            throw EntryException(EntryError.MISSING)
        if (profile.validationError() != null) throw TunnelFailure(R.string.config_error)
        if (profile.noise == Noise.MANUAL && !AetherEngine.supportsManualNoise()) {
            throw TunnelFailure(R.string.warped_manual_unavailable)
        }
        val directory = File(base, profile.id)
        check(directory.isDirectory || directory.mkdirs())
        val history = GatewayHistory(directory, profile)
        val recovery = if (route.uplink.type == Transport.WIFI) WifiRecovery(clock) else null
        currentCoroutineContext().ensureActive()
        event("STARTING")
        report(VpnStatus(profile.id, Phase.STARTING))
        while (true) {
            currentCoroutineContext().ensureActive()
            val failure = attempt(directory, history, recovery)
            currentCoroutineContext().ensureActive()
            val wait = recovery?.nextDelay(failure) ?: 1_000L
            event("RECONNECTING")
            report(VpnStatus(profile.id, Phase.RECONNECTING))
            currentCoroutineContext().ensureActive()
            bridge?.prepareReconnect()
            pause(wait)
            if (recovery != null) {
                currentCoroutineContext().ensureActive()
                awaitWifiAccess()
            }
        }
    }

    private class InterruptedTunnel(val failure: Exception) : Exception(failure)

    private inline fun <T> tunnelOperation(block: () -> T): T =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (
                route.uplink.type != Transport.WIFI ||
                    (e !is IllegalStateException && e !is IOException) ||
                    e.suppressed.isNotEmpty()
            )
                throw e
            throw InterruptedTunnel(e)
        }

    private suspend fun attempt(
        directory: File,
        history: GatewayHistory,
        recovery: WifiRecovery?,
    ): Exception {
        fun blockedDuringRetry() = recovery?.retrying == true && isWifiAccessBlocked()

        val location = AtomicReference<ExitLocation?>()
        var lookupJob: Job? = null
        var connectedAt: TimeMark? = null
        var handle: Long? = null
        var forwarding = false
        var proxyActive = false
        var dnsFailureReported = false
        var exitFailureReported = false
        val chain = EntryChain(route.entries, base, libraries, entryEngine)
        try {
            if (route.entries.required) event("ENTRY_START")
            chain.start()
            if (route.entries.required) event("ENTRY_READY")
            currentCoroutineContext().ensureActive()
            val url =
                if (profile.handshake == Handshake.SUBSCRIPTION) {
                    val selected =
                        route.server ?: throw TunnelFailure(R.string.warped_select_server)
                    if (blockedDuringRetry()) return TunnelFailure(profile.startupError())
                    try {
                        event("XRAY_START")
                        helper.start(selected, chain.handshakePort).also { proxyActive = true }
                    } catch (e: SubscriptionException) {
                        if (e.reason == SubscriptionError.UNSUPPORTED_SERVER) {
                            throw TunnelFailure(R.string.warped_unsupported_server)
                        }
                        throw TunnelFailure(R.string.warped_proxy_failed)
                    }
                } else if (profile.handshake == Handshake.PROXY && chain.permanentPort != null) {
                    try {
                        event("XRAY_START")
                        helper
                            .startProxy(profile.proxyUrl, checkNotNull(chain.permanentPort))
                            .also { proxyActive = true }
                    } catch (_: SubscriptionException) {
                        throw TunnelFailure(R.string.warped_proxy_failed)
                    }
                } else chain.psiphonProxy(profile, directory)

            currentCoroutineContext().ensureActive()
            val loopback = InetAddress.getByName("127.0.0.1")
            val port =
                try {
                    ServerSocket(route.proxyPort ?: 0, 1, loopback).use { primary ->
                        route.localProxy?.secondaryPort?.let {
                            ServerSocket(it, 1, loopback).close()
                        }
                        primary.localPort
                    }
                } catch (failure: IOException) {
                    if (route.proxyPort != null)
                        throw TunnelFailure(R.string.warped_socks_bind_failed)
                    throw failure
                }
            val udpHandoff =
                helper.udpHandoff && (proxyActive || (url != null && chain.permanentPort != null))
            val primary = profile.initialHandshakeGateway(udpHandoff, connectedGateway)
            var gateway = primary.endpoint
            val plan =
                primary.plan(
                    port,
                    directory,
                    libraries,
                    url,
                    reconnect = history.begin(),
                    upstreamPort = chain.permanentPort,
                )
            var alternate = if (udpHandoff) primary.alternateHandshakeGateway() else null
            val progress = HandoffProgress(chain.permanentPort != null)
            if (blockedDuringRetry()) return TunnelFailure(profile.startupError())
            event("CORE_START")
            handle = engine.start(plan.arguments, plan.manual, udpHandoff, route.localProxy)
            if (!NativeBinding.available) event("HANDSHAKE")
            val started = clock.markNow()
            while (true) {
                currentCoroutineContext().ensureActive()
                val snapshot = tunnelOperation {
                    chain.checkAlive()
                    engine.poll(checkNotNull(handle))
                }
                if (snapshot.state == EngineState.FAILED) {
                    event(snapshot.error ?: "CORE_FAILED")
                    if (route.proxyPort != null && snapshot.error == "CORE_SOCKS")
                        throw TunnelFailure(R.string.warped_socks_bind_failed)
                } else if (snapshot.event != null) {
                    if (snapshot.event != "DNS_FAILED" || !dnsFailureReported) {
                        event(progress.observe(snapshot.event))
                    }
                    if (snapshot.event == "DNS_FAILED") dnsFailureReported = true
                }
                currentCoroutineContext().ensureActive()
                val transition =
                    snapshot.transition(profile.handshake != Handshake.DIRECT, forwarding)
                val elapsed = started.elapsedNow()
                if (
                    alternate != null &&
                        !forwarding &&
                        elapsed < profile.startupTimeout &&
                        progress.retryGateway(snapshot, elapsed)
                ) {
                    event("RETRY_GATEWAY")
                    val retry =
                        alternate.plan(
                            port,
                            directory,
                            libraries,
                            url,
                            upstreamPort = chain.permanentPort,
                        )
                    gateway = alternate.endpoint
                    alternate = null
                    val previous = handle
                    handle = null
                    stopAttempt(previous, proxyActive = false)
                    currentCoroutineContext().ensureActive()
                    if (blockedDuringRetry()) return TunnelFailure(profile.startupError())
                    handle =
                        engine.start(retry.arguments, retry.manual, udpHandoff, route.localProxy)
                    continue
                }
                when (transition) {
                    Transition.FAIL -> {
                        val message = profile.startupError(snapshot.error)
                        val failure =
                            TunnelFailure(
                                if (
                                    snapshot.error in
                                        setOf(null, "CORE_HANDOFF", "CORE_MASQUE", "CORE_EXIT")
                                )
                                    progress.message(message)
                                else message,
                            )
                        if (recovery == null) {
                            if (forwarding) return failure
                        } else if (snapshot.error in recoverableCoreErrors) return failure
                        throw failure
                    }
                    Transition.RESTART -> return TunnelFailure(R.string.warped_failed)
                    Transition.WAIT -> {
                        if (elapsed >= profile.startupTimeout) {
                            event("TIMEOUT")
                            val failure =
                                TunnelFailure(
                                    if (
                                        profile.handshake == Handshake.DIRECT &&
                                            profile.carrier == Carrier.DIRECT
                                    )
                                        R.string.warped_timeout
                                    else progress.message(profile.startupError()),
                                )
                            if (blockedDuringRetry()) return failure
                            throw failure
                        }
                        pause(200)
                    }
                    Transition.FORWARD -> {
                        if (proxyActive) {
                            helper.stop()
                            event("XRAY_STOP")
                            proxyActive = false
                            currentCoroutineContext().ensureActive()
                        }
                        if (!forwarding) {
                            event("HANDSHAKE_DONE")
                            chain.releaseHandshake()
                            if (
                                route.entries.temporaryId != null &&
                                    route.entries.temporaryId != route.entries.permanentId
                            )
                                event("ENTRY_RELEASED")
                            currentCoroutineContext().ensureActive()
                            if (bridge != null) {
                                event("FORWARDING")
                                try {
                                    tunnelOperation { bridge.forward(port) }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    event("VPN_START_FAILED")
                                    throw e
                                }
                            }
                            currentCoroutineContext().ensureActive()
                            forwarding = true
                            if (primary.automaticHandoff) connectedGateway = gateway
                            event("CONNECTED")
                            history.connected()
                            connectedAt = clock.markNow()
                            lookupJob = lookup?.let { resolve ->
                                CoroutineScope(currentCoroutineContext()).launch {
                                    val result =
                                        try {
                                            withTimeoutOrNull(25_000) { resolve(port) }
                                        } catch (_: Exception) {
                                            currentCoroutineContext().ensureActive()
                                            null
                                        }
                                    location.set(result ?: ExitLocation.Unavailable)
                                }
                            }
                        }
                        val (sent, received) =
                            if (bridge == null) snapshot.uploaded to snapshot.downloaded
                            else tunnelOperation { bridge.counters() }
                        currentCoroutineContext().ensureActive()
                        val exit = location.get()
                        if (exit == ExitLocation.Unavailable && !exitFailureReported) {
                            event("IP_FAILED")
                            exitFailureReported = true
                        }
                        val seconds = checkNotNull(connectedAt).elapsedNow().inWholeSeconds
                        report(
                            VpnStatus(profile.id, Phase.CONNECTED, sent, received, exit, seconds),
                        )
                        recovery?.connected()
                        pause(750)
                    }
                }
            }
        } catch (e: InterruptedTunnel) {
            if (e.failure is EntryException) event("ENTRY_" + e.failure.reason.name)
            else event("CORE_IO")
            return e.failure
        } finally {
            lookupJob?.cancel()
            try {
                stopAttempt(handle, proxyActive)
            } finally {
                chain.stop()
            }
        }
    }

    private suspend fun stopAttempt(handle: Long?, proxyActive: Boolean) {
        val caller = currentCoroutineContext()
        withContext(NonCancellable) {
            var failure: Throwable? = null
            suspend fun cleanup(action: suspend () -> Unit) {
                try {
                    action()
                } catch (error: Throwable) {
                    val first = failure
                    if (first == null) failure = error else first.addSuppressed(error)
                }
            }

            cleanup { bridge?.stopForwarding() }
            if (handle != null) {
                cleanup { engine.stop(handle) }
                cleanup { engine.release(handle) }
            }
            if (proxyActive)
                cleanup {
                    helper.stop()
                    event("XRAY_STOP")
                }
            caller.ensureActive()
            failure?.let { throw it }
        }
    }
}
