package org.openwarpkit.warped

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.URI
import java.net.URLEncoder
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import libXray.LibXray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.subscription.SubscriptionError
import org.openwarpkit.warped.subscription.SubscriptionException
import org.openwarpkit.warped.subscription.SubscriptionImporter
import org.openwarpkit.warped.subscription.SubscriptionServer
import org.openwarpkit.warped.subscription.XrayHandshakeHelper

@RunWith(AndroidJUnit4::class)
class OfflineXrayProtocolsTest {
    private val identity = UUID.randomUUID().toString()
    private val loopback = "127.0.0.1:9"
    private val vless = "vless://$identity@$loopback"

    @Before
    fun isolatedOnly() {
        assumeTrue(
            InstrumentationRegistry.getArguments().getString("warpedOfflineProtocols") == "true",
        )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        requireOfflineEmulator(context)
        check(context.packageName == "org.openwarpkit.warped.debug")
        assertFalse(running())
    }

    private fun running(): Boolean {
        val reply = LibXray.invoke("""{"apiVersion":3,"method":"getXrayState"}""")
        val result = Json.parseToJsonElement(reply).jsonObject
        assertTrue(result.getValue("success").jsonPrimitive.boolean)
        return result.getValue("data").jsonObject.getValue("running").jsonPrimitive.boolean
    }

    private fun rawProjection(link: String): JsonObject? {
        val request = buildJsonObject {
            put("apiVersion", 3)
            put("method", "convertShareLinksToXrayJson")
            putJsonObject("payload") { put("text", link) }
        }
        val result = Json.parseToJsonElement(LibXray.invoke(request.toString())).jsonObject
        if (!result.getValue("success").jsonPrimitive.boolean) return null
        return result
            .getValue("data")
            .jsonObject
            .getValue("outbounds")
            .jsonArray
            .single()
            .jsonObject
    }

    @Test
    fun rawConverterCapabilitiesWithoutOpeningAListener() {
        val target = "vless://$identity@192.0.2.1:443"
        val report = Bundle()
        val loop = rawProjection("$vless?type=tcp")
        val plain = rawProjection("$target?type=tcp")
        val secure = rawProjection("$target?type=tcp&security=tls&sni=node.invalid")
        report.putBoolean("vlessLoopback", loop != null)
        report.putBoolean("vlessTestNetPlain", plain != null)
        report.putBoolean("vlessTestNetTls", secure != null)
        val types =
            listOf(
                "raw",
                "tcp",
                "ws",
                "websocket",
                "grpc",
                "gun",
                "kcp",
                "mkcp",
                "httpupgrade",
                "xhttp",
                "splithttp",
            )
        for (type in types) {
            val outbound = rawProjection("$vless?type=$type")
            report.putBoolean("converted_$type", outbound != null)
        }
        val kcp = rawProjection("$vless?type=kcp&seed=sample&headerType=srtp")
        val kcpSettings = kcp?.get("streamSettings")?.jsonObject?.get("kcpSettings")?.jsonObject
        report.putBoolean("kcpSeedRetained", kcpSettings?.containsKey("seed") == true)
        report.putBoolean("kcpHeaderRetained", kcpSettings?.containsKey("header") == true)
        InstrumentationRegistry.getInstrumentation().addResults(report)
        assertTrue(loop != null && secure != null)
        assertTrue(plain == null)
        assertFalse(running())
    }

    @Test
    fun unsupportedNodesAreRetainedButNeverReachNativeStartup() = runBlocking {
        val cases =
            listOf(
                "vless://$identity@192.0.2.1:443?type=tcp",
                "$vless?type=kcp&headerType=unknown",
            )
        for (link in cases) {
            val node = requireNotNull(SubscriptionImporter().importSource(link).selected)
            var attempted = false
            val helper = XrayHandshakeHelper { raw ->
                val request = Json.parseToJsonElement(raw).jsonObject
                if (request.getValue("method").jsonPrimitive.content == "runXray") {
                    attempted = true
                    error("Unexpected startup")
                }
                LibXray.invoke(raw)
            }
            val failure = runCatching { helper.start(node) }.exceptionOrNull()
            assertFalse(attempted)
            assertEquals(
                SubscriptionError.UNSUPPORTED_SERVER,
                (failure as SubscriptionException).reason,
            )
            assertFalse(running())
        }
    }

