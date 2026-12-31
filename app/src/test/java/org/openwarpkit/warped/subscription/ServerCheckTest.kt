package org.openwarpkit.warped.subscription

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

    @Test
    fun measurementsUseOnlyCheckedOutboundsAndKeepOrder() = runBlocking {
        val helper = XrayHandshakeHelper { request ->
            val json = Json.parseToJsonElement(request).jsonObject
            val payload = json.getValue("payload").jsonObject
            val data =
                when (json.getValue("method").jsonPrimitive.content) {
                    "getXrayState" -> """{"running":false}"""
                    "convertShareLinksToXrayJson" ->
                        """{"outbounds":[{"protocol":"trojan","settings":{"port":443}}]}"""
                    "pingBatch" -> {
                        assertEquals(
                            "https://cp.cloudflare.com/",
                            payload.getValue("url").jsonPrimitive.content,
                        )
                        assertEquals(5, payload.getValue("timeout").jsonPrimitive.int)
                        val configs = payload.getValue("configs").jsonArray
                        assertEquals(3, configs.size)
                        for ((i, config) in configs.withIndex()) {
                            val root =
                                Json.parseToJsonElement(
                                        config.jsonObject
                                            .getValue("xrayJson")
                                            .jsonPrimitive
                                            .content,
                                    )
                                    .jsonObject
                            assertEquals(setOf("outbounds"), root.keys)
                            val target =
                                root
                                    .getValue("outbounds")
                                    .jsonArray
                                    .single()
                                    .jsonObject
                                    .getValue("settings")
                                    .jsonObject
                            assertEquals(
                                "node$i.example.org",
                                target.getValue("address").jsonPrimitive.content,
                            )
                        }
                        """{"results":[{"success":true,"delay":0},{"success":false,"delay":11000},{"success":true,"delay":319}]}"""
                    }
                    else -> error("UNEXPECTED_METHOD")
                }
            """{"success":true,"data":$data}"""
        }
        val input = listOf(nodes[0], nodes[1].copy(id = "stale"), nodes[1], nodes[2])
        assertEquals(listOf(0, null, null, 319), helper.measure(input))
    }

    @Test
    fun everyProbeUsesTheSelectedEntryWithoutAddingDirectFallback() = runBlocking {
        val helper = XrayHandshakeHelper { request ->
            val command = Json.parseToJsonElement(request).jsonObject
            val data =
                when (command.getValue("method").jsonPrimitive.content) {
                    "getXrayState" -> """{"running":false}"""
                    "convertShareLinksToXrayJson" ->
                        """{"outbounds":[{"protocol":"trojan","settings":{"port":443}}]}"""
                    "pingBatch" -> {
                        val configs =
                            command.getValue("payload").jsonObject.getValue("configs").jsonArray
                        assertEquals(2, configs.size)
                        for (config in configs) {
                            val routes =
                                Json.parseToJsonElement(
                                        config.jsonObject
                                            .getValue("xrayJson")
                                            .jsonPrimitive
                                            .content,
                                    )
                                    .jsonObject
                                    .getValue("outbounds")
                                    .jsonArray
                            assertEquals(
                                listOf("trojan", "socks"),
                                routes.map {
                                    it.jsonObject.getValue("protocol").jsonPrimitive.content
                                },
                            )
                            assertEquals(
                                "entry",
                                routes
                                    .first()
                                    .jsonObject
                                    .getValue("streamSettings")
                                    .jsonObject
                                    .getValue("sockopt")
                                    .jsonObject
                                    .getValue("dialerProxy")
                                    .jsonPrimitive
                                    .content,
                            )
                            val socks = routes.last().jsonObject
                            assertEquals("entry", socks.getValue("tag").jsonPrimitive.content)
                            assertEquals(
                                25361,
                                socks
                                    .getValue("settings")
                                    .jsonObject
                                    .getValue("port")
                                    .jsonPrimitive
                                    .int,
                            )
                        }
                        """{"results":[{"success":true,"delay":25},{"success":false}]}"""
                    }
                    else -> error("Unexpected call")
                }
            """{"success":true,"data":$data}"""
        }
        assertEquals(listOf(25, null), helper.measure(nodes.take(2), 25361))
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
