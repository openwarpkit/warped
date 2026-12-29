package org.openwarpkit.warped.subscription

import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.net.URI
import java.security.cert.Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openwarpkit.warped.BuildConfig
import org.openwarpkit.warped.control.refreshScheduled
import org.openwarpkit.warped.model.WarpSettings
import org.openwarpkit.warped.storage.MemoryVault
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.storage.WarpRepository

class SubscriptionDownloadTest {
    private val url = "https://source.invalid/list"
    private val node = "trojan://fixture@node.invalid:443"
    private val maxBytes = 2 * 1024 * 1024

    private class Connection(
        private val body: InputStream = ByteArrayInputStream(ByteArray(0)),
        private val status: Int = 200,
        private val length: Long = -1,
    ) : HttpsURLConnection(URI("https://source.invalid/list").toURL()) {
        var opens = 0
        var closes = 0
        var disconnects = 0

        override fun getResponseCode() = status

        override fun getContentLengthLong() = length

        override fun getInputStream(): InputStream {
            opens++
            return object : FilterInputStream(body) {
                override fun close() {
                    closes++
                    super.close()
                }
            }
        }

        override fun disconnect() {
            disconnects++
        }

        override fun connect() = error("Unexpected network call")

        override fun usingProxy() = false

        override fun getCipherSuite() = error("Unexpected TLS call")

        override fun getLocalCertificates(): Array<Certificate>? = null

        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }

    @Test
    fun stableDeviceHeaderIsIndependentOfModelVersionAndSubscription() = runBlocking {
        suspend fun request(id: String, model: String, target: String): Connection {
            val connection = Connection(node.byteInputStream())
            downloadSubscription(URI(target).toURL(), { SubscriptionDevice(id, model) }) {
                connection
            }
            return connection
        }
        val first = request("00123456789abcde", "Example model", url)
        val id = checkNotNull(first.getRequestProperty("x-hwid"))
        assertEquals("548a026cff6d4f98", id)
        assertTrue(id.matches(Regex("[a-f0-9]{16}")))
        assertNotEquals("00123456789abcde", id)
        assertEquals("Warped/" + BuildConfig.VERSION_NAME, first.getRequestProperty("User-Agent"))
        assertEquals("Android", first.getRequestProperty("x-device-os"))
        assertEquals("Example model", first.getRequestProperty("x-device-model"))
        val next = request("123456789ABCDE", "Changed", "https://other.example/link")
        assertEquals(id, next.getRequestProperty("x-hwid"))
        val other = request("00123456789abcdf", "Example model", url)
        assertNotEquals(id, other.getRequestProperty("x-hwid"))
        for (missing in listOf("", "00000000", "null", "invalid", "1234567890abcdef0")) {
            assertThrows(IllegalArgumentException::class.java) {
                SubscriptionDevice(missing, "Test")
            }
        }
    }

    @Test
    fun noIdentifyingHeadersForGithubOrAnyMirror() = runBlocking {
        val hosts =
            listOf(
                "github.com",
                "www.github.com",
                "raw.githubusercontent.com",
                "raw.githubusercontent.com.",
                "cdn.jsdelivr.net",
                "gcore.jsdelivr.net",
                "fastly.jsdelivr.net",
                "cdn.statically.io",
                "raw.bgithub.xyz",
            )
        for (host in hosts) {
            val connection = Connection(node.byteInputStream())
            downloadSubscription(
                URI("https://$host/a/b/main/list").toURL(),
                { error("Unexpected device lookup") },
            ) {
                connection
            }
            for (header in listOf("x-hwid", "x-device-os", "x-device-model")) assertNull(
                connection.getRequestProperty(header),
            )
            assertFalse(connection.instanceFollowRedirects)
        }
    }

    @Test
    fun addAndBothRefreshPathsReuseIdentityWithoutPersistingIt() = runBlocking {
        val seen = mutableListOf<String>()
        val vault = MemoryVault(WarpData(settings = WarpSettings(refreshSubscriptions = true)))
        val importer = SubscriptionImporter { source ->
            val connection = Connection(node.byteInputStream())
            val response =
                downloadSubscription(
                    source,
                    { SubscriptionDevice("1234567890abcdef", "Example\r\nPhone") },
                ) {
                    connection
                }
            seen.add(checkNotNull(connection.getRequestProperty("x-hwid")))
            assertEquals("ExamplePhone", connection.getRequestProperty("x-device-model"))
            response
        }
        val repo = WarpRepository(vault, importer)
        val id = repo.add(url)
        repo.refresh(id)
        assertFalse(repo.refreshScheduled(0))
        assertEquals(3, seen.size)
        assertEquals(1, seen.distinct().size)
        val saved = kotlinx.serialization.json.Json.encodeToString(repo.read())
        assertFalse(saved.contains(seen.first()))
    }