    private suspend fun checkNode(
        input: String,
        protocol: String,
        network: String? = null,
        verify: (JsonObject) -> Unit,
    ) {
        val source = SubscriptionImporter().importSource(input)
        val node = requireNotNull(source.selected)
        checkNode(node, protocol, network, verify)
    }

    private suspend fun checkNode(
        node: SubscriptionServer,
        protocol: String,
        network: String?,
        verify: (JsonObject) -> Unit,
    ) {
        var projected: JsonObject? = null
        val helper = XrayHandshakeHelper { raw ->
            val request = Json.parseToJsonElement(raw).jsonObject
            if (request.getValue("method").jsonPrimitive.content == "runXray") {
                val text =
                    request
                        .getValue("payload")
                        .jsonObject
                        .getValue("xrayJson")
                        .jsonPrimitive
                        .content
                val config = Json.parseToJsonElement(text).jsonObject
                val inbound = config.getValue("inbounds").jsonArray.single().jsonObject
                check(inbound.getValue("listen").jsonPrimitive.content == "127.0.0.1")
                check(inbound.getValue("protocol").jsonPrimitive.content == "socks")
                val outbound = config.getValue("outbounds").jsonArray.single().jsonObject
                val settings = outbound.getValue("settings").jsonObject
                check(settings.getValue("address").jsonPrimitive.content == "127.0.0.1")
                check(settings.getValue("port").jsonPrimitive.int == 9)
                check(outbound.getValue("protocol").jsonPrimitive.content == protocol)
                projected = outbound
            }
            LibXray.invoke(raw)
        }
        try {
            val listener = URI(helper.start(node))
            assertEquals("127.0.0.1", listener.host)
            assertTrue(running())
            val outbound = requireNotNull(projected)
            if (network != null) {
                val stream = outbound.getValue("streamSettings").jsonObject
                assertEquals(network, stream.getValue("network").jsonPrimitive.content)
            }
            verify(outbound)
        } finally {
            helper.stop()
        }
        assertFalse(running())
    }

    @Test
    fun transportAliasesRunWithoutModifyingTheStoredLink() = runBlocking {
        val transports =
            mapOf(
                "raw" to "raw",
                "websocket" to "ws",
                "grpc" to "grpc",
                "gun" to "grpc",
                "httpupgrade" to "httpupgrade",
                "xhttp" to "xhttp",
                "splithttp" to "xhttp",
            )
        for ((alias, network) in transports) {
            val options = if (network == "grpc") "&serviceName=offline" else ""
            checkNode("$vless?type=$alias$options", "vless", network) {
                if (network == "grpc") {
                    val stream = it.getValue("streamSettings").jsonObject
                    assertEquals(
                        "offline",
                        stream
                            .getValue("grpcSettings")
                            .jsonObject
                            .getValue("serviceName")
                            .jsonPrimitive
                            .content,
                    )
                }
            }
        }
    }

