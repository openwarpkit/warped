package org.openwarpkit.warped.vpn

import java.io.File
import java.io.IOException
import java.net.URI
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.openwarpkit.warped.control.ConnectionLog
import org.openwarpkit.warped.engine.AetherEngine
import org.openwarpkit.warped.engine.EngineRequest
import org.openwarpkit.warped.engine.EngineSession
import org.openwarpkit.warped.engine.EngineSnapshot
import org.openwarpkit.warped.engine.EngineState
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.Noise
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.subscription.HandshakeHelper
import org.openwarpkit.warped.subscription.Subscription
import org.openwarpkit.warped.subscription.SubscriptionServer
import org.openwarpkit.warped.ui.measureWithEntry
import org.openwarpkit.warped.ui.revision

class EntryChainTest {
    @get:Rule val tmp = TemporaryFolder()

    private val outer =
        WarpProfile(name = "Entry", protocol = Protocol.WIREGUARD, noise = Noise.MANUAL)
    private val via = WarpProfile(name = "Boot")
    private val server = SubscriptionServer("one", "Test", "trojan", "fixture")
    private val source = Subscription(null, listOf(server), server.id, 1, entryProfileId = via.id)
    private val target =
        WarpProfile(
            name = "Final",
            handshake = Handshake.SUBSCRIPTION,
            subscriptionId = source.id,
            serverId = server.id,
            entryProfileId = outer.id,
        )
    private val data = WarpData(listOf(outer, via, target), listOf(source))
    private val ready = EngineSnapshot(EngineState.READY)
    private val migrated = ready.copy(handoffComplete = true)

    @Test
    fun temporaryEntryCannotBeSkippedForPrivateGateways() {
        val p = target.copy(entryProfileId = null)
        assertTrue(data.entryPlan(p).valid)
        for (name in listOf("127.0.0.1", "10.0.0.10", "169.254.1.1")) {
            val bad = p.copy(endpoint = "$name:443")
            assertEquals(EntryError.UNSUPPORTED, data.entryPlan(bad).error)
            assertThrows(EntryException::class.java) { data.save(bad) }
        }
    }

    @Test
    fun losingAnEntryCannotTurnRoutingIntoDirectMode() {
        assertThrows(IllegalArgumentException::class.java) { data.removeProfile(outer.id) }
        assertThrows(IllegalArgumentException::class.java) { data.removeProfile(via.id) }
        assertThrows(EntryException::class.java) {
            data.withSubscriptionEntry(source.id, target.id)
        }
        assertThrows(EntryException::class.java) {
            data.save(outer.copy(entryProfileId = target.id))
        }
        val detached = data.withSubscriptionEntry(source.id, null)
        assertNull(detached.removeProfile(via.id).entryPlan(target).temporaryId)
        assertEquals(outer.id, detached.entryPlan(target).permanentId)
    }

    private inner class Lab {
        val sessions = mutableListOf<EngineRequest>()
        val closes = mutableListOf<Int>()
        val slots = EntrySlots(4)
        val clock = TestTimeSource()
        var poll: (Int) -> EngineSnapshot = { ready }
        var stopping: (Int) -> Unit = {}
        var pausing: suspend (Long) -> Unit = { error("Unexpected delay") }
        var helperPort: Int? = null
        var helperRunning = false
        val fake =
            object : HandshakeHelper {
                override val udpHandoff = true

                override suspend fun start(server: SubscriptionServer) =
                    error("Unexpected direct helper")

                override suspend fun start(server: SubscriptionServer, upstreamPort: Int?): String {
                    helperPort = upstreamPort
                    helperRunning = true
                    return "socks5://user:pass@127.0.0.1:43321"
                }

                override suspend fun stop() {
                    check(helperRunning)
                    helperRunning = false
                }
            }

        fun engine(slot: Int): AetherEngine = AetherEngine { request ->
            sessions += request
            object : EngineSession {
                override fun poll() = this@Lab.poll(slot)

                override fun stop() = stopping(slot)

                override fun close() {
                    closes += slot
                }
            }
        }

        fun chain(plan: EntryPlan, pool: EntrySlots = slots): EntryChain =
            EntryChain(
                plan,
                tmp.root,
                tmp.root.absolutePath,
                entryEngine = ::engine,
                helper = fake,
                slots = pool,
                clock = clock,
                pause = { pausing(it) },
            )
    }

