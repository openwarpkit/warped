package org.openwarpkit.warped.vpn

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.ArrayDeque
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.openwarpkit.warped.R
import org.openwarpkit.warped.VpnStatus
import org.openwarpkit.warped.control.ConnectionCode
import org.openwarpkit.warped.control.ConnectionLog
import org.openwarpkit.warped.engine.AetherEngine
import org.openwarpkit.warped.engine.EngineRequest
import org.openwarpkit.warped.engine.EngineSession
import org.openwarpkit.warped.engine.EngineSnapshot
import org.openwarpkit.warped.engine.EngineState
import org.openwarpkit.warped.model.Carrier
import org.openwarpkit.warped.model.ExitLocation
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.LocalProxy
import org.openwarpkit.warped.model.Noise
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
        transport: Transport = Transport.WIFI,
        proxyPort: Int? = null,
        lookup: (suspend (Int) -> ExitLocation)? = null,
    ) : TunnelForwarder, HandshakeHelper {
        val states = ArrayDeque<EngineSnapshot>()
        val log = ConnectionLog()
        val actions = mutableListOf<String>()
        val requests = mutableListOf<EngineRequest>()
        val statuses = mutableListOf<VpnStatus>()
        val backoffs = mutableListOf<Long>()
        val clock = TestTimeSource()
        val wifiBlocked = MutableStateFlow(false)
        val waitingForWifi = CompletableDeferred<Unit>()
        var wifiChecks = 0
        var onHelperStart: (Int) -> Unit = {}
        var onPoll: (Int) -> Unit = {}
        var onForward: (Int) -> Unit = {}
        var onCounters: (Int) -> Unit = {}
        var onDetach: () -> Unit = {}
        var onBackoff: suspend () -> Unit = {}
        var cancelOn = ""
        var stopFailures = 0
        var startError: SubscriptionError? = null
        var helperStarts = 0
        var helperRunning = false
        override var udpHandoff = false
        private var forwarding = false
        private var polls = 0
        private var samples = 0
        private val done = CompletableDeferred<Unit>()
        private val route =
            Route(
                selected,
                source,
                Uplink(7, transport),
                emptySet(),
                false,
                false,
                localProxy = proxyPort?.let { LocalProxy(it) },
            )
        private val engine = AetherEngine { request ->
            check(!forwarding)
            actions += "open"
            requests += request
            object : EngineSession {
                override fun poll(): EngineSnapshot {
                    onPoll(++polls)
                    return states.removeFirst().also {
                        actions += if (it.handoffComplete) "confirmed" else it.state.name
                    }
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
            TunnelSession(
                route,
                if (proxyPort != null) null else this,
                temp.root,
                temp.root.absolutePath,
                engine,
                this,
                lookup = lookup,
                clock = clock,
                log = log,
                pause = { millis ->
                    currentCoroutineContext().ensureActive()
                    if (lookup != null) yield()
                    if (done.isCompleted) awaitCancellation()
                    if (millis >= 1_000) {
                        check(actions.last() == "block")
                        backoffs += millis
                        onBackoff()
                    }
                    clock += millis.milliseconds
                },
                isWifiAccessBlocked = { wifiBlocked.value },
                awaitWifiAccess = {
                    check(!forwarding && !helperRunning && actions.last() == "block")
                    check(requests.size == actions.count { it == "release" })
                    wifiChecks++
                    if (wifiBlocked.value) waitingForWifi.complete(Unit)
                    wifiBlocked.first { blocked -> !blocked }
                },
            ) {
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
            onHelperStart(helperStarts)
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
            onForward(requests.size)
            forwarding = true
            actions += "forward"
            if (cancelOn == "forward") currentCoroutineContext().cancel()
        }

        override fun counters(): Pair<Long, Long> {
            check(forwarding && !helperRunning)
            onCounters(++samples)
            return 7L * samples to 9L * samples
        }

        override fun stopForwarding() {
            if (!forwarding) return
            actions += "detach"
            forwarding = false
            onDetach()
        }

        override fun prepareReconnect() {
            check(!forwarding && !helperRunning)
            actions += "block"
        }

        suspend fun untilConnected(count: Int = 1) = coroutineScope {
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
    fun localProxyBindsTheConfiguredPortWithoutAttachingATun() = runBlocking {
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val lab = Lab(proxyPort = port)
        lab.states.addAll(listOf(pending, handedOff.copy(uploaded = 15, downloaded = 23)))
        lab.untilConnected()
        assertEquals("127.0.0.1:$port", lab.requests.single().bind)
        assertEquals(VpnStatus(profile.id, Phase.CONNECTED, 15L, 23L), lab.statuses.last())
        assertFalse(lab.actions.any { it in listOf("forward", "detach", "block") })
        assertEquals(listOf("stop", "release"), lab.actions.takeLast(2))
    }

    @Test
    fun occupiedProxyPortNeverSelectsAnotherOrLeavesAHelperRunning() = runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { occupied ->
            val lab = Lab(proxyPort = occupied.localPort)
            val error = runCatching { lab.session.run() }.exceptionOrNull()
            assertEquals(R.string.warped_socks_bind_failed, (error as TunnelFailure).stringId)
            assertTrue(lab.requests.isEmpty())
            assertFalse(lab.helperRunning)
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
    fun deadForwarderRestoresOnlyAfterANewHandoff() = runBlocking {
        val lab = Lab()
        lab.states.addAll(listOf(handedOff, handedOff, pending, handedOff))
        lab.onCounters = { if (it == 2) throw IllegalStateException() }
        lab.untilConnected(2)
        assertEquals(
            listOf(Phase.STARTING, Phase.CONNECTED, Phase.RECONNECTING, Phase.CONNECTED),
            lab.statuses.map { it.phase },
        )
        assertEquals(listOf(1_000L), lab.backoffs)
        assertEquals(
            listOf(
                "detach",
                "stop",
                "release",
                "block",
                "startHelper",
                "open",
                "READY",
                "confirmed",
                "stopHelper",
                "forward",
            ),
            lab.actions.dropWhile { it != "detach" }.take(10),
        )
        assertEquals(2, lab.requests.map { it.option("--handshake-via") }.distinct().size)
        assertTrue(lab.requests.all { "--no-quick-reconnect" in it.arguments })
    }

    @Test
    fun failedPollAndFailedForwarderRestartShareOneBudget() = runBlocking {
        val lab = Lab()
        lab.states.addAll(listOf(handedOff, handedOff, handedOff))
        lab.onPoll = { if (it == 2) throw IOException() }
        lab.onForward = { if (it == 2) throw IllegalStateException() }
        lab.untilConnected(2)
        assertEquals(listOf(1_000L, 2_000L), lab.backoffs)
        assertEquals(3, lab.actions.count { it == "release" })
        assertEquals(3, lab.actions.count { it == "stopHelper" })
        assertEquals(2, lab.actions.count { it == "forward" })
    }

    @Test
    fun interruptedRestartsKeepTheSelectedHelperAndReleaseEachCore() = runBlocking {
        val lab = Lab()
        lab.states.addAll(
            listOf(
                handedOff,
                EngineSnapshot(EngineState.FAILED, error = "CORE_EXIT"),
                EngineSnapshot(EngineState.FAILED, error = "CORE_HANDOFF"),
                EngineSnapshot(EngineState.STOPPED),
                handedOff,
            ),
        )
        lab.untilConnected(2)
        assertEquals(listOf(1_000L, 2_000L, 4_000L), lab.backoffs)
        assertEquals(4, lab.helperStarts)
        assertEquals(4, lab.actions.count { it == "release" })
        assertEquals(4, lab.actions.count { it == "stopHelper" })
        assertEquals(2, lab.actions.count { it == "forward" })
        assertTrue(lab.requests.all { it.handoff })
    }

    @Test
    fun reconnectPreservesDirectProxyAndPsiphonHandshakes() = runBlocking {
        val direct = WarpProfile(name = "WARP")
        val proxy = direct.copy(handshake = Handshake.PROXY, proxyUrl = "http://example.test:443")
        val psiphon = direct.copy(handshake = Handshake.PSIPHON, region = "DE")
        for ((selected, via) in listOf(direct to null, proxy to proxy.proxyUrl, psiphon to "DE")) {
            val lab = Lab(selected, null)
            lab.states.add(handedOff)
            lab.states.add(EngineSnapshot(EngineState.FAILED, error = "CORE_IO"))
            if (via != null) lab.states.add(pending)
            lab.states.add(handedOff)
            lab.untilConnected(2)
            assertEquals(listOf(via, via), lab.requests.map { it.option("--handshake-via") })
            assertEquals(via == null, "--quick-reconnect" in lab.requests.last().arguments)
            assertEquals(0, lab.helperStarts)
            assertEquals(2, lab.actions.count { it == "forward" })
        }
    }

    @Test
    fun shortConnectionsCannotResetTheRecoveryLimit() {
        val lab = Lab()
        repeat(4) {
            lab.states.add(handedOff)
            lab.states.add(EngineSnapshot(EngineState.RECONNECTING))
        }
        val failure = assertThrows(TunnelFailure::class.java) { runBlocking { lab.session.run() } }
        assertEquals(R.string.warped_failed, failure.stringId)
        assertEquals(listOf(1_000L, 2_000L, 4_000L), lab.backoffs)
        assertEquals(3, lab.statuses.count { it.phase == Phase.RECONNECTING })
        assertEquals(3, lab.wifiChecks)
        assertEquals(4, lab.actions.count { it == "detach" })
        assertEquals(4, lab.actions.count { it == "release" })
        assertFalse(lab.helperRunning)
    }

    @Test
    fun oneMinuteOfHealthyPollsRestoresTheRetryBudget() = runBlocking {
        val lab = Lab()
        lab.states.add(handedOff)
        lab.states.add(EngineSnapshot(EngineState.STOPPED))
        repeat(81) { lab.states.add(handedOff) }
        lab.states.add(EngineSnapshot(EngineState.STOPPED))
        lab.states.add(handedOff)
        lab.untilConnected(83)
        assertEquals(listOf(1_000L, 1_000L), lab.backoffs)
    }

    @Test
    fun initialForwarderAndCounterFailuresAreTerminal() {
        for (step in listOf("forward", "counters")) {
            val lab = Lab()
            lab.states.add(handedOff)
            val failure = IllegalStateException()
            if (step == "forward") lab.onForward = { throw failure }
            else lab.onCounters = { throw failure }
            val actual =
                assertThrows(IllegalStateException::class.java) {
                    runBlocking { lab.session.run() }
                }
            assertSame(failure, actual)
            assertEquals(listOf(Phase.STARTING), lab.statuses.map { it.phase })
            assertTrue(lab.backoffs.isEmpty())
            assertEquals(1, lab.actions.count { it == "release" })
        }
    }

    @Test
    fun configurationFailuresDuringRecoveryStopFurtherRetries() {
        for (code in listOf("CORE_CONFIG", "CORE_IDENTITY", "CORE_PERMISSION", "INVALID_HANDOFF")) {
            val lab = Lab()
            lab.states.addAll(
                listOf(handedOff, pending, EngineSnapshot(EngineState.FAILED, error = code)),
            )
            val failure =
                assertThrows(TunnelFailure::class.java) { runBlocking { lab.session.run() } }
            assertEquals(R.string.warped_failed, failure.stringId)
            assertEquals(listOf(1_000L), lab.backoffs)
            assertEquals(2, lab.actions.count { it == "release" })
            assertFalse(lab.helperRunning)
        }
    }

    @Test
    fun manualStopDuringBackoffCannotStartANewEngine() = runBlocking {
        val lab = Lab()
        lab.states.addAll(listOf(handedOff, EngineSnapshot(EngineState.STOPPED)))
        val waiting = CompletableDeferred<Unit>()
        lab.onBackoff = {
            waiting.complete(Unit)
            awaitCancellation()
        }
        val job = launch { lab.session.run() }
        withTimeout(3_000) { waiting.await() }
        job.cancelAndJoin()
        assertEquals(listOf("detach", "stop", "release", "block"), lab.actions.takeLast(4))
        assertEquals(1, lab.helperStarts)
        assertEquals(1, lab.requests.size)
        assertEquals(0, lab.wifiChecks)
        assertTrue(job.isCancelled)
    }

    @Test
    fun blockedWifiWaitsWithOnlyTheProtectedTunUntilAccessReturns() = runBlocking {
        val lab = Lab()
        lab.states.addAll(listOf(handedOff, pending, handedOff))
        lab.onBackoff = { lab.wifiBlocked.value = true }
        val job = launch { lab.untilConnected(2) }
        withTimeout(3_000) { lab.waitingForWifi.await() }
        assertEquals(Phase.RECONNECTING, lab.statuses.last().phase)
        assertEquals(listOf("detach", "stop", "release", "block"), lab.actions.takeLast(4))
        assertEquals(1, lab.helperStarts)
        assertEquals(1, lab.requests.size)
        lab.clock += profile.startupTimeout
        lab.wifiBlocked.value = false
        withTimeout(3_000) { job.join() }
        assertEquals(Phase.CONNECTED, lab.statuses.last().phase)
        assertEquals(listOf(1_000L), lab.backoffs)
        assertEquals(2, lab.helperStarts)
        assertTrue(lab.requests.all { it.handoff })
    }

    @Test
    fun manualStopWhileWifiIsBlockedCannotResumeOnWake() = runBlocking {
        val lab = Lab()
        lab.states.addAll(listOf(handedOff, pending))
        lab.onBackoff = { lab.wifiBlocked.value = true }
        val job = launch { lab.session.run() }
        withTimeout(3_000) { lab.waitingForWifi.await() }
        job.cancelAndJoin()
        lab.wifiBlocked.value = false
        assertTrue(job.isCancelled)
        assertEquals(1, lab.helperStarts)
        assertEquals(1, lab.requests.size)
        assertEquals("block", lab.actions.last())
    }

    @Test
    fun accessLostWhileStartingTheHelperStopsItWithoutOpeningTheCore() = runBlocking {
        val lab = Lab()
        lab.states.addAll(listOf(handedOff, pending, handedOff))
        lab.onHelperStart = { if (it == 2) lab.wifiBlocked.value = true }
        val job = launch { lab.untilConnected(2) }
        withTimeout(3_000) { lab.waitingForWifi.await() }
        assertEquals(listOf("startHelper", "stopHelper", "block"), lab.actions.takeLast(3))
        assertEquals(1, lab.requests.size)
        lab.wifiBlocked.value = false
        withTimeout(3_000) { job.join() }
        assertEquals(listOf(1_000L, 2_000L), lab.backoffs)
        assertEquals(3, lab.helperStarts)
        assertEquals(2, lab.requests.size)
    }

    @Test
    fun wifiBlockedDuringRetryStopsTheHelperBeforeWaitingForAccess() = runBlocking {
        for (alternate in listOf(false, true)) {
            val lab = Lab()
            lab.udpHandoff = alternate
            val lost =
                if (alternate) EngineSnapshot(EngineState.FAILED, error = "CORE_HANDOFF")
                else pending
            lab.states.addAll(listOf(handedOff, pending, lost, handedOff))
            lab.onPoll = {
                if (it == 3) {
                    lab.wifiBlocked.value = true
                    if (!alternate) lab.clock += profile.startupTimeout
                }
            }
            val job = launch { lab.untilConnected(2) }
            withTimeout(3_000) { lab.waitingForWifi.await() }
            assertEquals(listOf("stop", "release", "stopHelper", "block"), lab.actions.takeLast(4))
            assertEquals(2, lab.helperStarts)
            assertEquals(2, lab.requests.size)
            lab.wifiBlocked.value = false
            withTimeout(3_000) { job.join() }
            assertEquals(listOf(1_000L, 2_000L), lab.backoffs)
            assertEquals(3, lab.helperStarts)
            assertEquals(Phase.CONNECTED, lab.statuses.last().phase)
        }
    }

    @Test
    fun initialTimeoutAndUnblockedRetryTimeoutStayTerminal() {
        for (initial in listOf(true, false)) {
            val lab = Lab()
            if (!initial) lab.states.addAll(listOf(handedOff, pending))
            lab.states.add(pending)
            lab.onPoll = {
                if (lab.states.size == 1) {
                    lab.wifiBlocked.value = initial
                    lab.clock += profile.startupTimeout
                }
            }
            val error =
                assertThrows(TunnelFailure::class.java) {
                    runBlocking { withTimeout(3_000) { lab.session.run() } }
                }
            assertEquals(R.string.warped_handshake_failed, error.stringId)
            assertEquals(if (initial) 0 else 1, lab.wifiChecks)
            assertFalse(lab.helperRunning)
        }
    }

    @Test
    fun otherTransportsKeepTheirOriginalReconnectDelayWithoutWaitingForWifi() = runBlocking {
        val lab = Lab(transport = Transport.OTHER)
        lab.wifiBlocked.value = true
        lab.states.addAll(listOf(handedOff, pending, handedOff))
        lab.untilConnected(2)
        assertEquals(listOf(1_000L), lab.backoffs)
        assertEquals(0, lab.wifiChecks)
    }

    @Test
    fun cancelledCounterReadCannotStartRecovery() {
        val lab = Lab()
        lab.states.addAll(listOf(handedOff, handedOff))
        lab.onCounters = { if (it == 2) throw CancellationException() }
        assertThrows(CancellationException::class.java) { runBlocking { lab.session.run() } }
        assertTrue(lab.backoffs.isEmpty())
        assertEquals(listOf("detach", "stop", "release"), lab.actions.takeLast(3))
    }

    @Test
    fun failedWorkerCleanupPreventsASecondWorker() {
        val lab = Lab()
        lab.states.addAll(listOf(handedOff, handedOff))
        lab.onCounters = { if (it == 2) throw IllegalStateException() }
        val stopError = IllegalStateException()
        lab.onDetach = { throw stopError }
        val failure =
            assertThrows(IllegalStateException::class.java) { runBlocking { lab.session.run() } }
        assertTrue(generateSequence<Throwable>(failure) { it.cause }.any { it === stopError })
        assertEquals(listOf("detach", "stop", "release"), lab.actions.takeLast(3))
        assertTrue(lab.backoffs.isEmpty())
    }

    @Test
    fun failedRollbackDuringForwarderStartCannotBeRetried() {
        val lab = Lab()
        lab.states.addAll(listOf(handedOff, pending, handedOff))
        val failure = IllegalStateException().apply { addSuppressed(IOException()) }
        lab.onForward = { if (it == 2) throw failure }
        val actual =
            assertThrows(IllegalStateException::class.java) { runBlocking { lab.session.run() } }
        assertSame(failure, actual)
        assertEquals(listOf(1_000L), lab.backoffs)
        assertEquals(2, lab.actions.count { it == "release" })
    }

    @Test
    fun nonWifiCounterFailuresDoNotEnableRecovery() {
        for (transport in listOf(Transport.MOBILE, Transport.OTHER)) {
            val lab = Lab(transport = transport)
            lab.states.addAll(listOf(handedOff, handedOff))
            lab.onCounters = { if (it == 2) throw IllegalStateException() }
            assertThrows(IllegalStateException::class.java) { runBlocking { lab.session.run() } }
            assertEquals(1, lab.requests.size)
            assertTrue(lab.backoffs.isEmpty())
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
    fun metadataFailureDoesNotInterruptForwardingOrRestartHandshake() = runBlocking {
        for (failure in
            listOf<suspend (Int) -> ExitLocation>(
                { ExitLocation.Unavailable },
                { throw java.io.IOException("offline") },
                { throw CancellationException("lookup stopped") },
            )) {
            val lab = Lab(lookup = failure)
            lab.states.addAll(List(6) { handedOff })
            lab.untilConnected(5)
            val statuses = lab.statuses.filter { it.phase == Phase.CONNECTED }
            assertEquals(5, statuses.size)
            assertEquals(ExitLocation.Unavailable, statuses.last().exit)
            assertEquals(1, lab.log.events.value.count { it.code == ConnectionCode.IP_FAILED })
            assertTrue(
                statuses.zipWithNext().all { (a, b) ->
                    b.uploaded > a.uploaded && b.downloaded > a.downloaded
                },
            )
            assertEquals(3L, statuses.last().connectedSeconds)
            assertEquals(1, lab.requests.size)
            assertTrue(lab.backoffs.isEmpty())
        }
    }

    @Test
    fun generatedGatewayCanRetryButManualAddressIsPinned() = runBlocking {
        val generated = profile.copy(endpoint = "162.159.198.1:4500", generatedEndpoint = true)
        val lab = Lab(generated)
        lab.udpHandoff = true
        lab.states.add(EngineSnapshot(EngineState.FAILED, error = "CORE_HANDOFF"))
        lab.states.add(handedOff)
        lab.untilConnected()
        assertEquals(2, lab.requests.map { it.option("--peer") }.distinct().size)
        assertEquals(1, lab.helperStarts)
        assertNull(generated.copy(generatedEndpoint = false).alternateHandshakeGateway())
    }

    @Test
    fun automaticMasqueUsesThePreferredPeerWithoutChangingExplicitPeers() = runBlocking {
        val generated = profile.copy(endpoint = "162.159.199.80:8443", generatedEndpoint = true)
        val lab = Lab(generated)
        lab.udpHandoff = true
        lab.states.add(handedOff)
        lab.untilConnected()
        assertEquals("162.159.198.1:4500", lab.requests.single().option("--peer"))
        val pinned = generated.copy(generatedEndpoint = false)
        assertEquals(pinned, pinned.initialHandshakeGateway(true))
        assertNull(pinned.alternateHandshakeGateway())
        assertEquals(generated, generated.initialHandshakeGateway(false))
        val direct = generated.copy(handshake = Handshake.DIRECT)
        assertEquals(direct, direct.initialHandshakeGateway(true))
    }

    @Test
    fun reportedFailureSwitchesImmediatelyAndRecoveryKeepsTheWorkingPeer() = runBlocking {
        for (code in listOf("HANDOFF_FAILED", "CORE_MASQUE", "GATEWAY_TIMEOUT", "NO_ENDPOINT")) {
            val lab = Lab()
            lab.udpHandoff = true
            lab.states.addAll(
                listOf(
                    EngineSnapshot(EngineState.STARTING, event = code),
                    handedOff,
                    EngineSnapshot(EngineState.RECONNECTING),
                    handedOff,
                ),
            )
            lab.untilConnected(2)
            val peers = lab.requests.map { it.option("--peer") }
            assertEquals(3, peers.size)
            assertNotEquals(peers[0], peers[1])
            assertEquals(peers[1], peers[2])
            assertEquals(1, lab.log.events.value.count { it.code == ConnectionCode.RETRY_GATEWAY })
            assertEquals(2, lab.helperStarts)
            assertEquals(listOf(1000L), lab.backoffs)
        }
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
        assertEquals("162.159.198.1:4500", lab.requests.first().option("--peer"))
        assertEquals(
            profile.initialHandshakeGateway(true).alternateHandshakeGateway()?.endpoint,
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
    fun nativeSignalsNeverCarryProfileSecretsOrChangeTheWireGuardLabel() = runBlocking {
        for (noise in listOf(Noise.FIREWALL, Noise.OFF)) {
            val selected =
                WarpProfile(name = "private-profile", protocol = Protocol.WIREGUARD, noise = noise)
            val lab = Lab(selected, null)
            lab.states.add(EngineSnapshot(EngineState.STARTING, event = "SECRET"))
            lab.states.add(EngineSnapshot(EngineState.STARTING, event = "SCANNING"))
            lab.states.add(pending)
            lab.untilConnected()
            val events = lab.log.events.value
            assertTrue(events.any { it.code == ConnectionCode.FAILED })
            assertTrue(events.any { it.code == ConnectionCode.SCANNING })
            assertTrue(events.any { it.code == ConnectionCode.CONNECTED })
            assertTrue(
                events.all {
                    it.protocol == Protocol.WIREGUARD && it.obfuscated == (noise != Noise.OFF)
                },
            )
            assertFalse(lab.log.export().contains("SECRET"))
            assertFalse(lab.log.export().contains(selected.name))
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

    @Test
    fun replyDuringGatewayRetryWindowDoesNotInterruptMigration() = runBlocking {
        val lab = Lab()
        lab.udpHandoff = true
        lab.states.addAll(
            listOf(
                EngineSnapshot(EngineState.STARTING, event = "HANDSHAKE_REPLY"),
                EngineSnapshot(EngineState.STARTING),
                handedOff,
            ),
        )
        lab.onPoll = { if (it == 1) lab.clock += 20_000.milliseconds }
        lab.untilConnected()
        assertEquals(1, lab.requests.size)
        val events = lab.log.events.value.map { it.code }
        assertTrue(ConnectionCode.HANDSHAKE_REPLY in events)
        assertFalse(ConnectionCode.RETRY_GATEWAY in events)
        assertTrue(
            events.indexOf(ConnectionCode.HANDSHAKE_REPLY) <
                events.indexOf(ConnectionCode.HANDSHAKE_DONE),
        )
        assertEquals(1, lab.actions.count { it == "stopHelper" })
    }

    @Test
    fun unsuccessfulTransferAfterProxyReplyIsDistinctFromAFailedHandshake() {
        val lab = Lab()
        lab.states.addAll(
            listOf(
                EngineSnapshot(EngineState.STARTING, event = "HANDSHAKE_REPLY"),
                EngineSnapshot(EngineState.STARTING, event = "HANDOFF_FAILED"),
                EngineSnapshot(EngineState.STARTING),
            ),
        )
        lab.onPoll = { if (it == 3) lab.clock += profile.startupTimeout }
        val error = assertThrows(TunnelFailure::class.java) { runBlocking { lab.session.run() } }
        assertEquals(R.string.warped_handoff_failed, error.stringId)
        assertFalse(lab.helperRunning)
        assertFalse("forward" in lab.actions)
        val progress = HandoffProgress(true)
        assertEquals(
            R.string.warped_handshake_failed,
            progress.message(R.string.warped_handshake_failed),
        )
        assertEquals("HANDSHAKE_REPLY", progress.observe("HANDSHAKE_REPLY"))
        assertTrue(progress.switching)
        assertEquals("ENTRY_HANDOFF_FAILED", progress.observe("HANDOFF_FAILED"))
        assertFalse(progress.switching)
        assertEquals(
            R.string.warped_entry_handoff_failed,
            progress.message(R.string.warped_handshake_failed),
        )
    }
}
