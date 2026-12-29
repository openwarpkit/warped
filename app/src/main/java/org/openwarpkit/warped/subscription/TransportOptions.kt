package org.openwarpkit.warped.subscription

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal object TransportOptions {
    private val range = Regex("[0-9]{1,9}(-[0-9]{1,9})?")
    private val muxFields =
        setOf(
            "maxConcurrency",
            "maxConnections",
            "cMaxReuseTimes",
            "cMaxLifetimeMs",
            "hMaxRequestTimes",
            "hMaxReusableSecs",
            "hKeepAlivePeriod",
        )
    private val xhttpRanges =
        setOf(
            "xPaddingBytes",
            "sessionIDLength",
            "scMaxBufferedPosts",
            "scMaxEachPostBytes",
            "scMinPostsIntervalMs",
            "scStreamUpServerSecs",
            "uplinkChunkSize",
        )
    private val xhttpNames =
        setOf(
            "xPaddingKey",
            "xPaddingHeader",
            "xPaddingMethod",
            "seqKey",
            "sessionKey",
            "sessionIDKey",
            "sessionIDTable",
            "uplinkDataKey",
        )
    private val xhttpPositions =
        setOf(
            "xPaddingPlacement",
            "sessionPlacement",
            "sessionIDPlacement",
            "seqPlacement",
            "uplinkDataPlacement",
        )

    fun validate(scheme: String, options: MutableMap<String, String>) {
        val network = options["type"] ?: "raw"
        options["fm"]?.let {
            val mask = parse(it)
            if (scheme == "hysteria2") validateQuic(mask)
            else {
                require(
                    network in
                        setOf(
                            "raw",
                            "tcp",
                            "ws",
                            "websocket",
                            "grpc",
                            "gun",
                            "xhttp",
                            "splithttp",
                            "httpupgrade",
                        ),
                )
                validateFragment(mask)
            }
            options["fm"] = mask.toString()
        }
        options["extra"]?.let {
            require(network == "xhttp" || network == "splithttp")
            val extra = parse(it)
            validateXhttp(extra)
            options["extra"] = extra.toString()
        }
        options["heartbeatPeriod"]?.let {
            require(network == "ws" || network == "websocket")
            require(it.toIntOrNull() in 0..86400)
        }
    }

    private fun parse(text: String): JsonObject {
        require(text.length in 2..8192)
        var depth = 0
        var quoted = false
        var escaped = false
        for (ch in text) {
            when {
                escaped -> escaped = false
                quoted && ch == '\\' -> escaped = true
                ch == '"' -> quoted = !quoted
                !quoted && (ch == '[' || ch == '{') -> require(++depth <= 6)
                !quoted && (ch == ']' || ch == '}') -> require(--depth >= 0)
            }
        }
        return Json.parseToJsonElement(text).jsonObject.also { require(it.isNotEmpty()) }
    }

    private fun validateFragment(mask: JsonObject) {
        require(mask.keys == setOf("tcp"))
        val layer = mask.getValue("tcp").jsonArray.single().jsonObject
        require(layer.keys == setOf("type", "settings"))
        require(layer["type"] == JsonPrimitive("fragment"))
        val settings = layer.getValue("settings").jsonObject
        require("length" in settings && "packets" in settings)
        for ((key, value) in settings) {
            when (key) {
                "packets" -> if (value != JsonPrimitive("tlshello")) checkRange(value, 1, 65535)
                "length" -> checkRange(value, 1, 65535)
                "delay",
                "interval" -> checkRange(value, 0, 60000)
                "maxSplit" -> checkRange(value, 0, 65535)
                else -> error("UNSUPPORTED_FRAGMENT")
            }
        }
    }

    private fun validateQuic(mask: JsonObject) {
        require(mask.keys == setOf("quicParams"))
        val params = mask.getValue("quicParams").jsonObject
        require(params.isNotEmpty())
        for ((key, value) in params) {
            when (key) {
                "debug" -> require(value == JsonPrimitive(false))
                "congestion" ->
                    require(
                        value.jsonPrimitive.content in
                            setOf("bbr", "brutal", "reno", "cubic", "auto"),
                    )
                else -> error("UNSUPPORTED_QUIC")
            }
        }
    }

    private fun validateXhttp(extra: JsonObject) {
        for ((key, value) in extra) {
            when (key) {
                "xmux" -> {
                    val mux = value.jsonObject
                    require(mux.isNotEmpty() && muxFields.containsAll(mux.keys))
                    for ((field, number) in mux) {
                        val max =
                            if (field == "maxConcurrency" || field == "maxConnections") 1024
                            else 999999999
                        checkRange(number, 0, max)
                    }
                }
                in xhttpRanges -> checkRange(value, 0, 16777216)
                in xhttpNames -> {
                    val arg = value.jsonPrimitive
                    require(
                        arg.isString &&
                            arg.content.length <= 512 &&
                            arg.content.none(Char::isISOControl),
                    )
                }
                in xhttpPositions ->
                    require(
                        value.jsonPrimitive.content in
                            setOf("query", "header", "cookie", "body", "path", "auto"),
                    )
                "uplinkHTTPMethod" ->
                    require(value.jsonPrimitive.content in setOf("GET", "POST", "PUT"))
                "noGRPCHeader",
                "noSSEHeader",
                "xPaddingObfsMode" ->
                    require(
                        !value.jsonPrimitive.isString && value.jsonPrimitive.booleanOrNull != null,
                    )
                else -> error("UNSUPPORTED_XHTTP")
            }
        }
    }

    private fun checkRange(item: JsonElement, min: Int, max: Int) {
        val text = item.jsonPrimitive.content
        require(text.matches(range))
        val from = text.substringBefore('-').toInt()
        val to = text.substringAfter('-').toInt()
        require(from in min..max && to in from..max)
    }
}
