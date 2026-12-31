package org.openwarpkit.warped.vpn

import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.openwarpkit.warped.model.ExitLocation
import org.openwarpkit.warped.model.isIpLiteral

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

internal suspend fun lookupExit(port: Int): ExitLocation =
    withContext(Dispatchers.IO) {
        val tunnel = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))
        repeat(2) { attempt ->
            if (attempt > 0) delay(1500)
            val exit =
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
                                            val n = reader.read(buffer, count, buffer.size - count)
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
