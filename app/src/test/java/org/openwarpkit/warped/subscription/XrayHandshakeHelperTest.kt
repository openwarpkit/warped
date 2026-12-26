package org.openwarpkit.warped.subscription

import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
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
                        running = false
                        "{}"
                    }
                    else -> error(method)
                }
            return """{"success":true,"data":$data,"error":""}"""
        }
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
