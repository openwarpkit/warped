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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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
