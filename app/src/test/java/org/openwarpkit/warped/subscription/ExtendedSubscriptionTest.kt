package org.openwarpkit.warped.subscription

import java.net.URLEncoder
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ExtendedSubscriptionTest {
    private val node = "vless://00000000-0000-4000-8000-000000000001@node.example:443"
    private val mask =
        """{"tcp":[{"type":"fragment","settings":{"packets":"tlshello","length":"30-45","delay":"0"}}]}"""
    private val extra =
        """{"xmux":{"maxConcurrency":"4-8","maxConnections":0},"xPaddingBytes":"10-20","uplinkHTTPMethod":"GET","noSSEHeader":true,"sessionIDPlacement":"query","uplinkDataPlacement":"body"}"""
    private val quic = """{"quicParams":{"debug":false,"congestion":"bbr"}}"""

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")

    @Test
    fun wrappedSubscriptionKeepsDistinctTransportParametersAndRemovesDuplicates() = runBlocking {
        val ws = "$node?type=ws&security=tls&heartbeatPeriod=15"
        val masked = "$node?type=tcp&security=tls&fm=${encode(mask)}"
        val xhttp = "$node?type=xhttp&mode=packet-up&extra=${encode(extra)}&security=tls"
        val hy = "hysteria2://opaque%3Atest@edge.example:443?sni=edge.example&fm=${encode(quic)}"
        val list = listOf(ws, masked, xhttp, hy, "$hy#Alias", "unsupported://example.invalid")
        val wrapped = Base64.getEncoder().encodeToString(list.joinToString("\r\n").toByteArray())
        val result = SubscriptionImporter().importSource(wrapped)
        assertEquals(
            listOf("vless", "vless", "vless", "hysteria2"),
            result.servers.map { it.protocol },
        )
        assertNull(result.selectedId)
        assertEquals(4, result.servers.map { it.id }.distinct().size)
        for (server in result.servers) assertEquals(server.id, ShareLink.parse(server.link)?.id)
        assertEquals(
            result.servers.last().id,
            ShareLink.parse(hy.replace("hysteria2:", "hy2:"))?.id,
        )
        assertNotNull(ShareLink.xrayInput(result.servers[1].link).expectedMask)
        assertTrue(result.servers.first().link.contains("heartbeatPeriod=15"))
        assertFalse(result.toString().contains("opaque"))
    }

    @Test
    fun arbitraryOutboundSettingsAndInvalidFragmentsCannotEnterTheStream() {
        val invalid =
            listOf(
                "{}",
                """{"tcp":[{"type":"fragment","settings":{"packets":"tlshello","length":"9-3"}}]}""",
                """{"tcp":[{"type":"fragment","settings":{"packets":"tlshello","length":"0"}}]}""",
                """{"tcp":[{"type":"custom","settings":{}}]}""",
                mask.replace("delay", "proxySettings"),
                mask.replace("tlshello", "other"),
                mask.dropLast(1) + ",\"udp\":[]}",
                "[".repeat(1000) + "]".repeat(1000),
            )
        for (param in invalid) assertNull(ShareLink.parse("$node?type=ws&fm=${encode(param)}"))
        assertNull(ShareLink.parse("$node?type=kcp&fm=${encode(mask)}"))
        assertNull(ShareLink.parse("$node?type=tcp&fm=${encode(mask)}&fm=${encode(mask)}"))
        assertNull(ShareLink.parse("$node?type=tcp&extra=${encode(extra)}"))
        assertNull(ShareLink.parse("$node?type=ws&heartbeatPeriod=-1"))
    }

    @Test
    fun extraDoesNotPermitAlternateDestinationsUnknownKeysOrInsecureTls() {
        for (value in
            listOf(
                """{"downloadSettings":{"address":"other.example"}}""",
                """{"headers":{"Host":"other.example"}}""",
                """{"xmux":{"unknown":4}}""",
                """{"xPaddingKey":"bad\r\nvalue"}""",
                """{"noSSEHeader":"true"}""",
                """{"security":"none"}""",
            )) assertNull(ShareLink.parse("$node?type=xhttp&extra=${encode(value)}"))
        for (suffix in
            listOf(
                "insecure=1",
                "allowInsecure=true",
                "security=none",
                "skip-cert-verify=1",
                "fm=${encode(mask)}",
                "fm=${encode(quic.replace("false","true"))}",
                "type=ws",
                "obfs-password=ignored",
            )) {
            assertNull(ShareLink.parse("hy2://opaque@node.example:443?$suffix"))
        }
    }

    @Test
    fun previousHeartbeatFreeIdentitySurvivesOnlyAnUnambiguousRefresh() = runBlocking {
        var text = "$node?type=ws&security=tls"
        val importer = SubscriptionImporter { text }
        val previous = importer.importSource("https://subscription.invalid/list")
        text += "&heartbeatPeriod=60"
        val next = importer.refresh(previous)
        assertEquals(previous.selectedId, next.selectedId)
        assertEquals(next.selectedId, importer.refresh(next).selectedId)
        assertTrue(next.selected!!.link.contains("heartbeatPeriod=60"))
        text += "\n" + text.replace("=60", "=30")
        val ambiguous = importer.refresh(previous)
        assertNull(ambiguous.selectedId)
        assertEquals(2, ambiguous.servers.size)
    }
}
