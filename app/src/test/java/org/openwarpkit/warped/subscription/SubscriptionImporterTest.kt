package org.openwarpkit.warped.subscription

import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionImporterTest {
    private val remote = "https://subscriptions.example.org/list?token=source-secret"
    private val user = "11111111-2222-4333-a444-555555555555"
    private val vless = "vless://$user@edge.example.org:443?type=tcp&security=tls"
    private val trojan = "trojan://test%2Bsecret@second.example.org:443"
    private val importer = SubscriptionImporter { error("unexpected request") }

    private fun encode(text: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())

    @Test
    fun directLinkImportsLocallyAndRedactsCredentials() = runBlocking {
        val subscription = importer.importSource("\uFEFF$vless#%D0%A1%D0%B5%D1%82%D1%8C%20A")
        val server = requireNotNull(subscription.selected)
        assertNull(subscription.url)
        assertEquals("Сеть A", server.name)
        assertEquals("vless", server.protocol)
        assertFalse(server.toString().contains(user))
        assertFalse(subscription.toString().contains(user))
        assertEquals(
            subscription,
            Json.decodeFromString<Subscription>(Json.encodeToString(subscription)),
        )
    }

    @Test
    fun plainAndWrappedSubscriptionDeduplicateChangedLabelsAndQueryOrder() = runBlocking {
        val moved = "vless://$user@EDGE.example.org:443?security=tls&type=tcp"
        val list = "#ignored\r\n$vless#First\r\ninvalid\r\n$moved#Second\r\n$trojan#More"
        val plain = importer.importSource(list)
        val wrapped = importer.importSource(encode(list).chunked(20).joinToString("\n"))
        assertEquals(listOf("First", "More"), plain.servers.map { it.name })
        assertEquals(plain.servers, wrapped.servers)
        assertNull(plain.selectedId)
        assertNotEquals(plain.servers.first().id, plain.servers.last().id)
        assertTrue(plain.servers.last().link.endsWith("?security=tls"))
    }

    @Test
    fun independentSubscriptionsKeepSelectedServerAfterRefreshAndClearRemovedSelection() =
        runBlocking {
            var body = "$vless#One\n$trojan#Two"
            val importer = SubscriptionImporter { url ->
                assertEquals(remote, url.toExternalForm())
                encode(body)
            }
            val first = importer.importSource(remote)
            val other = importer.importSource(remote)
            assertNotEquals(first.id, other.id)
            assertFalse(first.toString().contains("source-secret"))
            val selected = first.select(first.servers.last().id)
            body = "$trojan#Renamed\n$vless#One"
            val updated = importer.refresh(selected)
            assertEquals(first.id, updated.id)
            assertEquals(selected.selectedId, updated.selectedId)
            assertEquals("Renamed", updated.selected?.name)
            body = vless
            val removed = importer.refresh(updated)
            assertNull(removed.selected)
            assertNull(removed.selectedId)
            assertNull(importer.refresh(removed).selectedId)
            assertEquals(
                SubscriptionError.MISSING_SERVER,
                assertThrows(SubscriptionException::class.java) {
                        removed.select(selected.selectedId!!)
                    }
                    .reason,
            )
        }

    @Test
    fun malformedInputAndArbitraryXrayDocumentsAreNotImported() {
        val invalid =
            listOf(
                "",
                "file:///not-a-subscription",
                "https://bad host/list",
                "https://name:password@host.example/list",
                "https://host.example:65536/list",
                "http://host.example/list",
                "vless://$user@host.example:0",
                "vless://$user@host.example:65537",
                "vless://$user@host.example",
                "vless://$user@invalid host:443",
                "vless://$user@localhost:443/extra",
                "vless://@host.example:443",
                "vless://$user@host.example:443?security=tls&security=none",
                "vless://$user@host.example:443?type=ws&path=%0D%0Aevil",
                "vless://$user@host.example:443?type=xhttp&extra=%7B%7D",
                "$vless&allowInsecure=true",
                "$vless&plugin=arbitrary",
                "vmess://invalid-json",
                "ss://notbase64@host.example:443",
                "{\"inbounds\":[{}],\"outbounds\":[{\"protocol\":\"freedom\"}]}",
            )
        invalid.forEach { input ->
            val failure =
                assertThrows(SubscriptionException::class.java) {
                    runBlocking { importer.importSource(input) }
                }
            assertTrue(
                failure.reason in
                    setOf(SubscriptionError.INVALID_SOURCE, SubscriptionError.NO_SERVERS),
            )
        }
    }

    @Test
    fun legacyVmessAndShadowsocksNormalizeToCanonicalLinks() = runBlocking {
        val vmess =
            encode(
                """{"id":"$user","add":"host.example","port":"443","ps":"Node","net":"ws","path":"/a+b","tls":"tls"}""",
            )
        val ss = encode("aes-256-gcm:credential@ss.example:443")
        val canonical = encode("aes-256-gcm:credential")
        val result =
            importer.importSource("vmess://$vmess\nss://$ss#SS\nss://$canonical@ss.example:443")
        assertEquals(2, result.servers.size)
        val first = result.servers.first()
        assertEquals("Node", first.name)
        assertTrue(first.link.startsWith("vmess://$user@host.example:443?"))
        assertTrue(first.link.contains("path=%2Fa%2Bb"))
        assertEquals("ss://$canonical@ss.example:443", result.servers.last().link)
        result.servers.forEach { assertEquals(it.id, ShareLink.parse(it.link)?.id) }
    }

    @Test
    fun namesNeverContainControlMarksAndUnnamedAddressesAreSafe() = runBlocking {
        val result = importer.importSource("$vless#before%E2%80%AEafter%0D%0A\n$trojan")
        assertEquals(
            listOf("beforeafter", "second.example.org:443"),
            result.servers.map { it.name },
        )
        val ipv6 = importer.importSource("vless://$user@[2001:db8::1]:443")
        assertEquals("[2001:db8::1]:443", ipv6.selected?.name)
    }

    @Test
    fun downloadsAreBoundedAndExceptionsDoNotDiscloseTheSource() {
        val oversized = SubscriptionImporter { "A".repeat(2 * 1024 * 1024 + 1) }
        val large =
            assertThrows(SubscriptionException::class.java) {
                runBlocking { oversized.importSource(remote) }
            }
        assertEquals(SubscriptionError.TOO_LARGE, large.reason)
        val broken = SubscriptionImporter { throw IOException(remote) }
        val failure =
            assertThrows(SubscriptionException::class.java) {
                runBlocking { broken.importSource(remote) }
            }
        assertEquals(SubscriptionError.DOWNLOAD_FAILED, failure.reason)
        assertNull(failure.cause)
        assertFalse(failure.toString().contains(remote))
        val cancelled = SubscriptionImporter { throw CancellationException() }
        assertThrows(CancellationException::class.java) {
            runBlocking { cancelled.importSource(remote) }
        }
    }
}
