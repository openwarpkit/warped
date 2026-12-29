package org.openwarpkit.warped.subscription

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

internal fun legacyKcpMask(options: Map<String, String>): JsonObject? {
    val seed = options["seed"]
    val header =
        when (val type = options["headerType"].orEmpty().lowercase()) {
            "",
            "none" -> null
            "wechat-video" -> "wechat"
            "dns",
            "dtls",
            "srtp",
            "utp",
            "wechat",
            "wireguard" -> type
            else -> throw SubscriptionException(SubscriptionError.UNSUPPORTED_SERVER)
        }
    if (header == null && seed == null) return null
    return buildJsonObject {
        putJsonArray("udp") {
            add(mask(null, seed))
            if (header != null) add(mask(header, options["host"].takeIf { header == "dns" }))
        }
    }
}

private fun mask(header: String?, value: String?): JsonObject = buildJsonObject {
    put("type", "mkcp-legacy")
    if (header != null || !value.isNullOrEmpty()) {
        putJsonObject("settings") {
            if (header != null) put("header", header)
            if (!value.isNullOrEmpty()) put("value", value)
        }
    }
}

internal fun restoreLegacyIds(
    nodes: List<SubscriptionServer>,
    previous: Subscription,
): List<SubscriptionServer> {
    fun SubscriptionServer.hasNewOption() = "seed=" in link || "heartbeatPeriod=" in link
    if (nodes.none { it.hasNewOption() } && previous.servers.none { it.hasNewOption() }) {
        return nodes
    }
    val before = previous.servers.associateBy { it.id }
    val ids = nodes.mapTo(mutableSetOf()) { it.id }
    val legacyIds = nodes.associate { it.id to ShareLink.legacyId(it.link) }
    val counts = legacyIds.values.filterNotNull().groupingBy { it }.eachCount()
    return nodes.map { node ->
        val sameId = before[node.id]
        if (sameId != null) {
            if (sameId.link != node.link)
                throw SubscriptionException(SubscriptionError.UNSUPPORTED_SERVER)
            return@map node
        }
        val legacy = legacyIds[node.id] ?: return@map node
        val old = before[legacy] ?: return@map node
        if (legacy in ids) return@map node
        val singleMatch = counts[legacy] == 1 && ShareLink.legacyId(old.link) == null
        if (old.link == node.link || singleMatch) node.copy(id = legacy) else node
    }
}
