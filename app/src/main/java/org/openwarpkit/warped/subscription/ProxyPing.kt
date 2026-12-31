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

internal const val PING_TIMEOUT_MS = 7000
private const val HOST = "www.gstatic.com"
private val request =
    "GET /generate_204 HTTP/1.1\r\nHost: $HOST\r\nConnection: keep-alive\r\n\r\n"
        .encodeToByteArray()

private fun Socket.connectThroughProxy(port: Int, user: String, password: String) {
    soTimeout = PING_TIMEOUT_MS
    tcpNoDelay = true
    connect(InetSocketAddress("127.0.0.1", port), PING_TIMEOUT_MS)
    val output = getOutputStream()
    val input = DataInputStream(getInputStream())
    output.write(byteArrayOf(5, 1, 2))
    check(input.readUnsignedShort() == 0x0502)
    output.write(
        byteArrayOf(1, user.length.toByte()) +
            user.encodeToByteArray() +
            byteArrayOf(password.length.toByte()) +
            password.encodeToByteArray(),
    )
    check(input.readUnsignedShort() == 0x0100)
    output.write(
        byteArrayOf(5, 1, 0, 3, HOST.length.toByte()) +
            HOST.encodeToByteArray() +
            byteArrayOf(1, 0xbb.toByte()),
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

private fun InputStream.expectNoContent() {
    val headers = StringBuilder()
    var tail = 0
    repeat(16 * 1024) {
        val byte = read()
        check(byte >= 0)
        headers.append(byte.toChar())
        tail = (tail shl 8) or byte
        if (tail == 0x0d0a0d0a) {
            val status = headers.toString().substringBefore("\r\n")
            check(status == "HTTP/1.1 204" || status.startsWith("HTTP/1.1 204 "))
            return
        }
    }
    error("HTTP_HEADERS")
}

internal fun bestGetDelay(
    input: InputStream,
    output: OutputStream,
    start: Long,
    clock: () -> Long = System::nanoTime,
): Int {
    fun sample(since: Long): Long {
        output.write(request)
        output.flush()
        input.expectNoContent()
        return clock() - since
    }
    val first = sample(start)
    val second = sample(clock())
    return (minOf(first, second) / 1_000_000L).toInt()
}

internal suspend fun proxyGetDelay(port: Int, user: String, password: String): Int? =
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
                        socket.connectThroughProxy(port, user, password)
                        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                        (factory.createSocket(socket, HOST, 443, true) as SSLSocket).use { tls ->
                            tls.soTimeout = PING_TIMEOUT_MS
                            tls.sslParameters =
                                tls.sslParameters.apply {
                                    endpointIdentificationAlgorithm = "HTTPS"
                                }
                            tls.startHandshake()
                            bestGetDelay(tls.inputStream.buffered(), tls.outputStream, start)
                        }
                    }
                } catch (_: Exception) {
                    null
                }
            continuation.resume(result)
        }
    }
