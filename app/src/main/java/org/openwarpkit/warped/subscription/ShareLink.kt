package org.openwarpkit.warped.subscription

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal fun decodeBase64Text(input: String): String =
    Base64.getDecoder()
        .decode(input.replace('-', '+').replace('_', '/'))
        .decodeToString(throwOnInvalidSequence = true)

internal object ShareLink {
    private val schemes = setOf("vless", "vmess", "trojan", "ss")
    private val transports =
        setOf(
            "raw",
            "tcp",
            "ws",
            "websocket",
            "grpc",
            "gun",
            "kcp",
            "mkcp",
            "httpupgrade",
            "xhttp",
            "splithttp",
        )
    private val supportedOptions =
        setOf(
            "type",
            "security",
            "sni",
            "fp",
            "alpn",
            "ech",
            "pcs",
            "vcn",
            "flow",
            "encryption",
            "pbk",
            "sid",
            "spx",
            "pqv",
            "host",
            "path",
            "headerType",
            "authority",
            "serviceName",
            "mode",
            "mtu",
            "tti",
        )

    fun parse(raw: String): SubscriptionServer? {
        if (raw.length > MAX_LINK_LENGTH || raw.none { it == ':' }) return null
        val scheme = raw.substringBefore("://").lowercase(Locale.ROOT)
        if (scheme !in schemes) return null
        return try {
            val body = raw.substringAfter("://").substringBefore('#')
            val label = decode(raw.substringAfter('#', ""))
            if (scheme == "vmess" && '@' !in body) legacyVmess(body, label)
            else parseUri(scheme, if (scheme == "ss") shadowsocks(body) else body, label)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseUri(scheme: String, body: String, label: String): SubscriptionServer {
        val uri = URI("$scheme://$body").parseServerAuthority()
        val host = requireNotNull(uri.host).lowercase(Locale.ROOT)
        require(host.isNotBlank() && '%' !in host && uri.port in 1..65535)
        require(uri.rawPath.isNullOrEmpty() || uri.rawPath == "/")
        val authority = "$host:${uri.port}"
        val credential = requireNotNull(uri.rawUserInfo)
        val user = decode(credential)
        require(user.isNotBlank() && user.none(Char::isISOControl))
        if (scheme == "vmess" || scheme == "vless") {
            require(user.none(Char::isWhitespace) && ':' !in user)
        }
        val options = readOptions(uri.rawQuery)
        if (scheme == "trojan") {
            require(options.getOrPut("security") { "tls" } in setOf("tls", "reality"))
        }
        val encoded = if (scheme == "ss") credential else encode(user)
        val link = "$scheme://$encoded@$authority" + query(options)
        require(link.length <= MAX_LINK_LENGTH)
        val id =
            Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(MessageDigest.getInstance("SHA-256").digest(link.toByteArray()))
        val name =
            label
                .filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }
                .trim()
                .take(128)
                .ifBlank { authority }
        return SubscriptionServer(id, name, scheme, link)
    }

    private fun readOptions(rawQuery: String?): MutableMap<String, String> {
        val options = mutableMapOf<String, String>()
        for (item in rawQuery.orEmpty().splitToSequence('&')) {
            if (item.isEmpty()) continue
            val key = decode(item.substringBefore('='))
            val value = decode(item.substringAfter('=', ""))
            require(value.none(Char::isISOControl))
            when (key.lowercase(Locale.ROOT)) {
                "insecure",
                "allowinsecure",
                "skipcertverify" -> require(value.lowercase(Locale.ROOT) in setOf("0", "false"))
                "plugin",
                "extra",
                "fm" -> require(value.isEmpty())
                else -> if (key in supportedOptions) require(options.put(key, value) == null)
            }
        }
        require(options.getOrDefault("type", "raw") in transports)
        require(options.getOrDefault("security", "none") in setOf("none", "tls", "reality"))
        if (options["security"] == "reality") require(!options["pbk"].isNullOrBlank())
        return options
    }

    private fun shadowsocks(body: String): String {
        val target = body.substringBefore('?')
        val plain = if ('@' in target) target else decodeBase64Text(target)
        val endpoint = plain.substringAfterLast('@', "")
        require(endpoint.isNotBlank())
        val info = plain.substringBeforeLast('@')
        val account = if (':' in info) decode(info) else decodeBase64Text(decode(info))
        val cipher = account.substringBefore(':')
        val secret = account.substringAfter(':', "")
        require(cipher.isNotBlank() && secret.isNotEmpty() && account.none(Char::isISOControl))
        val base = Base64.getUrlEncoder().withoutPadding().encodeToString(account.toByteArray())
        return "$base@$endpoint" + if ('?' in body) "?" + body.substringAfter('?') else ""
    }

    private fun legacyVmess(body: String, label: String): SubscriptionServer {
        val json = Json.parseToJsonElement(decodeBase64Text(body)).jsonObject
        fun field(key: String) = json[key]?.jsonPrimitive?.contentOrNull.orEmpty()

        val host = field("add")
        val port = field("port").toInt()
        val user = field("id")
        require(user.isNotBlank() && host.none { it in "@/?#%" })
        require(field("aid") in setOf("", "0"))
        val address = if (':' in host && !host.startsWith('[')) "[$host]" else host
        val network = field("net").ifBlank { "tcp" }
        val options =
            mutableMapOf(
                "type" to network,
                "security" to field("tls").ifBlank { "none" },
                "encryption" to field("scy").ifBlank { "auto" },
                "sni" to field("sni"),
                "alpn" to field("alpn"),
                "fp" to field("fp"),
            )
        if (network == "grpc" || network == "gun") {
            options["serviceName"] = field("path")
            options["authority"] = field("host")
            options["mode"] = field("type").takeIf { it == "multi" } ?: "gun"
        } else {
            options["host"] = field("host")
            options["path"] = field("path")
            options["headerType"] = field("type")
        }
        val uri = "${encode(user)}@$address:$port" + query(options.filterValues { it.isNotBlank() })
        return parseUri("vmess", uri, label.ifBlank { field("ps") })
    }

    private fun encode(text: String): String = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    private fun decode(text: String): String = URLDecoder.decode(text.replace("+", "%2B"), "UTF-8")

    private fun query(options: Map<String, String>): String =
        if (options.isEmpty()) ""
        else
            options.toSortedMap().entries.joinToString("&", prefix = "?") { (key, value) ->
                "$key=${encode(value)}"
            }
}
