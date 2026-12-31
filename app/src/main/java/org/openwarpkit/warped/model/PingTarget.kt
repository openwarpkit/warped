package org.openwarpkit.warped.model

import java.net.IDN
import java.net.URI
import java.net.URISyntaxException

internal class PingTarget
private constructor(
    val url: String,
    val host: String,
    val port: Int,
    val request: ByteArray,
    val requireNoContent: Boolean,
) {
    companion object {
        const val GOOGLE = "https://www.gstatic.com/generate_204"
        const val CLOUDFLARE = "https://cp.cloudflare.com/generate_204"
        val default by lazy { checkNotNull(parse(GOOGLE)) }

        fun parse(value: String): PingTarget? {
            val url = value.trim()
            if (url.length !in 1..2048 || url.any { it.isWhitespace() || it.isISOControl() })
                return null
            try {
                val uri = URI(url)
                val authority = uri.rawAuthority ?: return null
                if (
                    !uri.scheme.equals("https", true) ||
                        uri.rawFragment != null ||
                        '@' in authority ||
                        '%' in authority ||
                        authority.endsWith(':')
                )
                    return null
                val address =
                    if (authority.startsWith('[')) authority
                    else {
                        val name = authority.substringBefore(':')
                        IDN.toASCII(name, IDN.USE_STD3_ASCII_RULES) + authority.removePrefix(name)
                    }
                val server = URI("https://$address").parseServerAuthority()
                val host = server.host?.removeSurrounding("[", "]") ?: return null
                val port = if (server.port == -1) 443 else server.port
                if (host.length !in 1..253 || port !in 1..65535) return null
                val path =
                    uri.rawPath.orEmpty().ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
                val resource =
                    URI("https://$address$path").toASCIIString().removePrefix("https://$address")
                val request =
                    "GET $resource HTTP/1.1\r\nHost: $address\r\nConnection: keep-alive\r\n\r\n"
                val preset =
                    port == 443 &&
                        resource == "/generate_204" &&
                        (host.equals("www.gstatic.com", true) ||
                            host.equals("cp.cloudflare.com", true))
                return PingTarget(url, host, port, request.encodeToByteArray(), preset)
            } catch (_: URISyntaxException) {
                return null
            } catch (_: IllegalArgumentException) {
                return null
            }
        }
    }
}