    @Test
    fun extendedShareSettingsReachTheNativeClient() = runBlocking {
        fun encoded(value: String) = URLEncoder.encode(value, "UTF-8")
        val mask =
            """{"tcp":[{"type":"fragment","settings":{"delay":"0","length":"30-45","packets":"tlshello"}}]}"""
        checkNode(
            "$vless?type=tcp&security=tls&sni=node.invalid&fm=${encoded(mask)}",
            "vless",
            "raw",
        ) { config ->
            val stream = config.getValue("streamSettings").jsonObject
            assertEquals(Json.parseToJsonElement(mask), stream["finalmask"])
        }
        checkNode("$vless?type=ws&path=%2Fsample&heartbeatPeriod=15", "vless", "ws") { config ->
            val ws = config.getValue("streamSettings").jsonObject.getValue("wsSettings").jsonObject
            assertEquals(15, ws.getValue("heartbeatPeriod").jsonPrimitive.int)
            assertEquals("/sample", ws.getValue("path").jsonPrimitive.content)
        }
        val extra = """{"xmux":{"maxConcurrency":"2-4","maxConnections":0},"noSSEHeader":true}"""
        checkNode("$vless?type=xhttp&mode=packet-up&extra=${encoded(extra)}", "vless", "xhttp") {
            config ->
            val stream = config.getValue("streamSettings").jsonObject
            val settings = stream.getValue("xhttpSettings").jsonObject
            assertTrue(settings.containsKey("extra") || settings.containsKey("xmux"))
        }
        val quic = """{"quicParams":{"debug":false,"congestion":"bbr"}}"""
        checkNode(
            "hy2://$identity@$loopback?sni=node.invalid&fm=${encoded(quic)}",
            "hysteria",
            "hysteria",
        ) { config ->
            val stream = config.getValue("streamSettings").jsonObject
            assertEquals(Json.parseToJsonElement(quic), stream["finalmask"])
            assertEquals("tls", stream.getValue("security").jsonPrimitive.content)
            assertEquals(
                2,
                config.getValue("settings").jsonObject.getValue("version").jsonPrimitive.int,
            )
            assertTrue(
                stream
                    .getValue("hysteriaSettings")
                    .jsonObject
                    .getValue("auth")
                    .jsonPrimitive
                    .content == identity,
            )
        }
    }

    @Test
    fun kcpCompatibilitySettingsSurviveNativeProjection() = runBlocking {
        val seed = UUID.randomUUID().toString()
        val base = "$vless?type=mkcp&headerType=srtp&mtu=1300&tti=40"
        val alternate = "$vless?type=ws"
        var body = "$base\n$alternate"
        val importer = SubscriptionImporter { body }
        val original = importer.importSource("https://subscription.invalid/list")
        val profile =
            WarpProfile(
                name = "WARP",
                handshake = Handshake.SUBSCRIPTION,
                subscriptionId = original.id,
                serverId = original.servers.first().id,
            )
        val otherId = original.servers.last().id
        var saved = original.select(otherId)
        repeat(3) { pass ->
            body = "$alternate\n$base&seed=$seed#Node$pass"
            saved = importer.refresh(saved)
            assertTrue(saved.selectedId == otherId)
            assertTrue(saved.servers.last().id == profile.serverId)
        }
        val migrated = requireNotNull(WarpData().put(saved).save(profile).server(profile))
        checkNode(migrated, "vless", "kcp") {
            val stream = it.getValue("streamSettings").jsonObject
            val masks = stream.getValue("finalmask").jsonObject.getValue("udp").jsonArray
            assertEquals(2, masks.size)
            assertTrue(
                masks.all { part ->
                    part.jsonObject.getValue("type").jsonPrimitive.content == "mkcp-legacy"
                },
            )
            assertTrue(
                masks[0]
                    .jsonObject
                    .getValue("settings")
                    .jsonObject
                    .getValue("value")
                    .jsonPrimitive
                    .content == seed,
            )
            assertEquals(
                "srtp",
                masks[1]
                    .jsonObject
                    .getValue("settings")
                    .jsonObject
                    .getValue("header")
                    .jsonPrimitive
                    .content,
            )
            assertEquals(
                1300,
                stream.getValue("kcpSettings").jsonObject.getValue("mtu").jsonPrimitive.int,
            )
        }
        checkNode("$vless?type=kcp&headerType=wechat-video", "vless", "kcp") {
            val masks =
                it.getValue("streamSettings")
                    .jsonObject
                    .getValue("finalmask")
                    .jsonObject
                    .getValue("udp")
                    .jsonArray
            assertEquals(
                "wechat",
                masks
                    .last()
                    .jsonObject
                    .getValue("settings")
                    .jsonObject
                    .getValue("header")
                    .jsonPrimitive
                    .content,
            )
        }
        checkNode("$vless?type=kcp&seed=&headerType=none", "vless", "kcp") {
            assertFalse("finalmask" in it.getValue("streamSettings").jsonObject)
        }
    }

