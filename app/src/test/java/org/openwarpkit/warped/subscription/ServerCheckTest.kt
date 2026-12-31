package org.openwarpkit.warped.subscription

import java.io.ByteArrayOutputStream
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.openwarpkit.warped.ui.testServers

class ServerCheckTest {
    private val nodes =
        List(12) { i ->
            checkNotNull(ShareLink.parse("trojan://example@node$i.example.org:443#Node$i"))
        }

    private class ProbeCore {
        var running = false
        lateinit var config: JsonObject
        val helper = XrayHandshakeHelper { request ->
            val message = Json.parseToJsonElement(request).jsonObject
            val payload = message.getValue("payload").jsonObject
            val data =
                when (message.getValue("method").jsonPrimitive.content) {
                    "getXrayState" -> """{"running":$running}"""
                    "convertShareLinksToXrayJson" ->
                        """{"outbounds":[{"protocol":"trojan","settings":{"port":443}}]}"""
                    "getFreePorts" -> {
                        val count = payload.getValue("count").jsonPrimitive.int
                        """{"ports":${List(count) { 23000 + it }}}"""
                    }
                    "runXray" -> {
                        config =
                            Json.parseToJsonElement(
                                    payload.getValue("xrayJson").jsonPrimitive.content,
                                )
                                .jsonObject
                        running = true
                        "{}"
                    }
                    "stopXray" -> {
                        running = false
                        "{}"
                    }
                    else -> error("Unexpected method")
                }
            """{"success":true,"data":$data}"""
        }
    }

    @Test
    fun measurementsUseOnlyCheckedOutboundsAndKeepOrder() = runBlocking {
        val core = ProbeCore()
        val input = listOf(nodes[0], nodes[1].copy(id = "stale"), nodes[1], nodes[2])
        val values =
            core.helper.measure(input, null) { port, user, password ->
                assertTrue(core.running)
                assertTrue(user.isNotBlank() && password.isNotBlank())
                listOf(0, null, 319)[port - 23000]
            }
        assertEquals(listOf(0, null, null, 319), values)
        assertFalse(core.running)
        val ports = core.config.getValue("inbounds").jsonArray
        val targets = core.config.getValue("outbounds").jsonArray
        val rules = core.config.getValue("routing").jsonObject.getValue("rules").jsonArray
        assertEquals(3, ports.size)
        assertEquals(3, rules.size)
        assertEquals(
            "blackhole",
            targets.first().jsonObject.getValue("protocol").jsonPrimitive.content,
        )
        for ((index, inbound) in ports.withIndex()) {
            val listener = inbound.jsonObject
            val rule = rules[index].jsonObject
            assertEquals("127.0.0.1", listener.getValue("listen").jsonPrimitive.content)
            assertEquals(
                "password",
                listener.getValue("settings").jsonObject.getValue("auth").jsonPrimitive.content,
            )
            assertEquals(listener["tag"], rule.getValue("inboundTag").jsonArray.single())
            val target = targets[index + 1].jsonObject
            assertEquals(target["tag"], rule["outboundTag"])
            assertEquals(
                "node$index.example.org",
                target.getValue("settings").jsonObject.getValue("address").jsonPrimitive.content,
            )
        }
    }

    @Test
    fun everyProbeUsesTheSelectedEntryWithoutAddingDirectFallback() = runBlocking {
        val core = ProbeCore()
        assertEquals(
            listOf(25, null),
            core.helper.measure(nodes.take(2), 25361) { port, _, _ ->
                if (port == 23000) 25 else null
            },
        )
        val routes = core.config.getValue("outbounds").jsonArray
        assertEquals(
            listOf("blackhole", "trojan", "socks", "trojan", "socks"),
            routes.map { it.jsonObject.getValue("protocol").jsonPrimitive.content },
        )
        for ((target, entry) in routes.drop(1).chunked(2)) {
            val sockopt =
                target.jsonObject
                    .getValue("streamSettings")
                    .jsonObject
                    .getValue("sockopt")
                    .jsonObject
            assertEquals(entry.jsonObject.getValue("tag"), sockopt.getValue("dialerProxy"))
            assertEquals(
                25361,
                entry.jsonObject.getValue("settings").jsonObject.getValue("port").jsonPrimitive.int,
            )
        }
    }

    @Test
    fun keepAliveSendsTwoGetsOnOneStreamAndKeepsTheFasterValidResponse() {
        val reply = "HTTP/1.1 204 No Content\r\nConnection: keep-alive\r\n\r\n"
        for ((first, second) in listOf(90 to 8, 12 to 25)) {
            val timings = listOf(first, first + 1, first + 1 + second).iterator()
            val out = ByteArrayOutputStream()
            val result =
                bestGetDelay(reply.repeat(2).byteInputStream(), out, 0L) {
                    timings.next() * 1_000_000L
                }
            assertEquals(minOf(first, second), result)
            assertEquals(
                "GET /generate_204 HTTP/1.1\r\nHost: www.gstatic.com\r\nConnection: keep-alive\r\n\r\n"
                    .repeat(2),
                out.toString("UTF-8"),
            )
        }
        assertEquals(7000, PING_TIMEOUT_MS)
        for (invalid in listOf("", "HTTP/1.1 200 OK\r\n\r\n", "HTTP/1.1 302 Found\r\n\r\n")) {
            assertThrows(IllegalStateException::class.java) {
                bestGetDelay((reply + invalid).byteInputStream(), ByteArrayOutputStream(), 0L)
            }
        }
    }