    private fun importer(connection: Connection) = SubscriptionImporter { url ->
        downloadSubscription(url) {
            assertEquals(this.url, it.toExternalForm())
            connection
        }
    }

    @Test
    fun acceptedResponseAtTheByteLimitDisablesRedirectsAndCaches() = runBlocking {
        val bytes = node.padEnd(maxBytes).toByteArray()
        val connection = Connection(bytes.inputStream(), length = bytes.size.toLong())
        val result = importer(connection).importSource(url)
        assertEquals("trojan", result.selected?.protocol)
        assertFalse(connection.instanceFollowRedirects)
        assertFalse(connection.useCaches)
        assertEquals("identity", connection.getRequestProperty("Accept-Encoding"))
        assertEquals("no-store", connection.getRequestProperty("Cache-Control"))
        assertEquals(10_000, connection.connectTimeout)
        assertEquals(12_000, connection.readTimeout)
        assertEquals(1, connection.opens)
        assertEquals(1, connection.closes)
        assertEquals(1, connection.disconnects)
    }

    @Test
    fun failedRefreshReleasesConnectionAndRetainsEverySavedField() = runBlocking {
        val previous = SubscriptionImporter { node }.importSource(url)
        val before = WarpData().put(previous)
        val tooMany = (1..2049).joinToString("\n") { "trojan://fixture@node-$it.invalid:443" }
        val cases =
            listOf(
                Connection(status = 302) to SubscriptionError.DOWNLOAD_FAILED,
                Connection(status = 503) to SubscriptionError.DOWNLOAD_FAILED,
                Connection(length = maxBytes + 1L) to SubscriptionError.TOO_LARGE,
                Connection(ByteArray(maxBytes + 1).inputStream()) to SubscriptionError.TOO_LARGE,
                Connection(byteArrayOf(0xc3.toByte()).inputStream()) to
                    SubscriptionError.DOWNLOAD_FAILED,
                Connection(node.byteInputStream(), length = node.length + 10L) to
                    SubscriptionError.DOWNLOAD_FAILED,
                Connection(tooMany.byteInputStream()) to SubscriptionError.TOO_LARGE,
                Connection("other://invalid".byteInputStream()) to SubscriptionError.NO_SERVERS,
            )
        for ((index, sample) in cases.withIndex()) {
            val (connection, expected) = sample
            val vault = MemoryVault(before)
            val repo = WarpRepository(vault, importer(connection))
            val error =
                runCatching { repo.refresh(previous.id) }.exceptionOrNull() as SubscriptionException
            assertEquals(expected, error.reason)
            assertNull(error.cause)
            assertFalse(error.toString().contains(url))
            assertEquals(if (index < 3) 0 else 1, connection.opens)
            assertEquals(connection.opens, connection.closes)
            assertEquals(1, connection.disconnects)
            assertEquals(0, vault.writes)
            assertEquals(before, repo.data.value)
            assertEquals(before, WarpRepository(vault).read())
        }
    }

    @Test
    fun cancelledBlockingReadClosesTheStreamAndNeverPublishes() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val stream =
            object : InputStream() {
                override fun read(): Int {
                    entered.complete(Unit)
                    check(release.await(10, TimeUnit.SECONDS))
                    return -1
                }
            }
        val connection = Connection(stream)
        val previous = SubscriptionImporter { node }.importSource(url)
        val before = WarpData().put(previous)
        val vault = MemoryVault(before)
        val repo = WarpRepository(vault, importer(connection))
        val job = async { repo.refresh(previous.id) }
        try {
            withTimeout(5_000) { entered.await() }
            withTimeout(5_000) { job.cancelAndJoin() }
        } finally {
            release.countDown()
        }
        assertTrue(job.isCancelled)
        assertEquals(1, connection.closes)
        assertEquals(1, connection.disconnects)
        assertEquals(0, vault.writes)
        assertEquals(before, repo.read())
    }

    @Test
    fun requestDeadlineMapsToDownloadFailure() = runBlocking {
        val importer = SubscriptionImporter(timeoutMillis = 50) { awaitCancellation() }
        val failure =
            runCatching { importer.importSource(url) }.exceptionOrNull() as SubscriptionException
        assertEquals(SubscriptionError.DOWNLOAD_FAILED, failure.reason)
        assertNull(failure.cause)
    }
}