    @Test
    fun fullSessionKeepsThePermanentHopThroughoutHandoffAndGatewayRetry() = runBlocking {
        val lab = Lab()
        val log = ConnectionLog()
        val route = data.route(Request.Manual(target.id, 10), Uplink(10, Transport.WIFI))
        val started = CompletableDeferred<Unit>()
        var polls = 0
        lab.poll = { index ->
            if (index != 8) ready
            else
                when (++polls) {
                    1 -> EngineSnapshot(EngineState.FAILED, error = "CORE_NO_ENDPOINT")
                    2 -> ready
                    else -> migrated
                }
        }
        val bridge =
            object : TunnelForwarder {
                override fun prepareReconnect() = fail()

                override suspend fun forward(port: Int) {
                    assertFalse(lab.helperRunning)
                    assertEquals(3, polls)
                    assertEquals(listOf(8, 1), lab.closes)
                    assertEquals("127.0.0.1:$port", lab.sessions.last().bind)
                }

                override fun counters() = 8L to 16L

                override fun stopForwarding() {}
            }
        val session =
            TunnelSession(
                route,
                bridge,
                tmp.root,
                tmp.root.absolutePath,
                engine = lab.engine(8),
                helper = lab.fake,
                entryEngine = lab::engine,
                log = log,
                pause = { duration ->
                    if (duration == 200L) {
                        assertTrue(lab.helperRunning)
                        assertEquals(listOf(8), lab.closes)
                    } else awaitCancellation()
                },
            ) { state ->
                if (state.phase == Phase.CONNECTED) started.complete(Unit)
            }
        val run = async { session.run() }
        try {
            withTimeout(5_000) { started.await() }
            val held = lab.sessions[0].bind
            val temporary = lab.sessions[1].bind
            assertEquals("socks5://$held", lab.sessions[1].option("--upstream"))
            assertEquals("127.0.0.1:${lab.helperPort}", temporary)
            assertEquals(4, lab.sessions.size)
            for (main in lab.sessions.takeLast(2)) {
                assertEquals("socks5://$held", main.option("--upstream"))
                assertTrue(main.udpHandoff)
                assertTrue(main.handoff)
            }
            assertTrue(log.export().contains("ENTRY_RELEASED"))
            assertFalse(log.export().contains("socks5://"))
        } finally {
            run.cancelAndJoin()
        }
        assertEquals(listOf(8, 1, 8, 0), lab.closes)
    }

    @Test
    fun cyclesMissingEntriesAndInvalidEndpointsNeverBecomeDirect() {
        val loop = via.copy(entryProfileId = target.id)
        val cyclic = data.copy(profiles = listOf(outer, loop, target))
        assertEquals(EntryError.CYCLE, cyclic.entryPlan(target).error)
        assertEquals(EntryError.CYCLE, cyclic.subscriptionEntryPlan(source).error)
        assertEquals(
            EntryError.CYCLE,
            data.entryPlan(target.copy(entryProfileId = target.id)).error,
        )
        assertEquals(
            EntryError.MISSING,
            data.copy(profiles = listOf(outer, target)).entryPlan(target).error,
        )
        assertEquals(
            EntryError.MISSING,
            data.copy(profiles = listOf(via, target)).entryPlan(target).error,
        )
        for (endpoint in listOf("127.0.0.1:443", "192.168.0.4:443", "100.64.0.2:443")) {
            assertEquals(
                EntryError.UNSUPPORTED,
                data.entryPlan(target.copy(endpoint = endpoint)).error,
            )
        }
        val unsafe = data.entryPlan(target.copy(endpoint = "10.0.0.4:443"))
        val lab = Lab()
        assertThrows(EntryException::class.java) { runBlocking { lab.chain(unsafe).start() } }
        assertTrue(lab.sessions.isEmpty())
    }

