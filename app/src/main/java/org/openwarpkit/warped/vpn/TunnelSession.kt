package org.openwarpkit.warped.vpn

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.openwarpkit.warped.R
import org.openwarpkit.warped.VpnStatus
import org.openwarpkit.warped.engine.AetherEngine
import org.openwarpkit.warped.engine.EngineSnapshot
import org.openwarpkit.warped.engine.EngineState
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.Noise
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.validationError
import org.openwarpkit.warped.subscription.HandshakeHelper
import org.openwarpkit.warped.subscription.SubscriptionException
import org.openwarpkit.warped.subscription.XrayHandshakeHelper

internal class TunnelFailure(val stringId: Int) : Exception()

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

internal class TunnelSession(
    private val route: Route,
    private val bridge: TunnelForwarder,
    private val base: File,
    private val libraries: String,
    private val engine: AetherEngine = AetherEngine(),
    private val helper: HandshakeHelper = XrayHandshakeHelper(),
    private val report: (VpnStatus) -> Unit,
) {
    private val profile = checkNotNull(route.profile)

    suspend fun run() {
        if (profile.validationError() != null) throw TunnelFailure(R.string.config_error)
        if (profile.noise == Noise.MANUAL && !AetherEngine.supportsManualNoise()) {
            throw TunnelFailure(R.string.warped_manual_unavailable)
        }
        val directory = File(base, profile.id)
        check(directory.isDirectory || directory.mkdirs())
        val history = GatewayHistory(directory, profile)
        currentCoroutineContext().ensureActive()
        report(VpnStatus(profile.id, Phase.STARTING))
        while (true) {
            currentCoroutineContext().ensureActive()
            attempt(directory, history)
            currentCoroutineContext().ensureActive()
            report(VpnStatus(profile.id, Phase.RECONNECTING))
            bridge.prepareReconnect()
            delay(1_000)
        }
    }

    private suspend fun attempt(directory: File, history: GatewayHistory) {
        var handle: Long? = null
        var forwarding = false
        var proxyActive = false
        try {
            val url =
                if (profile.handshake == Handshake.SUBSCRIPTION) {
                    val selected =
                        route.server ?: throw TunnelFailure(R.string.warped_select_server)
                    try {
                        helper.start(selected).also { proxyActive = true }
                    } catch (_: SubscriptionException) {
                        throw TunnelFailure(R.string.warped_proxy_failed)
                    }
                } else null

            currentCoroutineContext().ensureActive()
            val loopback = InetAddress.getByName("127.0.0.1")
            val port = ServerSocket(0, 1, loopback).use { it.localPort }
            val plan = profile.plan(port, directory, libraries, url, reconnect = history.begin())
            handle = engine.start(plan.arguments, plan.manual)
            val started = TimeSource.Monotonic.markNow()
            while (true) {
                currentCoroutineContext().ensureActive()
                val snapshot = engine.poll(handle)
                currentCoroutineContext().ensureActive()
                when (snapshot.transition(profile.handshake != Handshake.DIRECT, forwarding)) {
                    Transition.FAIL -> {
                        if (forwarding) return
                        throw TunnelFailure(R.string.warped_failed)
                    }
                    Transition.RESTART -> return
                    Transition.WAIT -> {
                        if (started.elapsedNow() > 6.minutes)
                            throw TunnelFailure(R.string.warped_failed)
                        delay(200)
                    }
                    Transition.FORWARD -> {
                        if (proxyActive) {
                            helper.stop()
                            proxyActive = false
                            currentCoroutineContext().ensureActive()
                        }
                        if (!forwarding) {
                            bridge.forward(port)
                            currentCoroutineContext().ensureActive()
                            forwarding = true
                            history.connected()
                        }
                        val (sent, received) = bridge.counters()
                        currentCoroutineContext().ensureActive()
                        report(VpnStatus(profile.id, Phase.CONNECTED, sent, received))
                        delay(750)
                    }
                }
            }
        } finally {
            stopAttempt(handle, proxyActive)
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

            cleanup { bridge.stopForwarding() }
            if (handle != null) {
                cleanup { engine.stop(handle) }
                cleanup { engine.release(handle) }
            }
            if (proxyActive) cleanup { helper.stop() }
            caller.ensureActive()
            failure?.let { throw it }
        }
    }
}
