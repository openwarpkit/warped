package org.openwarpkit.warped.vpn

import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import java.util.Base64
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.openwarpkit.warped.model.ExitLocation
import org.openwarpkit.warped.model.LocalProxy
import org.openwarpkit.warped.model.PingTarget
import org.openwarpkit.warped.model.isIpLiteral
import org.openwarpkit.warped.subscription.connectThroughProxy
import org.openwarpkit.warped.subscription.drainBody
import org.openwarpkit.warped.subscription.httpLine
import org.openwarpkit.warped.subscription.responseBody

internal fun parseExitTrace(body: String): ExitLocation.Known? {
    if (body.length > 4096) return null
    val lines = body.lineSequence().toList()
    fun field(key: String) = lines.singleOrNull { it.startsWith("$key=") }?.substringAfter('=')
    if (field("warp") !in setOf("on", "plus")) return null
    val ip = field("ip")?.takeIf { it.isIpLiteral() }
    val country = field("loc")?.takeIf { it in countries }
    val colo = field("colo")?.takeIf { it.length == 3 && it.all { ch -> ch in 'A'..'Z' } }
    if (ip == null && ((colo == null && country == null) || lines.any { it.startsWith("ip=") }))
        return null
    return ExitLocation.Known(ip.orEmpty(), country, colo)
}

private val countries = Locale.getISOCountries().toSet() + "XK"

private val trace = checkNotNull(PingTarget.parse("https://www.cloudflare.com/cdn-cgi/trace"))

private fun Socket.openTraceProxy(proxy: LocalProxy) {
    val login = proxy.credentials
    if (proxy.socksPort != null && login != null) {
        connectThroughProxy(proxy.socksPort, login.username, login.password, trace)
        return
    }
    val address = "${trace.host}:${trace.port}"
    soTimeout = 5000
    connect(InetSocketAddress("127.0.0.1", checkNotNull(proxy.httpPort)), 5000)
    val request = buildString {
        append("CONNECT $address HTTP/1.1\r\nHost: $address\r\n")
        if (login != null) {
            val pair = "${login.username}:${login.password}".encodeToByteArray()
            append("Proxy-Authorization: Basic ")
                .append(Base64.getEncoder().encodeToString(pair))
                .append("\r\n")
        }
        append("\r\n")
    }
    getOutputStream().write(request.encodeToByteArray())
    val stream = getInputStream()
    check(stream.httpLine(1024).startsWith("HTTP/1.1 200 "))
    var left = 8192
    while (true) {
        val header = stream.httpLine(left)
        if (header.isEmpty()) break
        left -= header.length + 2
    }
}

private suspend fun lookupLocalProxy(proxy: LocalProxy): ExitLocation.Known? =
    suspendCancellableCoroutine { continuation ->
        val socket = Socket(Proxy.NO_PROXY)
        continuation.invokeOnCancellation {
            try {
                socket.close()
            } catch (_: java.io.IOException) {}
        }
        val result =
            try {
                socket.use {
                    socket.openTraceProxy(proxy)
                    val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                    (factory.createSocket(socket, trace.host, trace.port, true) as SSLSocket).use {
                        tls ->
                        tls.soTimeout = 5000
                        tls.sslParameters =
                            tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                        tls.startHandshake()
                        tls.outputStream.write(trace.request)
                        val stream = tls.inputStream.buffered()
                        val body = ByteArrayOutputStream()
                        stream.drainBody(stream.responseBody(trace, 200), body, 4096)
                        parseExitTrace(body.toString("UTF-8"))
                    }
                }
            } catch (_: Exception) {
                null
            }
        continuation.resume(result)
    }

internal suspend fun lookupExit(port: Int, proxy: LocalProxy? = null): ExitLocation =
    withContext(Dispatchers.IO) {
        val tunnel = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))
        repeat(2) { attempt ->
            if (attempt > 0) delay(1500)
            val exit =
                if (proxy != null && (proxy.credentials != null || proxy.socksPort == null))
                    lookupLocalProxy(proxy)
                else
                    suspendCancellableCoroutine<ExitLocation.Known?> { continuation ->
                        val result =
                            try {
                                val url = URL("https://www.cloudflare.com/cdn-cgi/trace")
                                val connection = url.openConnection(tunnel) as HttpsURLConnection
                                continuation.invokeOnCancellation { connection.disconnect() }
                                try {
                                    connection.instanceFollowRedirects = false
                                    connection.useCaches = false
                                    connection.connectTimeout = 5000
                                    connection.readTimeout = 5000
                                    connection.setRequestProperty("Connection", "close")
                                    if (connection.responseCode != 200) null
                                    else {
                                        connection.inputStream.bufferedReader(Charsets.UTF_8).use {
                                            reader ->
                                            val buffer = CharArray(4097)
                                            var count = 0
                                            while (count < buffer.size) {
                                                val n =
                                                    reader.read(buffer, count, buffer.size - count)
                                                if (n < 0) break
                                                count += n
                                            }
                                            parseExitTrace(String(buffer, 0, count))
                                        }
                                    }
                                } finally {
                                    connection.disconnect()
                                }
                            } catch (_: Exception) {
                                null
                            }
                        continuation.resume(result)
                    }
            if (exit != null) return@withContext exit
        }
        ExitLocation.Unavailable
    }