    @Test
    fun maxDepthIsSharedByProfileAndStandaloneMeasurementPlans() {
        val items = mutableListOf(outer)
        repeat(4) { items += WarpProfile(name = "Hop $it", entryProfileId = items.last().id) }
        val linked = WarpData(profiles = items)
        assertTrue(linked.entryPlan(items.last()).valid)
        assertTrue(linked.subscriptionEntryPlan(source.copy(entryProfileId = items[3].id)).valid)
        assertEquals(
            EntryError.LIMIT,
            linked.entryPlan(via.copy(entryProfileId = items.last().id)).error,
        )
        assertEquals(
            EntryError.LIMIT,
            linked.subscriptionEntryPlan(source.copy(entryProfileId = items.last().id)).error,
        )
    }

    @Test
    fun emptyPlanIsOptionalAndRequiredPlanCannotStartWithoutFactory() = runBlocking {
        val empty = EntryChain(data.entryPlan(outer), tmp.root, tmp.root.absolutePath, null)
        empty.start()
        assertNull(empty.permanentPort)
        assertNull(empty.handshakePort)
        empty.releaseHandshake()
        empty.stop()
        val requested = EntryChain(data.entryPlan(target), tmp.root, tmp.root.absolutePath, null)
        val error = runCatching { requested.start() }.exceptionOrNull()
        assertEquals(EntryError.UNAVAILABLE, (error as EntryException).reason)
    }

    @Test
    fun temporaryWARPUsesPersistentWARPThenClosesWhilePersistentSurvives() = runBlocking {
        val lab = Lab()
        val chain = lab.chain(data.entryPlan(target))
        chain.start()
        val parentPort = checkNotNull(chain.permanentPort)
        val temporaryPort = checkNotNull(chain.handshakePort)
        assertNotEquals(parentPort, temporaryPort)
        assertEquals(2, lab.sessions.size)
        val parent = lab.sessions.first()
        assertEquals("127.0.0.1:$parentPort", parent.bind)
        assertNull(parent.option("--upstream"))
        assertNotNull(parent.manual)
        assertEquals(File(tmp.root, "${outer.id}/entry-0/identity.toml"), parent.config)
        val temp = lab.sessions.last()
        assertEquals("127.0.0.1:$temporaryPort", temp.bind)
        assertEquals(parentPort, URI(temp.option("--upstream")).port)
        assertEquals(File(tmp.root, "${via.id}/entry-1/identity.toml"), temp.config)
        chain.releaseHandshake()
        chain.releaseHandshake()
        assertEquals(listOf(1), lab.closes)
        assertEquals(parentPort, chain.permanentPort)
        assertEquals(parentPort, chain.handshakePort)
        chain.checkAlive()
        chain.stop()
        chain.stop()
        assertEquals(listOf(1, 0), lab.closes)
        assertNull(chain.permanentPort)
        assertNull(chain.handshakePort)
    }

    @Test
    fun sharedEntryIsStartedOnlyOnceAndRemainsOpenAfterHandoff() = runBlocking {
        val lab = Lab()
        val plan = data.put(source.copy(entryProfileId = outer.id)).entryPlan(target)
        val chain = lab.chain(plan)
        chain.start()
        assertEquals(chain.permanentPort, chain.handshakePort)
        chain.releaseHandshake()
        assertEquals(1, lab.sessions.size)
        assertTrue(lab.closes.isEmpty())
        chain.stop()
        assertEquals(listOf(0), lab.closes)
    }

    @Test
    fun standaloneMeasurementUsesOnlyTheSubscriptionTunnel() = runBlocking {
        val lab = Lab()
        val chain = lab.chain(data.subscriptionEntryPlan(source))
        chain.start()
        assertNull(chain.permanentPort)
        assertNotNull(chain.handshakePort)
        assertEquals(1, lab.sessions.size)
        chain.releaseHandshake()
        assertNull(chain.handshakePort)
        assertEquals(listOf(0), lab.closes)
        chain.stop()
    }

