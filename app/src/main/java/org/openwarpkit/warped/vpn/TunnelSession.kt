package org.openwarpkit.warped.vpn

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.openwarpkit.warped.R
import org.openwarpkit.warped.VpnStatus
import org.openwarpkit.warped.engine.AetherEngine
import org.openwarpkit.warped.engine.EngineSnapshot
import org.openwarpkit.warped.engine.EngineState
import org.openwarpkit.warped.engine.NativeBinding
import org.openwarpkit.warped.model.Carrier
import org.openwarpkit.warped.model.ExitLocation
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.Noise
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.validationError
import org.openwarpkit.warped.subscription.HandshakeHelper
import org.openwarpkit.warped.subscription.SubscriptionError
import org.openwarpkit.warped.subscription.SubscriptionException
import org.openwarpkit.warped.subscription.XrayHandshakeHelper

internal class TunnelFailure(val stringId: Int) : Exception()

internal val WarpProfile.startupTimeout
    get() = if (handshake == Handshake.SUBSCRIPTION) 60.seconds else 6.minutes

internal fun WarpProfile.alternateHandshakeGateway(): WarpProfile? =
    if (
        handshake == Handshake.SUBSCRIPTION &&
            protocol == Protocol.MASQUE_H3 &&
            endpoint.isBlank() &&
            team.isBlank()
    )
        copy(endpoint = "162.159.198.1:4500")
    else null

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

internal class TunnelSession(
    private val route: Route,
    private val bridge: TunnelForwarder,
    private val base: File,
    private val libraries: String,
    private val engine: AetherEngine = AetherEngine(),
    private val helper: HandshakeHelper = XrayHandshakeHelper(udpHandoff = NativeBinding.available),
    private val lookup: (suspend (Int) -> ExitLocation)? = null,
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
        var location: Deferred<ExitLocation>? = null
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
                    } catch (e: SubscriptionException) {
                        if (e.reason == SubscriptionError.UNSUPPORTED_SERVER) {
                            throw TunnelFailure(R.string.warped_unsupported_server)
                        }
                        throw TunnelFailure(R.string.warped_proxy_failed)
                    }
                } else null

            currentCoroutineContext().ensureActive()
            val loopback = InetAddress.getByName("127.0.0.1")
            val port = ServerSocket(0, 1, loopback).use { it.localPort }
            val plan = profile.plan(port, directory, libraries, url, reconnect = history.begin())
            val udpHandoff = proxyActive && helper.udpHandoff
            var alternate = if (udpHandoff) profile.alternateHandshakeGateway() else null
            handle = engine.start(plan.arguments, plan.manual, udpHandoff)
            val started = TimeSource.Monotonic.markNow()
            while (true) {
                currentCoroutineContext().ensureActive()
                val snapshot = engine.poll(checkNotNull(handle))
                currentCoroutineContext().ensureActive()
                val transition =
                    snapshot.transition(profile.handshake != Handshake.DIRECT, forwarding)
                val elapsed = started.elapsedNow()
                if (
                    alternate != null &&
                        !forwarding &&
                        elapsed < profile.startupTimeout &&
                        ((transition == Transition.WAIT && elapsed >= 20.seconds) ||
                            (transition == Transition.FAIL &&
                                snapshot.error in
                                    setOf("CORE_HANDOFF", "CORE_NO_ENDPOINT", "CORE_MASQUE")))
                ) {
                    val retry = alternate.plan(port, directory, libraries, url)
                    alternate = null
                    val previous = handle
                    handle = null
                    stopAttempt(previous, proxyActive = false)
                    currentCoroutineContext().ensureActive()
                    handle = engine.start(retry.arguments, retry.manual, udpHandoff)
                    continue
                }
                when (transition) {
                    Transition.FAIL -> {
                        if (forwarding) return
                        throw TunnelFailure(profile.startupError(snapshot.error))
                    }
                    Transition.RESTART -> return
                    Transition.WAIT -> {
                        if (elapsed >= profile.startupTimeout)
                            throw TunnelFailure(profile.startupError())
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
                            location = lookup?.let { resolve ->
                                CoroutineScope(currentCoroutineContext()).async { resolve(port) }
                            }
                        }
                        val (sent, received) = bridge.counters()
                        currentCoroutineContext().ensureActive()
                        val exit = location?.takeIf { it.isCompleted }?.await()
                        report(VpnStatus(profile.id, Phase.CONNECTED, sent, received, exit))
                        delay(750)
                    }
                }
            }
        } finally {
            location?.cancel()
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
