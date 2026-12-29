package org.openwarpkit.warped.subscription

import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class XrayHandshakeHelperTest {
    private val server =
        requireNotNull(ShareLink.parse("trojan://test%2Bsecret@edge.example.org:443#A"))

    private class Engine {
        var running = false
        var config: JsonObject? = null
        var result =
            """{"outbounds":[{"protocol":"trojan","tag":"discard","settings":{"address":"edge.example.org","port":443,"password":"test secret"},"streamSettings":{"security":"tls"}}]}"""
        var starting: () -> Unit = {}
        var stopping: () -> Unit = { running = false }
        val calls = mutableListOf<String>()

        fun invoke(request: String): String {
            val json = Json.parseToJsonElement(request).jsonObject
            assertEquals(3, json.getValue("apiVersion").jsonPrimitive.int)
            val method = json.getValue("method").jsonPrimitive.content
            val payload = json.getValue("payload").jsonObject
            calls.add(method)
            val data =
                when (method) {
                    "getXrayState" -> """{"running":$running}"""
                    "convertShareLinksToXrayJson" -> {
                        assertEquals(setOf("text"), payload.keys)
                        assertTrue(
                            payload.getValue("text").jsonPrimitive.content.startsWith("trojan://"),
                        )
                        result
                    }
                    "getFreePorts" -> """{"ports":[42722]}"""
                    "runXray" -> {
                        val text = payload.getValue("xrayJson").jsonPrimitive.content
                        config = Json.parseToJsonElement(text).jsonObject
                        running = true
                        starting()
                        "{}"
                    }
                    "stopXray" -> {
                        stopping()
                        "{}"
                    }
                    else -> error(method)
                }
            return """{"success":true,"data":$data,"error":""}"""
        }
    }

    @Test
    fun chainedSubscriptionDialsOnlyTheAuthenticatedServerThroughLocalSocks() = runBlocking {
        val engine = Engine()
        val helper = XrayHandshakeHelper(true, engine::invoke)
        try {
            helper.start(server, 24489)
            val config = checkNotNull(engine.config)
            val routes = config.getValue("outbounds").jsonArray.map { it.jsonObject }
            assertEquals(
                listOf("trojan", "socks", "blackhole"),
                routes.map { it.getValue("protocol").jsonPrimitive.content },
            )
            val stream = routes.first().getValue("streamSettings").jsonObject
            assertEquals("tls", stream.getValue("security").jsonPrimitive.content)
            val sockets = stream.getValue("sockopt").jsonObject
            assertEquals("entry", sockets.getValue("dialerProxy").jsonPrimitive.content)
            assertEquals("AsIs", sockets.getValue("domainStrategy").jsonPrimitive.content)
            assertEquals("entry", routes[1].getValue("tag").jsonPrimitive.content)
            val next = routes[1].getValue("settings").jsonObject
            assertEquals("127.0.0.1", next.getValue("address").jsonPrimitive.content)
            assertEquals(24489, next.getValue("port").jsonPrimitive.int)
            assertFalse(routes[1].containsKey("streamSettings"))
        } finally {
            helper.stop()
        }
    }

    @Test
    fun manualHttpAndSocksProxiesOverEntryKeepTheirCredentialsAndUseTcpBootstrap() = runBlocking {
        for ((scheme, expected) in listOf("socks5" to "socks", "http" to "http")) {
            val engine = Engine()
            val helper = XrayHandshakeHelper(true, engine::invoke)
            try {
                helper.startProxy("$scheme://alice%40name:a+b%3Ac@proxy.example:8080", 24512)
                val config = checkNotNull(engine.config)
                val incoming =
                    config
                        .getValue("inbounds")
                        .jsonArray
                        .single()
                        .jsonObject
                        .getValue("settings")
                        .jsonObject
                assertFalse(incoming.getValue("udp").jsonPrimitive.boolean)
                val routes = config.getValue("outbounds").jsonArray
                assertEquals(2, routes.size)
                val destination = routes.first().jsonObject
                assertEquals(expected, destination.getValue("protocol").jsonPrimitive.content)
                val settings = destination.getValue("settings").jsonObject
                assertEquals("proxy.example", settings.getValue("address").jsonPrimitive.content)
                assertEquals(8080, settings.getValue("port").jsonPrimitive.int)
                assertEquals("alice@name", settings.getValue("user").jsonPrimitive.content)
                assertEquals("a+b:c", settings.getValue("pass").jsonPrimitive.content)
                assertEquals(
                    "entry",
                    destination
                        .getValue("streamSettings")
                        .jsonObject
                        .getValue("sockopt")
                        .jsonObject
                        .getValue("dialerProxy")
                        .jsonPrimitive
                        .content,
                )
            } finally {
                helper.stop()
            }
        }
    }

    @Test
    fun invalidEntryPortAndLoopAreRejectedBeforeXrayStarts() = runBlocking {
        for (port in listOf(0, -1, 65536, 42722)) {
            val engine = Engine()
            val helper = XrayHandshakeHelper(true, engine::invoke)
            try {
                assertTrue(
                    runCatching { helper.start(server, port) }.exceptionOrNull()
                        is SubscriptionException,
                )
                assertFalse(engine.running)
                assertFalse(engine.calls.contains("runXray"))
            } finally {
                helper.stop()
            }
        }
    }

    @Test
    fun udpHelperOnlyForwardsMasqueDatagramsAndRemainsPasswordProtected() = runBlocking {
        val engine = Engine()
        val helper = XrayHandshakeHelper(true, engine::invoke)
        try {
            val endpoint = URI(helper.start(server))
            val config = checkNotNull(engine.config)
            val inbound = config.getValue("inbounds").jsonArray.single().jsonObject
            val settings = inbound.getValue("settings").jsonObject
            assertEquals("127.0.0.1", inbound.getValue("listen").jsonPrimitive.content)
            assertEquals("127.0.0.1", settings.getValue("ip").jsonPrimitive.content)
            assertTrue(settings.getValue("udp").jsonPrimitive.boolean)
            assertEquals("password", settings.getValue("auth").jsonPrimitive.content)
            assertTrue(endpoint.userInfo.contains(':'))
            val rules = config.getValue("routing").jsonObject.getValue("rules").jsonArray
            val allowed = rules.first().jsonObject
            assertEquals("udp", allowed.getValue("network").jsonPrimitive.content)
            assertEquals("warp", allowed.getValue("outboundTag").jsonPrimitive.content)
            assertTrue(allowed.getValue("ip").jsonArray.isNotEmpty())
            assertFalse(
                allowed.getValue("ip").jsonArray.any { it.jsonPrimitive.content.endsWith("/0") },
            )
            assertEquals(
                setOf(443, 500, 1701, 4500, 4443, 8443, 8095),
                allowed
                    .getValue("port")
                    .jsonPrimitive
                    .content
                    .split(',')
                    .map(String::toInt)
                    .toSet(),
            )
            val blocked = rules.last().jsonObject
            assertEquals("udp", blocked.getValue("network").jsonPrimitive.content)
            assertEquals("blocked", blocked.getValue("outboundTag").jsonPrimitive.content)
            assertEquals(
                "blackhole",
                config
                    .getValue("outbounds")
                    .jsonArray
                    .last()
                    .jsonObject
                    .getValue("protocol")
                    .jsonPrimitive
                    .content,
            )
        } finally {
            helper.stop()
        }
        assertFalse(engine.running)
    }

    @Test
    fun onlyChosenServerWithAuthenticatedLocalTcpIsStarted() = runBlocking {
        val engine = Engine()
        val helper = XrayHandshakeHelper(engine::invoke)
        val proxy =
            try {
                URI(helper.start(server))
            } finally {
                helper.stop()
            }
        assertEquals("socks5", proxy.scheme)
        assertEquals("127.0.0.1", proxy.host)
        assertEquals(42722, proxy.port)
        val config = requireNotNull(engine.config)
        assertEquals(setOf("log", "inbounds", "outbounds"), config.keys)
        assertEquals(
            "none",
            config.getValue("log").jsonObject.getValue("logLevel").jsonPrimitive.content,
        )
        val outbound = config.getValue("outbounds").jsonArray.single().jsonObject
        assertFalse("tag" in outbound)
        assertEquals("trojan", outbound.getValue("protocol").jsonPrimitive.content)
        assertEquals(
            "test+secret",
            outbound.getValue("settings").jsonObject.getValue("password").jsonPrimitive.content,
        )
        val inbound = config.getValue("inbounds").jsonArray.single().jsonObject
        assertEquals(proxy.host, inbound.getValue("listen").jsonPrimitive.content)
        assertEquals(proxy.port, inbound.getValue("port").jsonPrimitive.int)
        assertEquals("socks", inbound.getValue("protocol").jsonPrimitive.content)
        val settings = inbound.getValue("settings").jsonObject
        assertEquals("password", settings.getValue("auth").jsonPrimitive.content)
        assertFalse(settings.getValue("udp").jsonPrimitive.boolean)
        val credentials = settings.getValue("users").jsonArray.single().jsonObject
        assertEquals(
            proxy.userInfo.substringBefore(':'),
            credentials.getValue("user").jsonPrimitive.content,
        )
        assertEquals(
            proxy.userInfo.substringAfter(':'),
            credentials.getValue("pass").jsonPrimitive.content,
        )
        assertFalse(proxy.userInfo.contains("test+secret"))
        assertFalse(engine.running)
    }

    @Test
    fun concurrentHelpersCannotStopOrReplaceAnotherSession() = runBlocking {
        val engine = Engine()
        val active = XrayHandshakeHelper(engine::invoke)
        val another = XrayHandshakeHelper(engine::invoke)
        val first =
            try {
                val url = active.start(server)
                val failure =
                    assertThrows(SubscriptionException::class.java) {
                        runBlocking { another.start(server) }
                    }
                assertEquals(SubscriptionError.ALREADY_RUNNING, failure.reason)
                another.stop()
                assertTrue(engine.running)
                url
            } finally {
                active.stop()
                active.stop()
            }
        try {
            assertNotEquals(first, another.start(server))
        } finally {
            another.stop()
        }
        assertEquals(2, engine.calls.count { it == "stopXray" })
    }

    @Test
    fun malformedOrMultipleOutboundsCannotBeForwarded() {
        val engine = Engine()
        val helper = XrayHandshakeHelper(engine::invoke)
        for (outbounds in listOf("[]", "[{},{}]", """[{"protocol":"freedom"}]""")) {
            engine.result = """{"outbounds":$outbounds}"""
            assertThrows(SubscriptionException::class.java) { runBlocking { helper.start(server) } }
        }
        assertThrows(SubscriptionException::class.java) {
            runBlocking {
                helper.start(
                    server.copy(link = server.link + "\ntrojan://other@second.example.org:443"),
                )
            }
        }
        assertFalse("runXray" in engine.calls)
    }

    @Test
    fun startupFailureAndCancellationReleaseTheHelperAndRedactErrors() {
        val engine = Engine()
        val helper = XrayHandshakeHelper(engine::invoke)
        engine.starting = { error(server.link) }
        val failure =
            assertThrows(SubscriptionException::class.java) { runBlocking { helper.start(server) } }
        assertEquals(SubscriptionError.ENGINE_FAILED, failure.reason)
        assertFalse(failure.toString().contains(server.link))
        assertNull(failure.cause)
        assertFalse(engine.running)
        engine.starting = { throw CancellationException() }
        assertThrows(CancellationException::class.java) { runBlocking { helper.start(server) } }
        assertEquals(2, engine.calls.count { it == "stopXray" })
        assertFalse(engine.running)
    }

    @Test
    fun cancellingBlockedNativeStartReleasesBeforeRetry() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val engine = Engine()
        val helper = XrayHandshakeHelper(engine::invoke)
        val published = CompletableDeferred<Unit>()
        engine.starting = {
            entered.complete(Unit)
            check(release.await(10, TimeUnit.SECONDS))
        }
        try {
            val pending =
                async(Dispatchers.IO) {
                    helper.start(server)
                    published.complete(Unit)
                }
            withTimeout(5_000) { entered.await() }
            pending.cancel()
            release.countDown()
            withTimeout(5_000) { pending.cancelAndJoin() }
            assertFalse(published.isCompleted)
            assertFalse(engine.running)
            assertEquals(1, engine.calls.count { it == "stopXray" })
            helper.start(server)
            assertTrue(engine.running)
        } finally {
            release.countDown()
            helper.stop()
        }
        assertFalse(engine.running)
        assertEquals(2, engine.calls.count { it == "stopXray" })
    }

    @Test
    fun cancellingAContenderNeverWaitsForOrStopsTheCurrentOwner() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val engine = Engine()
        val owner = XrayHandshakeHelper(engine::invoke)
        val contender = XrayHandshakeHelper(engine::invoke)
        engine.starting = {
            entered.complete(Unit)
            check(release.await(10, TimeUnit.SECONDS))
        }
        try {
            val first = async { owner.start(server) }
            withTimeout(5_000) { entered.await() }
            withContext(Dispatchers.IO) {
                val second = async(start = CoroutineStart.UNDISPATCHED) { contender.start(server) }
                withTimeout(5_000) { second.cancelAndJoin() }
            }
            release.countDown()
            first.await()
            contender.stop()
            assertTrue(engine.running)
            assertEquals(1, engine.calls.count { it == "runXray" })
            assertFalse("stopXray" in engine.calls)
        } finally {
            release.countDown()
            owner.stop()
        }
        assertFalse(engine.running)
    }

    @Test
    fun stopMustConfirmShutdownAndCanBeRetriedByTheSameOwner() = runBlocking {
        val engine = Engine()
        val helper = XrayHandshakeHelper(engine::invoke)
        helper.start(server)
        engine.stopping = {}
        try {
            val error = runCatching { helper.stop() }.exceptionOrNull() as SubscriptionException
            assertEquals(SubscriptionError.ENGINE_FAILED, error.reason)
            assertTrue(engine.running)
        } finally {
            engine.stopping = { engine.running = false }
            helper.stop()
        }
        assertFalse(engine.running)
        assertEquals(2, engine.calls.count { it == "stopXray" })
    }

    @Test
    fun failedTeardownCannotLeakIntoTheNextSession() = runBlocking {
        for (stopped in listOf(true, false)) {
            val engine = Engine()
            val first = XrayHandshakeHelper(engine::invoke)
            val second = XrayHandshakeHelper(engine::invoke)
            try {
                first.start(server)
                engine.stopping = {
                    engine.running = !stopped
                    error(server.link)
                }
                val failure =
                    runCatching { first.stop() }.exceptionOrNull() as SubscriptionException
                assertEquals(SubscriptionError.ENGINE_FAILED, failure.reason)
                assertNull(failure.cause)
                assertFalse(failure.toString().contains(server.link))
                if (!stopped) {
                    second.stop()
                    assertTrue(engine.running)
                    assertEquals(1, engine.calls.count { it == "stopXray" })
                    val retry =
                        runCatching { second.start(server) }.exceptionOrNull()
                            as SubscriptionException
                    assertEquals(SubscriptionError.ENGINE_FAILED, retry.reason)
                    assertEquals(1, engine.calls.count { it == "runXray" })
                }
                engine.stopping = { engine.running = false }
                engine.starting = {
                    assertEquals(if (stopped) 1 else 3, engine.calls.count { it == "stopXray" })
                }
                second.start(server)
                first.stop()
                assertTrue(engine.running)
                assertEquals(2, engine.calls.count { it == "runXray" })
            } finally {
                engine.stopping = { engine.running = false }
                first.stop()
                second.stop()
            }
            assertFalse(engine.running)
        }
    }

    @Test
    fun aBadStopConfirmationBlocksNewOwnershipUntilTheStateIsKnown() = runBlocking {
        val engine = Engine()
        var invalidateState = false
        val first = XrayHandshakeHelper { payload ->
            if (invalidateState && payload.contains("getXrayState")) {
                """{"success":true,"data":{}}"""
            } else engine.invoke(payload)
        }
        val second = XrayHandshakeHelper(engine::invoke)
        try {
            first.start(server)
            invalidateState = true
            val error = runCatching { first.stop() }.exceptionOrNull() as SubscriptionException
            assertEquals(SubscriptionError.ENGINE_FAILED, error.reason)
            assertFalse(engine.running)
            assertTrue(runCatching { second.start(server) }.isFailure)
            assertEquals(1, engine.calls.count { it == "runXray" })
            invalidateState = false
            second.start(server)
            first.stop()
            assertTrue(engine.running)
            assertEquals(1, engine.calls.count { it == "stopXray" })
        } finally {
            invalidateState = false
            first.stop()
            second.stop()
        }
        assertFalse(engine.running)
    }

    @Test
    fun failedResponseAndMissingNativeLibraryAreSanitized() {
        val rejected = XrayHandshakeHelper {
            """{"success":false,"error":"${server.link}","data":null}"""
        }
        val error =
            assertThrows(SubscriptionException::class.java) {
                runBlocking { rejected.start(server) }
            }
        assertFalse(error.toString().contains(server.link))
        val absent = XrayHandshakeHelper { throw UnsatisfiedLinkError(server.link) }
        val unavailable =
            assertThrows(SubscriptionException::class.java) { runBlocking { absent.start(server) } }
        assertEquals(SubscriptionError.ENGINE_UNAVAILABLE, unavailable.reason)
        assertNull(unavailable.cause)
    }
}