    @Test
    fun subscriptionCanUseAnEntryWithItsOwnVerifiedHandshake() = runBlocking {
        val entry = target.copy(entryProfileId = null)
        val final = WarpProfile(name = "Destination", entryProfileId = entry.id)
        val lab = Lab()
        lab.poll = { if (it == 1) migrated else ready }
        val plan = data.copy(profiles = listOf(entry, via, final)).entryPlan(final)
        val chain = lab.chain(plan)
        chain.start()
        assertFalse(lab.helperRunning)
        assertEquals(lab.sessions[0].bind?.substringAfter(':')?.toInt(), lab.helperPort)
        assertTrue(lab.sessions[1].udpHandoff)
        assertTrue(lab.sessions[1].handoff)
        assertEquals(listOf(0), lab.closes)
        chain.stop()
        assertEquals(listOf(0, 1), lab.closes)
    }

    @Test
    fun failedTemporaryStartupReleasesBothEntriesInReverseOrder() = runBlocking {
        val lab = Lab()
        lab.poll = { if (it == 1) EngineSnapshot(EngineState.FAILED) else ready }
        val chain = lab.chain(data.entryPlan(target))
        val failure = runCatching { chain.start() }.exceptionOrNull()
        assertEquals(EntryError.FAILED, (failure as EntryException).reason)
        assertEquals(listOf(1, 0), lab.closes)
        assertNull(chain.handshakePort)
        assertNull(chain.permanentPort)
    }

    @Test
    fun timeoutAndCancellationReleaseOccupiedSlots() = runBlocking {
        val lab = Lab()
        val pool = EntrySlots(1)
        val plan = data.subscriptionEntryPlan(source)
        lab.poll = { EngineSnapshot(EngineState.STARTING) }
        lab.pausing = { lab.clock += 7.minutes }
        val failure = runCatching { lab.chain(plan, pool).start() }.exceptionOrNull()
        assertEquals(EntryError.TIMEOUT, (failure as EntryException).reason)
        val paused = CompletableDeferred<Unit>()
        lab.pausing = {
            paused.complete(Unit)
            awaitCancellation()
        }
        val operation = async { lab.chain(plan, pool).start() }
        withTimeout(5_000) { paused.await() }
        operation.cancelAndJoin()
        assertEquals(listOf(0, 0), lab.closes)
        val slot = pool.acquire()
        assertEquals(0, slot)
        pool.release(slot)
    }

    @Test
    fun competingWorkCannotStealAnEntryAndLostSessionsFailClosed() = runBlocking {
        val lab = Lab()
        val pool = EntrySlots(1)
        val plan = data.subscriptionEntryPlan(source)
        val owner = lab.chain(plan, pool)
        owner.start()
        val failure = runCatching { lab.chain(plan, pool).start() }.exceptionOrNull()
        assertEquals(EntryError.UNAVAILABLE, (failure as EntryException).reason)
        assertTrue(lab.closes.isEmpty())
        owner.checkAlive()
        lab.poll = { EngineSnapshot(EngineState.RECONNECTING) }
        val lost = runCatching { owner.checkAlive() }.exceptionOrNull()
        assertEquals(EntryError.DISCONNECTED, (lost as EntryException).reason)
        owner.stop()
        assertEquals(listOf(0), lab.closes)
    }

    @Test
    fun measurementRevisionTracksTheEntryAndAllOfItsNestedProfiles() {
        val parent = via.copy(entryProfileId = outer.id)
        val nested = WarpData(listOf(parent, outer, target), listOf(source))
        fun key(data: WarpData) = source.revision(data.subscriptionEntryPlan(source))
        val baseline = key(nested)
        assertNotEquals(key(data), baseline)
        assertNotEquals(
            key(nested.copy(profiles = listOf(parent, outer.copy(dns = "1.1.1.1")))),
            baseline,
        )
        assertNotEquals(key(nested.copy(profiles = listOf(parent, target))), baseline)
        assertEquals(key(nested.removeProfile(target.id)), baseline)
        val plain = source.copy(entryProfileId = null)
        assertNotEquals(baseline, plain.revision(nested.subscriptionEntryPlan(plain)))
        assertNotEquals(
            baseline,
            source
                .copy(updatedAt = source.updatedAt + 1)
                .revision(nested.subscriptionEntryPlan(source)),
        )
        assertFalse(baseline.toString().contains(outer.name))
    }

