package org.openwarpkit.warped.vpn

import java.util.ArrayDeque
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.openwarpkit.warped.R
import org.openwarpkit.warped.VpnStatus
import org.openwarpkit.warped.engine.AetherEngine
import org.openwarpkit.warped.engine.EngineRequest
import org.openwarpkit.warped.engine.EngineSession
import org.openwarpkit.warped.engine.EngineSnapshot
import org.openwarpkit.warped.engine.EngineState
import org.openwarpkit.warped.model.Carrier
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.subscription.HandshakeHelper
import org.openwarpkit.warped.subscription.SubscriptionError
import org.openwarpkit.warped.subscription.SubscriptionException
import org.openwarpkit.warped.subscription.SubscriptionServer

class TunnelSessionTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = SubscriptionServer("one", "Test", "vless", "fixture")
    private val profile =
        WarpProfile(
            name = "WARP",
            handshake = Handshake.SUBSCRIPTION,
            subscriptionId = "source",
            serverId = server.id,
        )
    private val pending = EngineSnapshot(EngineState.READY)
    private val handedOff = pending.copy(handoffComplete = true)

    private inner class Lab(
        selected: WarpProfile = profile,
        source: SubscriptionServer? = server,
    ) : TunnelForwarder, HandshakeHelper {
        val states = ArrayDeque<EngineSnapshot>()
        val actions = mutableListOf<String>()
        val requests = mutableListOf<EngineRequest>()
        val statuses = mutableListOf<VpnStatus>()
        var cancelOn = ""
        var stopFailures = 0
        var startError: SubscriptionError? = null
        var helperStarts = 0
        var helperRunning = false
        override var udpHandoff = false
        private var forwarding = false
        private val route =
            Route(selected, source, Uplink(7, Transport.WIFI), emptySet(), false, false)
        private val engine = AetherEngine { request ->
            check(!forwarding)
            actions += "open"
            requests += request
            object : EngineSession {
                override fun poll(): EngineSnapshot =
                    states.removeFirst().also {
                        actions += if (it.handoffComplete) "confirmed" else it.state.name
                    }

                override fun stop() {
                    check(!forwarding)
                    actions += "stop"
                }

                override fun close() {
                    actions += "release"
                }
            }
        }

        private var reached: (VpnStatus) -> Unit = {}
        val session =
            TunnelSession(route, this, temp.root, temp.root.absolutePath, engine, this) {
                statuses += it
                reached(it)
            }

        override suspend fun start(server: SubscriptionServer): String {
            check(!helperRunning && !forwarding)
            assertEquals(this@TunnelSessionTest.server, server)
            startError?.let { throw SubscriptionException(it) }
            helperRunning = true
            helperStarts++
            actions += "startHelper"
            if (cancelOn == "start") currentCoroutineContext().cancel()
            return "socks5://user:pass$helperStarts@127.0.0.1:${15000 + helperStarts}"
        }

        override suspend fun stop() {
            check(helperRunning)
            actions += "stopHelper"
            if (stopFailures > 0) {
                stopFailures--
                throw SubscriptionException(SubscriptionError.ENGINE_FAILED)
            }
            helperRunning = false
            if (cancelOn == "stop") currentCoroutineContext().cancel()
        }

        override suspend fun forward(port: Int) {
            check(!forwarding && !helperRunning)
            assertEquals("127.0.0.1:$port", requests.last().bind)
            forwarding = true
            actions += "forward"
            if (cancelOn == "forward") currentCoroutineContext().cancel()
        }

        override fun counters(): Pair<Long, Long> {
            check(forwarding && !helperRunning)
            return 7L to 9L
        }

        override fun stopForwarding() {
            if (forwarding) actions += "detach"
            forwarding = false
        }

        override fun prepareReconnect() {
            check(!forwarding && !helperRunning)
            actions += "block"
        }

        suspend fun untilConnected(count: Int = 1) = coroutineScope {
            val done = CompletableDeferred<Unit>()
            reached = {
                if (statuses.count { status -> status.phase == Phase.CONNECTED } == count)
                    done.complete(Unit)
            }
            val job = launch { session.run() }
            try {
                withTimeout(6000) { done.await() }
            } finally {
                job.cancelAndJoin()
            }
            assertFalse(helperRunning)
            assertFalse(forwarding)
        }
    }

    @Test
    fun eachHttp3ModeWaitsForHandoffAndStopsTheProxyBeforeForwarding() = runBlocking {
        for (mode in listOf(Protocol.MASQUE_H3, Protocol.GOOL, Protocol.MIM)) {
            val lab = Lab(profile.copy(protocol = mode))
            lab.states.addAll(listOf(pending, handedOff))
            lab.untilConnected()
            assertEquals(
                listOf(
                    "startHelper",
                    "open",
                    "READY",
                    "confirmed",
                    "stopHelper",
                    "forward",
                    "detach",
                    "stop",
                    "release",
                ),
                lab.actions,
            )
            val request = lab.requests.single()
            assertEquals("socks5://user:pass1@127.0.0.1:15001", request.option("--handshake-via"))
            assertFalse("--upstream" in request.arguments || server.link in request.arguments)
            assertEquals(VpnStatus(profile.id, Phase.CONNECTED, 7L, 9L), lab.statuses.last())
        }
    }

    @Test
    fun successiveReadyPollsReuseTheForwarder() = runBlocking {
        val lab = Lab()
        lab.states.addAll(listOf(handedOff, handedOff))
        lab.untilConnected(2)
        assertEquals(1, lab.actions.count { it == "forward" })
        assertEquals(1, lab.actions.count { it == "stopHelper" })
    }

    @Test
    fun lossOfHandoffRequiresASeparateProxyAndFreshEngineBeforeResuming() = runBlocking {
        for (loss in listOf(pending, EngineSnapshot(EngineState.RECONNECTING))) {
            val lab = Lab()
            lab.states.addAll(listOf(handedOff, loss, handedOff))
            lab.untilConnected(2)
            assertEquals(
                listOf(Phase.STARTING, Phase.CONNECTED, Phase.RECONNECTING, Phase.CONNECTED),
                lab.statuses.map { it.phase },
            )
            assertEquals(2, lab.helperStarts)
            assertEquals(2, lab.actions.count { it == "release" })
            assertTrue(lab.actions.indexOf("release") < lab.actions.lastIndexOf("startHelper"))
            assertTrue(lab.actions.indexOf("detach") < lab.actions.indexOf("block"))
            assertTrue(lab.actions.indexOf("block") < lab.actions.lastIndexOf("startHelper"))
            val urls = lab.requests.map { checkNotNull(it.option("--handshake-via")) }
            assertEquals(2, urls.distinct().size)
            assertTrue(lab.requests.all { "--no-quick-reconnect" in it.arguments })
        }
    }

    @Test
    fun missingServerCannotFallBackToDirect() {
        val lab = Lab(source = null)
        val error = assertThrows(TunnelFailure::class.java) { runBlocking { lab.session.run() } }
        assertEquals(R.string.warped_select_server, error.stringId)
        assertTrue(lab.requests.isEmpty() && lab.actions.isEmpty())
    }

    @Test
    fun helperStartupErrorsDoNotStartAnEngineOrOpenTheTun() {
        val lab = Lab()
        lab.startError = SubscriptionError.ENGINE_FAILED
        val error = assertThrows(TunnelFailure::class.java) { runBlocking { lab.session.run() } }
        assertEquals(R.string.warped_proxy_failed, error.stringId)
        assertTrue(lab.requests.isEmpty() && lab.actions.isEmpty())
    }

    @Test
    fun unsupportedSubscriptionShowsServerErrorBeforeStartingTheCore() {
        val lab = Lab()
        lab.startError = SubscriptionError.UNSUPPORTED_SERVER
        val error = assertThrows(TunnelFailure::class.java) { runBlocking { lab.session.run() } }
        assertEquals(R.string.warped_unsupported_server, error.stringId)
        assertTrue(lab.requests.isEmpty() && lab.actions.isEmpty())
    }

    @Test
    fun carrierFailuresIdentifyTheSelectedServiceWithoutMislabelingOtherErrors() {
        for ((carrier, code, message) in
            listOf(
                Triple(Carrier.PSIPHON, "CORE_PSIPHON", R.string.warped_psiphon_failed),
                Triple(Carrier.TOR, "CORE_TOR", R.string.warped_tor_failed),
            )) {
            val candidate =
                WarpProfile(name = "WARP", protocol = Protocol.MASQUE_H2, carrier = carrier)
            val lab = Lab(candidate, null)
            lab.states.add(EngineSnapshot(EngineState.FAILED, error = code))
            val failure =
                assertThrows(TunnelFailure::class.java) { runBlocking { lab.session.run() } }
            assertEquals(message, failure.stringId)
            assertFalse("forward" in lab.actions)
            assertEquals(1, lab.actions.count { it == "release" })
            assertEquals(message, carrier.startupError())
            assertEquals(R.string.warped_failed, carrier.startupError("CORE_IDENTITY"))
        }
        assertEquals(R.string.warped_failed, Carrier.DIRECT.startupError("CORE_PSIPHON"))
    }

    @Test
    fun cleanupFailureDoesNotTurnAReplacedSessionIntoAFailedConnection() = runBlocking {
        val lab = Lab()
        lab.cancelOn = "start"
        lab.stopFailures = 1
        var result: Throwable? = null
        val job = launch {
            result = runCatching { lab.session.run() }.exceptionOrNull()
        }
        withTimeout(3000) { job.join() }
        assertTrue(result is CancellationException)
        assertTrue(job.isCancelled)
        assertFalse("forward" in lab.actions)
        assertTrue("stopHelper" in lab.actions)
    }

    @Test
    fun autoGatewayCanRetryOnceWithTheSameAuthenticatedHelper() = runBlocking {
        val lab = Lab()
        lab.udpHandoff = true
        lab.states.add(EngineSnapshot(EngineState.FAILED, error = "CORE_NO_ENDPOINT"))
        lab.states.add(handedOff)
        lab.untilConnected(1)
        assertEquals(2, lab.requests.size)
        assertTrue(lab.requests.all { it.udpHandoff })
        assertNull(lab.requests.first().option("--peer"))
        assertEquals(
            profile.alternateHandshakeGateway()?.endpoint,
            lab.requests.last().option("--peer"),
        )
        assertEquals(1, lab.requests.map { it.option("--handshake-via") }.distinct().size)
        assertEquals(1, lab.helperStarts)
        assertEquals(1, lab.actions.count { it == "stopHelper" })
        assertNull(profile.copy(team = "team").alternateHandshakeGateway())
        assertNull(profile.copy(endpoint = "192.0.2.1:443").alternateHandshakeGateway())
        assertNull(profile.copy(handshake = Handshake.DIRECT).alternateHandshakeGateway())
        assertNull(profile.copy(protocol = Protocol.MIM).alternateHandshakeGateway())
    }

    @Test
    fun subscriptionFailuresAreBoundedAndDoNotMislabelRegistrationProblems() {
        assertEquals(60L, profile.startupTimeout.inWholeSeconds)
        assertEquals(360L, WarpProfile().startupTimeout.inWholeSeconds)
        assertEquals(R.string.warped_handshake_failed, profile.startupError())
        assertEquals(R.string.warped_failed, profile.startupError("CORE_IDENTITY"))
        for (code in listOf("CORE_HANDOFF", "CORE_MASQUE", "CORE_EXIT")) {
            val lab = Lab()
            lab.states.add(EngineSnapshot(EngineState.FAILED, error = code))
            val problem =
                assertThrows(TunnelFailure::class.java) { runBlocking { lab.session.run() } }
            assertEquals(R.string.warped_handshake_failed, problem.stringId)
            assertFalse(lab.helperRunning)
            assertFalse("forward" in lab.actions)
            assertEquals(1, lab.requests.size)
        }
    }

    @Test
    fun terminalStateBeforeHandoffCleansUpWithoutForwarding() {
        for (state in listOf(EngineState.FAILED, EngineState.STOPPED)) {
            val lab = Lab()
            lab.states.add(EngineSnapshot(state))
            assertThrows(TunnelFailure::class.java) { runBlocking { lab.session.run() } }
            assertEquals(
                listOf("startHelper", "open", state.name, "stop", "release", "stopHelper"),
                lab.actions,
            )
            assertFalse(lab.helperRunning)
        }
    }

    @Test
    fun failedHelperShutdownIsRetriedDuringCleanupAndNeverOpensTheTun() {
        val lab = Lab()
        lab.stopFailures = 1
        lab.states.add(handedOff)
        assertThrows(SubscriptionException::class.java) { runBlocking { lab.session.run() } }
        assertFalse("forward" in lab.actions || lab.helperRunning)
        assertEquals(2, lab.actions.count { it == "stopHelper" })
        assertEquals(1, lab.actions.count { it == "release" })
    }

    @Test
    fun cancellationAtAnyHandoffBoundaryCannotPublishConnected() = runBlocking {
        for (point in listOf("start", "stop", "forward")) {
            val lab = Lab()
            lab.cancelOn = point
            lab.states.add(handedOff)
            val job = launch { lab.session.run() }
            withTimeout(3000) { job.join() }
            assertTrue(job.isCancelled)
            assertFalse(lab.helperRunning)
            assertEquals(listOf(Phase.STARTING), lab.statuses.map { it.phase })
            assertEquals(if (point == "start") 0 else 1, lab.actions.count { it == "release" })
            assertEquals(if (point == "forward") 1 else 0, lab.actions.count { it == "detach" })
            assertEquals(1, lab.actions.count { it == "stopHelper" })
        }
    }

    @Test
    fun directProtocolsNeverStartTheSubscriptionHelper() = runBlocking {
        for (mode in listOf(Protocol.MASQUE_H3, Protocol.MASQUE_H2, Protocol.WIREGUARD)) {
            val lab = Lab(WarpProfile(name = "WARP", protocol = mode), null)
            lab.states.add(pending)
            lab.untilConnected()
            assertEquals(0, lab.helperStarts)
            assertNull(lab.requests.single().option("--handshake-via"))
        }
    }
}
