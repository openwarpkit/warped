package org.openwarpkit.warped.storage

import kotlinx.serialization.Serializable
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.ManualSettings
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.WarpSettings
import org.openwarpkit.warped.model.checkedProfile
import org.openwarpkit.warped.subscription.Subscription
import org.openwarpkit.warped.subscription.SubscriptionServer
import org.openwarpkit.warped.vpn.EntryException
import org.openwarpkit.warped.vpn.entryPlan
import org.openwarpkit.warped.vpn.subscriptionEntryPlan

@Serializable
data class WarpData(
    val profiles: List<WarpProfile> = emptyList(),
    val subscriptions: List<Subscription> = emptyList(),
    val settings: WarpSettings = WarpSettings(),
    val presets: Map<String, ManualSettings> = emptyMap(),
) {
    val defaultProfile: WarpProfile?
        get() = profiles.find { it.id == settings.defaultId } ?: profiles.firstOrNull()

    fun server(profile: WarpProfile): SubscriptionServer? =
        subscriptions
            .firstOrNull { it.id == profile.subscriptionId }
            ?.servers
            ?.firstOrNull { it.id == profile.serverId }

    fun save(profile: WarpProfile): WarpData {
        val item = profile.checkedProfile()
        require(profiles.none { it.id != item.id && it.name.equals(item.name, ignoreCase = true) })
        require(item.handshake != Handshake.SUBSCRIPTION || server(item) != null)
        val next =
            if (profiles.none { it.id == item.id }) profiles + item
            else profiles.map { if (it.id == item.id) item else it }
        val result =
            copy(
                profiles = next,
                settings = if (next.size == 1) settings.copy(defaultId = item.id) else settings,
            )
        result.entryPlan(item).error?.let { throw EntryException(it) }
        validateChanges(result)
        return result
    }

    fun usesEntry(id: String): Boolean =
        profiles.any { it.entryProfileId == id } ||
            subscriptions.any { it.entryProfileId == id } ||
            settings.psiphonEntries.containsValue(id)

    private fun validateChanges(next: WarpData) {
        for (profile in profiles) {
            val candidate = next.profiles.firstOrNull { it.id == profile.id } ?: continue
            val problem = next.entryPlan(candidate).error ?: continue
            if (entryPlan(profile).valid) throw EntryException(problem)
        }
    }

    fun withSubscriptionEntry(id: String, profileId: String?): WarpData {
        val source = subscriptions.first { it.id == id }.copy(entryProfileId = profileId)
        subscriptionEntryPlan(source).error?.let { throw EntryException(it) }
        return put(source).also { validateChanges(it) }
    }

    fun withPsiphonEntry(region: String, profileId: String?): WarpData {
        val entries = settings.psiphonEntries - region
        if (profileId != null) require(profiles.any { it.id == profileId })
        val changed =
            copy(
                settings =
                    settings.copy(
                        psiphonEntries =
                            if (profileId == null) entries else entries + (region to profileId),
                    ),
            )
        validateChanges(changed)
        return changed
    }

    fun groupProfiles(ids: Set<String>, group: String): WarpData {
        val value = group.trim()
        require(value.length <= 128 && value.none(Char::isISOControl))
        return copy(profiles = profiles.map { if (it.id in ids) it.copy(group = value) else it })
    }

    fun moveProfile(id: String, targetId: String): WarpData {
        val from = profiles.indexOfFirst { it.id == id }
        val to = profiles.indexOfFirst { it.id == targetId }
        require(from >= 0 && to >= 0 && profiles[from].group == profiles[to].group)
        return copy(profiles = profiles.toMutableList().apply { add(to, removeAt(from)) })
    }

    fun removeProfile(id: String): WarpData = removeProfiles(setOf(id))

    fun removeProfiles(ids: Set<String>): WarpData {
        require(
            ids.isNotEmpty() &&
                profiles.count { it.id in ids } == ids.size &&
                ids.none(::usesEntry),
        )
        val remaining = profiles.filterNot { it.id in ids }
        return copy(
            profiles = remaining,
            settings =
                settings.copy(
                    defaultId =
                        if (settings.defaultId in ids) remaining.firstOrNull()?.id
                        else settings.defaultId,
                    autoConnect = remaining.isNotEmpty() && settings.autoConnect,
                    onBoot = remaining.isNotEmpty() && settings.onBoot,
                ),
        )
    }

    fun put(source: Subscription): WarpData {
        val next =
            if (subscriptions.none { it.id == source.id }) subscriptions + source
            else subscriptions.map { if (it.id == source.id) source else it }
        return copy(subscriptions = next)
    }

    fun removeSource(id: String): WarpData =
        copy(subscriptions = subscriptions.filterNot { it.id == id })
}
