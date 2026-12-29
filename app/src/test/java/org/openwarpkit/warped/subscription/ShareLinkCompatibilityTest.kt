package org.openwarpkit.warped.subscription

import java.net.URI
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareLinkCompatibilityTest {
    private val importer = SubscriptionImporter { error("Unexpected download") }
    private val user = "11111111-2222-4333-a444-555555555555"
    private val endpoint = "127.0.0.1:9"
    private val node = "vless://$user@$endpoint?security=tls&type=tcp"

    private fun standard(value: String) = Base64.getEncoder().encodeToString(value.toByteArray())

    private fun urlSafe(value: String) =
        Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray())

    @Test
    fun wrappedListsKeepTheirFirstNodeAcrossEncodingAndBomVariants() = runBlocking {
        val text = "$node#Alpha\r\ntrojan://fixture@$endpoint#Beta"
        val expected = importer.importSource(text)
        for (input in
            listOf(
                standard(text),
                urlSafe(text),
                standard("\uFEFF$text"),
                urlSafe("\uFEFF$text"),
            )) {
            val decoded = importer.importSource(input.chunked(31).joinToString("\r\n"))
            assertEquals(listOf("vless", "trojan"), decoded.servers.map { it.protocol })
            assertEquals(expected.servers, decoded.servers)
            assertEquals(expected.selectedId, decoded.selectedId)
        }
    }

    @Test
    fun legacyShadowsocksTreatsDecodedPasswordAsOpaqueBytes() = runBlocking {
        for ((plain, encoded) in
            listOf(
                "a%41+b" to "a%2541%2Bb",
                "end%" to "end%25",
                "part:a@b%" to "part%3Aa%40b%25",
            )) {
            val method = "aes-256-gcm"
            val account = "$method:$plain"
            val legacy = standard("$account@$endpoint")
            val variants =
                listOf(
                    "ss://$legacy",
                    "ss://${urlSafe(account)}@$endpoint",
                    "ss://$method:$encoded@$endpoint",
                )
            val nodes = variants.map { requireNotNull(importer.importSource(it).selected) }
            for (server in nodes) {
                assertEquals("ss", server.protocol)
                assertTrue(decodeBase64Text(URI(server.link).rawUserInfo) == account)
                assertEquals(server.id, ShareLink.parse(server.link)?.id)
            }
            assertEquals(1, nodes.map { it.id }.distinct().size)
        }
    }

    @Test
    fun legacyVmessBomAndLabelCannotReplaceTheChosenNode() = runBlocking {
        val json =
            """{"v":"2","add":"127.0.0.1","port":"9","id":"$user","aid":0,"net":"ws","path":"/a+b","tls":"tls","ps":"서울"}"""
        val normal = requireNotNull(importer.importSource("vmess://${standard(json)}").selected)
        val bom =
            requireNotNull(importer.importSource("vmess://${urlSafe("\uFEFF$json")}#Beta").selected)
        assertEquals(normal.id, bom.id)
        assertEquals(normal.link, bom.link)
        assertEquals("Beta", bom.name)
        assertTrue(bom.link.contains("path=%2Fa%2Bb"))
    }

    @Test
    fun fragmentChangesDoNotDropAnOtherwiseValidNode() = runBlocking {
        val original = requireNotNull(importer.importSource("$node#Alpha").selected)
        val annotated = requireNotNull(importer.importSource("$node#Load 25%").selected)
        assertEquals(original.id, annotated.id)
        assertEquals("Load 25%", annotated.name)
        assertFalse(annotated.link.contains("#"))
    }

    @Test
    fun multiSchemeRefreshKeepsTheExplicitSelection() = runBlocking {
        val legacy = standard("""{"add":"127.0.0.1","port":9,"id":"$user","net":"tcp","aid":"0"}""")
        val links =
            listOf(
                "$node#Alpha",
                "vmess://$legacy#Beta",
                "trojan://fixture@$endpoint#Gamma",
                "ss://${urlSafe("aes-256-gcm:fixture")}@$endpoint#Delta",
            )
        var body = standard(links.joinToString("\n"))
        val remote = SubscriptionImporter { body }
        val first = remote.importSource("https://source.invalid/subscription")
        assertEquals(listOf("vless", "vmess", "trojan", "ss"), first.servers.map { it.protocol })
        val selected = first.select(first.servers[1].id)
        body = urlSafe(links.reversed().joinToString("\r\n").replace("#Beta", "#Renamed"))
        val updated = remote.refresh(selected)
        assertEquals(first.id, updated.id)
        assertEquals(selected.selectedId, updated.selectedId)
        assertEquals("Renamed", updated.selected?.name)
    }
}