    @Test
    fun vlessTcpTlsAndReality() = runBlocking {
        checkNode("$vless?type=tcp&security=tls&sni=node.invalid", "vless", "raw") {
            val stream = it.getValue("streamSettings").jsonObject
            assertEquals("tls", stream.getValue("security").jsonPrimitive.content)
            assertEquals(
                "node.invalid",
                stream
                    .getValue("tlsSettings")
                    .jsonObject
                    .getValue("serverName")
                    .jsonPrimitive
                    .content,
            )
        }
        val key =
            Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(ByteArray(32) { (it + 1).toByte() })
        checkNode(
            "$vless?type=tcp&security=reality&fp=chrome&pbk=$key&sid=01&sni=node.invalid&flow=xtls-rprx-vision",
            "vless",
            "raw",
        ) {
            val stream = it.getValue("streamSettings").jsonObject
            assertEquals("reality", stream.getValue("security").jsonPrimitive.content)
            assertTrue(
                stream
                    .getValue("realitySettings")
                    .jsonObject
                    .getValue("password")
                    .jsonPrimitive
                    .content == key,
            )
            assertEquals(
                "xtls-rprx-vision",
                it.getValue("settings").jsonObject.getValue("flow").jsonPrimitive.content,
            )
        }
    }

    @Test
    fun vmessUriAndLegacyJson() = runBlocking {
        val uri = "vmess://$identity@$loopback?type=ws&security=tls&path=%2Fa%2Bb&encryption=auto"
        val json =
            """{"v":"2","add":"127.0.0.1","port":9,"id":"$identity","aid":"0","net":"ws","tls":"tls","path":"/a+b","scy":"auto"}"""
        val legacy = Base64.getEncoder().encodeToString(json.toByteArray())
        for (link in listOf(uri, "vmess://$legacy")) {
            checkNode(link, "vmess", "ws") {
                assertTrue(
                    it.getValue("settings").jsonObject.getValue("id").jsonPrimitive.content ==
                        identity,
                )
                val stream = it.getValue("streamSettings").jsonObject
                assertEquals(
                    "/a+b",
                    stream.getValue("wsSettings").jsonObject.getValue("path").jsonPrimitive.content,
                )
            }
        }
    }

    @Test
    fun trojanCredentialsInWrappedSubscription() = runBlocking {
        val link = "trojan://$identity%2B%2541@$loopback?security=tls&sni=node.invalid"
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(link.toByteArray())
        checkNode(encoded.chunked(36).joinToString("\r\n"), "trojan") {
            assertTrue(
                it.getValue("settings").jsonObject.getValue("password").jsonPrimitive.content ==
                    "$identity+%41",
            )
            assertEquals(
                "tls",
                it.getValue("streamSettings").jsonObject.getValue("security").jsonPrimitive.content,
            )
        }
    }

    @Test
    fun shadowsocksSip002AndLegacy() = runBlocking {
        val password = "$identity%41"
        val account = "aes-256-gcm:$password"
        val sip = Base64.getUrlEncoder().withoutPadding().encodeToString(account.toByteArray())
        val legacy = Base64.getEncoder().encodeToString("$account@$loopback".toByteArray())
        for (link in
            listOf(
                "ss://$sip@$loopback",
                "ss://$legacy",
                "ss://aes-256-gcm:$identity%2541@$loopback",
            )) {
            checkNode(link, "shadowsocks") {
                val settings = it.getValue("settings").jsonObject
                assertEquals("aes-256-gcm", settings.getValue("method").jsonPrimitive.content)
                assertTrue(settings.getValue("password").jsonPrimitive.content == password)
            }
        }
    }
}
