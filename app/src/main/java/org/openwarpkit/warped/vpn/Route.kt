package org.openwarpkit.warped.vpn

import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.subscription.SubscriptionServer

internal enum class Transport {
    WIFI,
    MOBILE,
    OTHER,
    NONE,
}

internal data class Uplink(val id: Long, val type: Transport)

internal sealed interface Request {
    data class Manual(val profileId: String, val network: Long) : Request

    data class Pause(val network: Long) : Request

    data object Auto : Request

    data object Boot : Request

    data object Default : Request
}

internal data class Route(
    val profile: WarpProfile?,
    val server: SubscriptionServer?,
    val uplink: Uplink,
    val excludedApps: Set<String>,
    val blockOutside: Boolean,
    val monitor: Boolean,
)

internal fun WarpData.route(request: Request, network: Uplink): Route {
    val enabled =
        settings.autoConnect &&
            when (network.type) {
                Transport.WIFI -> settings.onWifi
                Transport.MOBILE -> settings.onMobile
                else -> false
            }
    val profile =
        when (request) {
            is Request.Manual ->
                if (settings.autoConnect && request.network != network.id) {
                    defaultProfile.takeIf { enabled }
                } else profiles.find { it.id == request.profileId }
            is Request.Pause -> defaultProfile.takeIf { request.network != network.id && enabled }
            Request.Default -> defaultProfile
            Request.Auto -> defaultProfile.takeIf { enabled }
            Request.Boot ->
                defaultProfile.takeIf { settings.onBoot && (!settings.autoConnect || enabled) }
        }

    return Route(
        profile,
        profile?.let(::server),
        network,
        settings.excludedApps,
        settings.killSwitch,
        settings.autoConnect,
    )
}
