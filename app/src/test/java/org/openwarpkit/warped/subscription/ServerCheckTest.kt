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
}