    @Test
    fun cancellingAProbeStopsOnlyItsTemporaryCore() = runBlocking {
        val core = ProbeCore()
        val ready = CompletableDeferred<Unit>()
        val task = launch {
            core.helper.measure(nodes.take(2), null) { _, _, _ ->
                ready.complete(Unit)
                awaitCancellation()
            }
        }
        withTimeout(3000) { ready.await() }
        task.cancelAndJoin()
        assertFalse(core.running)
    }

    @Test
    fun checksNeverStopAnActiveHandoff() = runBlocking {
        val helper = XrayHandshakeHelper { request ->
            assertTrue(request.contains("getXrayState"))
            """{"success":true,"data":{"running":true}}"""
        }
        var published = false
        testServers(nodes, helper::measure) { _, _ -> published = true }
        assertFalse(published)
    }

    @Test
    fun boundedBatchesRecoverAfterOneFailureAndStopOnCancellation() = runBlocking {
        val received = mutableListOf<Int?>()
        val sizes = mutableListOf<Int>()
        testServers(
            nodes,
            { batch ->
                sizes += batch.size
                if (sizes.size == 2) error("OFFLINE")
                batch.map { nodes.indexOf(it) }
            },
        ) { _, values ->
            received.addAll(values)
        }
        assertEquals(listOf(5, 5, 2), sizes)
        assertEquals(listOf(0, 1, 2, 3, 4, null, null, null, null, null, 10, 11), received)
        val task = launch {
            testServers(
                nodes,
                {
                    currentCoroutineContext().cancel()
                    List(it.size) { 1 }
                },
            ) { _, _ ->
                fail()
            }
        }
        task.join()
        assertTrue(task.isCancelled)
    }

    @Test
    fun secondProbeNeedsMemoryAboveTheSystemThreshold() {
        val mib = 1024L * 1024
        assertFalse(canRunSecondProbe(true, false, 1024 * mib, 256 * mib))
        assertFalse(canRunSecondProbe(false, true, 1024 * mib, 256 * mib))
        assertFalse(canRunSecondProbe(false, false, 320 * mib, 256 * mib))
        assertTrue(canRunSecondProbe(false, false, 512 * mib, 256 * mib))
    }

    @Test
    fun twoBatchesPublishAsSoonAsReadyAndNeverExceedTenChecks() = runBlocking {
        val releaseFirst = CompletableDeferred<Unit>()
        val received = mutableListOf<Int>()
        var checking = 0
        var peak = 0
        suspend fun probe(batch: List<SubscriptionServer>): List<Int> {
            checking += batch.size
            peak = maxOf(peak, checking)
            try {
                assertTrue(batch.size in 1..5)
                if (batch.first() == nodes.first()) releaseFirst.await()
                return batch.map { nodes.indexOf(it) }
            } finally {
                checking -= batch.size
            }
        }
        withTimeout(3000) {
            testServers(nodes, ::probe, ::probe) { batch, values ->
                assertEquals(batch.map { nodes.indexOf(it) }, values)
                received.addAll(values.filterNotNull())
                if (batch.last() == nodes.last()) releaseFirst.complete(Unit)
            }
        }
        assertEquals(10, peak)
        assertEquals((5..11).toList() + (0..4).toList(), received)
    }

    @Test
    fun failedSecondProbeRetriesOnlyItsBatchAndRetiresForThisRun() = runBlocking {
        for (failure in 0..2) {
            val published = mutableListOf<SubscriptionServer>()
            var calls = 0
            val retry = CompletableDeferred<Unit>()
            testServers(
                nodes,
                { batch ->
                    withTimeout(3000) { retry.await() }
                    batch.map { 14 }
                },
                { _ ->
                    calls++
                    retry.complete(Unit)
                    when (failure) {
                        0 -> null
                        1 -> emptyList()
                        else -> throw java.io.IOException()
                    }
                },
            ) { batch, values ->
                assertEquals(batch.map { 14 }, values)
                published.addAll(batch)
            }
            assertEquals(1, calls)
            assertEquals(nodes.size, published.size)
            assertEquals(nodes.toSet(), published.toSet())
        }
    }

    @Test
    fun genuineTimeoutsAreNotRetriedAndShortListsStayLocal() = runBlocking {
        var remoteCalls = 0
        val measured = mutableListOf<SubscriptionServer>()
        val remote: suspend (List<SubscriptionServer>) -> List<Int?> = { batch ->
            remoteCalls++
            List(batch.size) { null }
        }
        testServers(nodes.take(5), { batch -> batch.map { 5 } }, remote) { batch, _ ->
            measured += batch
        }
        assertEquals(nodes.take(5), measured)
        assertEquals(0, remoteCalls)
        val timeouts = mutableListOf<SubscriptionServer>()
        testServers(nodes.take(10), { batch -> batch.map { 1 } }, remote) { batch, times ->
            if (times.all { it == null }) timeouts += batch
        }
        assertEquals(1, remoteCalls)
        assertEquals(nodes.subList(5, 10), timeouts)
    }

    @Test
    fun cancellationDoesNotPublishOrScheduleAnotherBatch() = runBlocking {
        val bothStarted = CompletableDeferred<Unit>()
        var active = 0
        var stopped = 0
        suspend fun slow(batch: List<SubscriptionServer>): List<Int> {
            active += batch.size
            if (active == 10) bothStarted.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                stopped += batch.size
            }
        }
        val job = launch { testServers(nodes, ::slow, ::slow) { _, _ -> fail() } }
        withTimeout(3000) { bothStarted.await() }
        job.cancelAndJoin()
        assertEquals(10, active)
        assertEquals(10, stopped)
    }
}
