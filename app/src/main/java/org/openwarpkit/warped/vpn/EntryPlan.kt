package org.openwarpkit.warped.vpn

import java.io.IOException
import java.net.InetAddress
import org.openwarpkit.warped.engine.entryCapacity
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.ProfileGenerator
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.isIpLiteral
import org.openwarpkit.warped.model.validationError
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.subscription.Subscription
import org.openwarpkit.warped.subscription.SubscriptionServer

internal enum class EntryError {
    CYCLE,
    MISSING,
    LIMIT,
    UNSUPPORTED,
    UNAVAILABLE,
    TIMEOUT,
    FAILED,
    DISCONNECTED,
    CLEANUP,
}

internal fun EntryError.messageId(): Int =
    when (this) {
        EntryError.CYCLE -> org.openwarpkit.warped.R.string.warped_entry_cycle
        EntryError.LIMIT -> org.openwarpkit.warped.R.string.warped_entry_limit
        else -> org.openwarpkit.warped.R.string.warped_entry_unavailable
    }

internal class EntryException(val reason: EntryError) : IOException(reason.name)

internal data class EntryNode(
    val profile: WarpProfile,
    val server: SubscriptionServer?,
    val temporaryId: String?,
) {
    override fun toString() = "EntryNode"
}

internal data class EntryPlan(
    val permanentId: String? = null,
    val temporaryId: String? = null,
    val nodes: Map<String, EntryNode> = emptyMap(),
    val error: EntryError? = null,
) {
    val valid: Boolean
        get() = error == null

    val required: Boolean
        get() = !valid || permanentId != null || temporaryId != null

    override fun toString() = "EntryPlan(size=${nodes.size}, error=$error)"
}

internal fun WarpData.entryPlan(profile: WarpProfile): EntryPlan =
    EntryGraph(this).resolve(profile, sourceEntry(profile))

internal fun WarpData.subscriptionEntryPlan(source: Subscription): EntryPlan {
    val entry = source.entryProfileId ?: return EntryPlan()
    return EntryGraph(if (subscriptions.any { it === source }) this else put(source))
        .resolve(null, entry)
}

private fun WarpData.sourceEntry(profile: WarpProfile): String? =
    when (profile.handshake) {
        Handshake.SUBSCRIPTION ->
            subscriptions.firstOrNull { it.id == profile.subscriptionId }?.entryProfileId
        Handshake.PSIPHON -> settings.psiphonEntries[profile.region.uppercase()]
        else -> null
    }

private class EntryGraph(private val data: WarpData) {
    private var rootId: String? = null
    private val visiting = mutableSetOf<String>()
    private val nodes = mutableMapOf<String, EntryNode>()

    fun resolve(profile: WarpProfile?, sourceId: String?): EntryPlan {
        if (profile?.entryProfileId == null && sourceId == null) return EntryPlan()
        return try {
            rootId = profile?.id
            profile?.checkGateway()
            val permanent = profile?.entryProfileId?.let { visit(it, null) }
            val temporary = sourceId?.let { visit(it, permanent) }
            EntryPlan(permanent, temporary, nodes.toMap())
        } catch (failure: EntryException) {
            EntryPlan(error = failure.reason)
        }
    }

    private fun visit(id: String, inherited: String?): String {
        if (id == rootId || id in visiting) throw EntryException(EntryError.CYCLE)
        if (id in nodes) {
            var current: String? = id
            while (current != null && current != inherited) {
                current = nodes[current]?.profile?.entryProfileId
            }
            if (current != inherited) throw EntryException(EntryError.CYCLE)
            return id
        }
        if (nodes.size + visiting.size >= entryCapacity) throw EntryException(EntryError.LIMIT)
        val profile =
            data.profiles.firstOrNull { it.id == id } ?: throw EntryException(EntryError.MISSING)
        if (profile.validationError() != null) throw EntryException(EntryError.UNSUPPORTED)
        visiting.add(id)
        val permanent = profile.entryProfileId?.let { visit(it, inherited) } ?: inherited
        val via = data.sourceEntry(profile)
        if (permanent != null || via != null) profile.checkGateway()
        val temporary = via?.let { visit(it, permanent) }
        val server =
            if (profile.handshake == Handshake.SUBSCRIPTION) {
                data.server(profile)?.copy(name = "") ?: throw EntryException(EntryError.MISSING)
            } else null
        visiting.remove(id)
        nodes[id] = EntryNode(profile.copy(entryProfileId = permanent), server, temporary)
        return id
    }
}

private fun WarpProfile.checkGateway() {
    if (listOf(endpoint, innerEndpoint).any { it.isNotBlank() && !it.publicEndpoint() }) {
        throw EntryException(EntryError.UNSUPPORTED)
    }
}

internal fun String.publicEndpoint(): Boolean {
    val host = trim().substringBeforeLast(':').removeSurrounding("[", "]")
    if (host == ProfileGenerator.WARP_HOST) return true
    if (!host.isIpLiteral()) return false
    val ip = InetAddress.getByName(host)
    if (
        ip.isLoopbackAddress ||
            ip.isAnyLocalAddress ||
            ip.isLinkLocalAddress ||
            ip.isSiteLocalAddress ||
            ip.isMulticastAddress
    )
        return false
    val bytes = ip.address.map { it.toInt() and 255 }
    if (bytes.size == 16) return bytes[0] and 0xfe != 0xfc
    val (first, second, third) = bytes
    return first in 1..223 &&
        !(first == 100 && second in 64..127) &&
        !(first == 192 && second == 0 && third == 2) &&
        !(first == 198 && second == 51 && third == 100) &&
        !(first == 203 && second == 0 && third == 113)
}