    @Test
    fun measurementReusesOneTunnelForAllBatchesAndReleasesIt() = runBlocking {
        val lab = Lab()
        val chain = lab.chain(data.subscriptionEntryPlan(source))
        val nodes = List(11) { server.copy(id = it.toString()) }
        val ports = mutableListOf<Int>()
        val received = mutableListOf<Int?>()
        measureWithEntry(
            nodes,
            chain,
            { batch, port ->
                ports.add(checkNotNull(port))
                batch.map { it.id.toInt() }
            },
        ) { _, results ->
            received.addAll(results)
        }
        assertEquals(3, ports.size)
        assertEquals(1, ports.distinct().size)
        assertEquals((0..10).toList(), received)
        assertEquals(1, lab.sessions.size)
        assertEquals(listOf(0), lab.closes)
        assertNull(chain.handshakePort)
    }

    @Test
    fun parallelMeasurementUsesTheSameEntryForBothProcessesAndFallback() = runBlocking {
        val lab = Lab()
        val chain = lab.chain(data.subscriptionEntryPlan(source))
        val nodes = List(18) { server.copy(id = it.toString()) }
        val remoteReady = CompletableDeferred<Unit>()
        val observed = java.util.concurrent.ConcurrentLinkedQueue<Int>()
        var remoteChecks = 0
        val received = mutableListOf<String>()
        measureWithEntry(
            nodes,
            chain,
            { batch, port ->
                observed.add(checkNotNull(port))
                withTimeout(3000) { remoteReady.await() }
                batch.map { 1 }
            },
            { _, port ->
                observed.add(checkNotNull(port))
                remoteChecks++
                remoteReady.complete(Unit)
                null
            },
        ) { batch, values ->
            assertEquals(batch.map { 1 }, values)
            received += batch.map { it.id }
        }
        assertEquals(1, remoteChecks)
        assertEquals(1, observed.distinct().size)
        assertEquals(5, observed.size)
        assertEquals(nodes.size, received.size)
        assertEquals(nodes.map { it.id }.toSet(), received.toSet())
        assertEquals(1, lab.sessions.size)
        assertEquals(listOf(0), lab.closes)
        assertNull(chain.handshakePort)
    }

    @Test
    fun losingMeasurementEntryNeverPublishesSuccessOrNoResponse() = runBlocking {
        val lab = Lab()
        val chain = lab.chain(data.subscriptionEntryPlan(source))
        val failure = runCatching {
            measureWithEntry(
                listOf(server),
                chain,
                { _, port ->
                    assertNotNull(port)
                    lab.poll = { EngineSnapshot(EngineState.STOPPED) }
                    listOf(12)
                },
            ) { _, _ ->
                fail()
            }
        }
            .exceptionOrNull()
        assertEquals(EntryError.DISCONNECTED, (failure as EntryException).reason)
        assertEquals(listOf(0), lab.closes)
    }

    @Test
    fun cancellingMeasurementReleasesTheEntryWithoutAnotherBatch() = runBlocking {
        val lab = Lab()
        val chain = lab.chain(data.subscriptionEntryPlan(source))
        val first = CompletableDeferred<Unit>()
        var calls = 0
        val job = async {
            measureWithEntry(
                List(7) { server },
                chain,
                { _, port ->
                    assertNotNull(port)
                    calls++
                    first.complete(Unit)
                    awaitCancellation()
                },
            ) { _, _ ->
                fail()
            }
        }
        withTimeout(5_000) { first.await() }
        job.cancelAndJoin()
        assertEquals(1, calls)
        assertEquals(listOf(0), lab.closes)
        assertNull(chain.handshakePort)
    }

    @Test
    fun engineStopErrorDoesNotBlockOtherReleases() = runBlocking {
        val lab = Lab()
        val pool = EntrySlots(2)
        lab.stopping = { if (it == 1) throw IOException() }
        val chain = lab.chain(data.entryPlan(target), pool)
        chain.start()
        val failure = runCatching { chain.stop() }.exceptionOrNull()
        assertEquals(EntryError.CLEANUP, (failure as EntryException).reason)
        assertEquals(listOf(1, 0), lab.closes)
        assertEquals(0, pool.acquire())
        assertEquals(1, pool.acquire())
    }
}
