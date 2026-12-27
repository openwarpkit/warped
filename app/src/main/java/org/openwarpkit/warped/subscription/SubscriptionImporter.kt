package org.openwarpkit.warped.subscription

import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class SubscriptionImporter
internal constructor(
    private val timeoutMillis: Long = 30_000,
    private val download: suspend (URL) -> String,
) {
    constructor() : this(download = { downloadSubscription(it) })

    internal fun sourceUrl(input: String): URL? {
        if (input.length > MAX_BYTES) throw SubscriptionException(SubscriptionError.TOO_LARGE)
        val source = input.trim { it.isWhitespace() || it == '\uFEFF' }
        if (source.isEmpty()) throw SubscriptionException(SubscriptionError.INVALID_SOURCE)
        return if (source.startsWith("https://", ignoreCase = true) && !source.contains('\n')) {
            subscriptionUrl(source)
        } else null
    }

    suspend fun importSource(input: String, previous: Subscription? = null): Subscription =
        withContext(Dispatchers.Default) {
            checkSize(input)
            val url = sourceUrl(input)
            val servers = parseServers(if (url == null) input else fetch(url))
            val selectedId =
                if (previous == null) servers.singleOrNull()?.id
                else previous.selectedId?.takeIf { selected -> servers.any { it.id == selected } }
            val current =
                Subscription(url?.toExternalForm(), servers, selectedId, System.currentTimeMillis())
            if (previous == null) current else current.copy(id = previous.id)
        }

    suspend fun refresh(previous: Subscription): Subscription {
        val url = previous.url ?: throw SubscriptionException(SubscriptionError.INVALID_SOURCE)
        return importSource(subscriptionUrl(url).toExternalForm(), previous)
    }

    private suspend fun fetch(url: URL): String =
        try {
            withTimeoutOrNull(timeoutMillis) { download(url) }
                ?: throw SubscriptionException(SubscriptionError.DOWNLOAD_FAILED)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SubscriptionException) {
            throw e
        } catch (_: Exception) {
            throw SubscriptionException(SubscriptionError.DOWNLOAD_FAILED)
        }

    private fun subscriptionUrl(source: String): URL =
        try {
            require(source.length <= MAX_LINK_LENGTH)
            val uri = URI(source).parseServerAuthority()
            require(uri.scheme.equals("https", ignoreCase = true))
            require(!uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.rawFragment == null)
            require(!uri.rawAuthority.endsWith(':') && (uri.port == -1 || uri.port in 1..65535))
            uri.toURL()
        } catch (_: Exception) {
            throw SubscriptionException(SubscriptionError.INVALID_SOURCE)
        }

    private suspend fun parseServers(text: String): List<SubscriptionServer> {
        checkSize(text)
        val raw = text.trim { it.isWhitespace() || it == '\uFEFF' }
        val decoded =
            if ("://" in raw) raw
            else {
                try {
                    decodeBase64Text(raw.filterNot { it.isWhitespace() })
                } catch (_: Exception) {
                    throw SubscriptionException(SubscriptionError.INVALID_SOURCE)
                }
            }
        val servers = linkedMapOf<String, SubscriptionServer>()
        for (line in decoded.lineSequence()) {
            currentCoroutineContext().ensureActive()
            val server = ShareLink.parse(line.trim()) ?: continue
            servers.putIfAbsent(server.id, server)
            if (servers.size > MAX_SERVERS) throw SubscriptionException(SubscriptionError.TOO_LARGE)
        }
        if (servers.isEmpty()) throw SubscriptionException(SubscriptionError.NO_SERVERS)
        return servers.values.toList()
    }

    private fun checkSize(text: String) {
        if (text.length > MAX_BYTES || text.toByteArray().size > MAX_BYTES) {
            throw SubscriptionException(SubscriptionError.TOO_LARGE)
        }
    }
}

private const val MAX_BYTES = 2 * 1024 * 1024
private const val MAX_SERVERS = 2_048
internal const val MAX_LINK_LENGTH = 16 * 1024

internal suspend fun downloadSubscription(
    url: URL,
    open: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
): String {
    val context = currentCoroutineContext()
    return runInterruptible(Dispatchers.IO) {
        val connection = open(url)
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 12_000
            connection.setRequestProperty("Accept-Encoding", "identity")
            connection.setRequestProperty("Cache-Control", "no-store")
            if (connection.responseCode != 200) {
                throw SubscriptionException(SubscriptionError.DOWNLOAD_FAILED)
            }
            val expected = connection.contentLengthLong
            if (expected > MAX_BYTES) {
                throw SubscriptionException(SubscriptionError.TOO_LARGE)
            }
            connection.inputStream.use { stream ->
                val result = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    context.ensureActive()
                    val n = stream.read(buffer)
                    if (n < 0) break
                    if (n > MAX_BYTES - result.size()) {
                        throw SubscriptionException(SubscriptionError.TOO_LARGE)
                    }
                    result.write(buffer, 0, n)
                }
                if (expected >= 0 && result.size().toLong() != expected) {
                    throw SubscriptionException(SubscriptionError.DOWNLOAD_FAILED)
                }
                result.toByteArray().decodeToString(throwOnInvalidSequence = true)
            }
        } finally {
            connection.disconnect()
        }
    }
}
