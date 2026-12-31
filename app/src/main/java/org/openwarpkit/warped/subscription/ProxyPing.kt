package org.openwarpkit.warped.subscription

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.openwarpkit.warped.model.PingTarget

internal const val PING_TIMEOUT_MS = 7000
private const val HEADER_LIMIT = 16 * 1024
private const val BODY_LIMIT = 256 * 1024

internal fun Socket.connectThroughProxy(
    port: Int,
    user: String,
    password: String,
    target: PingTarget,
) {
    soTimeout = PING_TIMEOUT_MS
    tcpNoDelay = true
    connect(InetSocketAddress("127.0.0.1", port), PING_TIMEOUT_MS)
    val output = getOutputStream()
    val input = DataInputStream(getInputStream())
    output.write(byteArrayOf(5, 1, 2))
    check(input.readUnsignedShort() == 0x0502)
    val name = user.encodeToByteArray()
    val secret = password.encodeToByteArray()
    require(name.size in 1..255 && secret.size in 1..255)
    output.write(
        byteArrayOf(1, name.size.toByte()) + name + byteArrayOf(secret.size.toByte()) + secret,
    )
    check(input.readUnsignedShort() == 0x0100)
    output.write(
        byteArrayOf(5, 1, 0, 3, target.host.length.toByte()) +
            target.host.encodeToByteArray() +
            byteArrayOf((target.port ushr 8).toByte(), target.port.toByte()),
    )
    check(input.readUnsignedShort() == 0x0500 && input.readUnsignedByte() == 0)
    val length =
        when (input.readUnsignedByte()) {
            1 -> 4
            3 -> input.readUnsignedByte()
            4 -> 16
            else -> error("SOCKS_ADDRESS")
        }
    input.readFully(ByteArray(length + 2))
}

internal fun InputStream.httpLine(limit: Int): String {
    val line = StringBuilder()
    while (line.length < limit) {
        val byte = read()
        check(byte >= 0)
        if (byte == 13) {
            check(read() == 10)
            return line.toString()
        }
        check(byte != 10)
        line.append(byte.toChar())
    }
    error("HTTP_HEADERS")
}

internal fun InputStream.responseBody(target: PingTarget, expected: Int? = null): Int {
    val status = httpLine(HEADER_LIMIT)
    check(status.startsWith("HTTP/1.1 "))
    val code = status.substringAfter(' ').substringBefore(' ').toIntOrNull()
    check(code != null && code in 200..299 && (!target.requireNoContent || code == 204))
    if (expected != null) check(code == expected)
    var remaining = HEADER_LIMIT - status.length - 2
    var length: Int? = null
    var chunked = false
    while (true) {
        val line = httpLine(remaining)
        remaining -= line.length + 2
        if (line.isEmpty()) break
        val value = line.substringAfter(':').trim()
        when (line.substringBefore(':').lowercase()) {
            "content-length" -> {
                check(length == null && !chunked)
                length = value.toIntOrNull()
                check(length != null && length in 0..BODY_LIMIT)
            }
            "transfer-encoding" -> {
                check(!chunked && length == null && value.equals("chunked", true))
                chunked = true
            }
        }
    }
    return when {
        code == 204 -> 0
        chunked -> -1
        else -> checkNotNull(length)
    }
}

internal fun InputStream.drainBody(
    length: Int,
    destination: OutputStream? = null,
    limit: Int = BODY_LIMIT,
) {
    if (length == 0) return
    val buffer = ByteArray(8192)
    var remaining = limit
    fun drain(size: Int) {
        check(size in 0..remaining)
        remaining -= size
        var left = size
        while (left > 0) {
            val n = read(buffer, 0, minOf(left, buffer.size))
            check(n > 0)
            destination?.write(buffer, 0, n)
            left -= n
        }
    }
    if (length >= 0) return drain(length)
    var budget = HEADER_LIMIT
    while (true) {
        val line = httpLine(budget)
        budget -= line.length + 2
        val size = checkNotNull(line.substringBefore(';').trim().toIntOrNull(16))
        if (size == 0) break
        drain(size)
        check(read() == 13 && read() == 10)
    }
    while (true) {
        val trailer = httpLine(budget)
        if (trailer.isEmpty()) return
        budget -= trailer.length + 2
    }
}

internal fun bestGetDelay(
    input: InputStream,
    output: OutputStream,
    start: Long,
    target: PingTarget = PingTarget.default,
    clock: () -> Long = System::nanoTime,
): Int {
    fun sample(since: Long): Long {
        output.write(target.request)
        output.flush()
        val length = input.responseBody(target)
        val elapsed = clock() - since
        input.drainBody(length)
        return elapsed
    }
    val first = sample(start)
    val second = sample(clock())
    return (minOf(first, second) / 1_000_000L).toInt()
}

internal suspend fun proxyGetDelay(
    port: Int,
    user: String,
    password: String,
    target: PingTarget,
): Int? =
    withTimeoutOrNull(PING_TIMEOUT_MS.toLong()) {
        suspendCancellableCoroutine { continuation ->
            val socket = Socket(Proxy.NO_PROXY)
            continuation.invokeOnCancellation {
                try {
                    socket.close()
                } catch (_: IOException) {}
            }
            val result =
                try {
                    socket.use {
                        val start = System.nanoTime()
                        socket.connectThroughProxy(port, user, password, target)
                        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                        (factory.createSocket(socket, target.host, target.port, true) as SSLSocket)
                            .use { tls ->
                                tls.soTimeout = PING_TIMEOUT_MS
                                tls.sslParameters =
                                    tls.sslParameters.apply {
                                        endpointIdentificationAlgorithm = "HTTPS"
                                    }
                                tls.startHandshake()
                                bestGetDelay(
                                    tls.inputStream.buffered(),
                                    tls.outputStream,
                                    start,
                                    target,
                                )
                            }
                    }
                } catch (_: Exception) {
                    null
                }
            continuation.resume(result)
        }
    }
