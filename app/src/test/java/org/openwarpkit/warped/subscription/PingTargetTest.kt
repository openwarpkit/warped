package org.openwarpkit.warped.subscription

import java.io.ByteArrayOutputStream
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.openwarpkit.warped.model.PingTarget
import org.openwarpkit.warped.model.WarpSettings
import org.openwarpkit.warped.ui.ServerResults
import org.openwarpkit.warped.ui.revision
import org.openwarpkit.warped.vpn.EntryPlan

class PingTargetTest {
    private val noContent = "HTTP/1.1 204 No Content\r\n\r\n"
    private val custom =
        requireNotNull(PingTarget.parse("https://test.example:8443/check%20url?app=a%2Bb&v=2"))

    @Test
    fun oldSettingsUseGoogleAndTheSelectedUrlSurvivesSerialization() {
        val old = Json.decodeFromString<WarpSettings>("{}")
        assertEquals(PingTarget.GOOGLE, old.testUrl)
        for (url in listOf(PingTarget.CLOUDFLARE, custom.url)) {
            val settings = old.copy(testUrl = url)
            assertEquals(
                settings,
                Json.decodeFromString<WarpSettings>(Json.encodeToString(settings)),
            )
        }
    }

    @Test
    fun presetsRequireNoContentOnBothRequests() {
        for (url in listOf(PingTarget.GOOGLE, PingTarget.CLOUDFLARE)) {
            val target = requireNotNull(PingTarget.parse(url))
            val host = url.removePrefix("https://").substringBefore("/")
            assertEquals(host, target.host)
            assertEquals(443, target.port)
            val output = ByteArrayOutputStream()
            bestGetDelay(noContent.repeat(2).byteInputStream(), output, System.nanoTime(), target)
            assertEquals(
                "GET /generate_204 HTTP/1.1\r\nHost: $host\r\nConnection: keep-alive\r\n\r\n"
                    .repeat(2),
                output.toString("UTF-8"),
            )
            assertThrows(IllegalStateException::class.java) {
                bestGetDelay(
                    (noContent + "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n").byteInputStream(),
                    output,
                    0L,
                    target,
                )
            }
        }
    }

    @Test
    fun customTargetPreservesPortEscapesAndQueryAndConsumesBothBodies() {
        assertEquals(8443, custom.port)
        assertEquals("test.example", custom.host)
        val first = "HTTP/1.1 200 OK\r\ncontent-length: 4\r\n\r\ntest"
        val second =
            "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nok\r\n3;tag=1\r\nabc\r\n0\r\nX-Test: end\r\n\r\n"
        for (reply in listOf(first + second, second + first)) {
            val output = ByteArrayOutputStream()
            val input = reply.byteInputStream()
            val times = listOf(31, 34, 46).iterator()
            assertEquals(12, bestGetDelay(input, output, 0L, custom) { times.next() * 1_000_000L })
            assertEquals(-1, input.read())
            assertEquals(
                "GET /check%20url?app=a%2Bb&v=2 HTTP/1.1\r\nHost: test.example:8443\r\nConnection: keep-alive\r\n\r\n"
                    .repeat(2),
                output.toString("UTF-8"),
            )
        }
    }

    @Test
    fun acceptsRootIpv6AndInternationalHostsWithoutLocalDns() {
        val host = requireNotNull(PingTarget.parse("  https://тест.рф?x=1  "))
        assertEquals("xn--e1aybc.xn--p1ai", host.host)
        assertTrue(host.request.decodeToString().startsWith("GET /?x=1 HTTP/1.1"))
        val ipv6 = requireNotNull(PingTarget.parse("https://[2001:db8::1]:10443"))
        assertEquals("2001:db8::1", ipv6.host)
        assertTrue(ipv6.request.decodeToString().contains("Host: [2001:db8::1]:10443\r\n"))
    }

    @Test
    fun unsafeOrIncompleteInputsAndInvalidResponsesAreRejected() {
        for (url in
            listOf(
                "",
                "example.org",
                "http://example.org",
                "https://",
                "https:///path",
                "https://name:pw@test.example/",
                "https://a.example/#part",
                "https://a.example:",
                "https://a.example:0",
                "https://a.example:65536",
                "https://a.example:abc",
                "https://a.example/path\r\nInjected:1",
                "https://a.example/a b",
                "https://a.example/" + "x".repeat(2048),
            )) {
            assertNull(url.take(40), PingTarget.parse(url))
        }
        for (response in
            listOf(
                "302 Found\r\nContent-Length: 0\r\n\r\n",
                "404 Not Found\r\n\r\n",
                "200 OK\r\nContent-Length: 900000\r\n\r\n",
                "200 OK\r\nContent-Length: 1\r\n\r\n",
                "200 OK\r\nTransfer-Encoding: chunked\r\n\r\n-1\r\n",
                "200 OK\r\nTransfer-Encoding: chunked\r\nContent-Length: 0\r\n\r\n",
            )) {
            assertThrows(IllegalStateException::class.java) {
                bestGetDelay(
                    (noContent + "HTTP/1.1 " + response).byteInputStream(),
                    ByteArrayOutputStream(),
                    0L,
                    custom,
                )
            }
        }
    }

    @Test
    fun changingTheTargetNeverReusesAnotherTargetsResults() {
        val source = Subscription(null, emptyList(), null, 1)
        val results = ServerResults()
        val google = source.revision(EntryPlan())
        val other = source.revision(EntryPlan(), custom.url)
        assertNotEquals(google, other)
        results.forSource(source, google)["id"] = 40
        assertTrue(results.forSource(source, other).isEmpty())
        assertFalse(other.toString().contains(custom.url))
    }
}
