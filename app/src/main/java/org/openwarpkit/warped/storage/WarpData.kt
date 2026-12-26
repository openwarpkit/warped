package org.openwarpkit.warped.storage

import kotlinx.serialization.Serializable
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.ManualSettings
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.WarpSettings
import org.openwarpkit.warped.model.normalized
import org.openwarpkit.warped.model.validationError
import org.openwarpkit.warped.subscription.Subscription
import org.openwarpkit.warped.subscription.SubscriptionServer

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
        val item = profile.normalized()
        require(item.validationError() == null)
        require(profiles.none { it.id != item.id && it.name.equals(item.name, ignoreCase = true) })
        require(item.handshake != Handshake.SUBSCRIPTION || server(item) != null)
        val next =
            if (profiles.none { it.id == item.id }) profiles + item
            else profiles.map { if (it.id == item.id) item else it }
        return copy(
            profiles = next,
            settings = if (next.size == 1) settings.copy(defaultId = item.id) else settings,
        )
    }

    fun removeProfile(id: String): WarpData {
        val remaining = profiles.filterNot { it.id == id }
        return copy(
            profiles = remaining,
            settings =
                settings.copy(
                    defaultId =
                        if (settings.defaultId == id) remaining.firstOrNull()?.id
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
