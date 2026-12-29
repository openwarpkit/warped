package org.openwarpkit.warped.vpn

import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.SplitMode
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

internal class UplinkTracker {
    private data class Candidate(val network: Uplink, val validated: Boolean)

    private val known = mutableMapOf<Long, Candidate>()
    private var preferred: Long? = null

    fun update(link: Uplink, validated: Boolean, selected: Boolean): Uplink {
        if (selected) known.clear()
        known[link.id] = Candidate(link, validated)
        if (selected) preferred = link.id
        return current()
    }

    fun remove(id: Long): Uplink {
        known.remove(id)
        if (preferred == id) preferred = null
        return current()
    }

    fun prefer(id: Long): Uplink {
        preferred = id
        return current()
    }

    private fun current(): Uplink =
        preferred?.let(known::get)?.network
            ?: known.values
                .maxWithOrNull(
                    compareBy<Candidate>({ it.validated }, { it.network.type == Transport.WIFI }),
                )
                ?.network
            ?: Uplink(0, Transport.NONE)
}

internal sealed interface Request {
    data class Manual(val profileId: String?, val network: Long) : Request

    data class Pause(val network: Long) : Request

    data object Auto : Request

    data object Boot : Request

    data object Default : Request
}

internal data class VpnStart(val request: Request, val startId: Int, val attempt: Int = startId)

internal data class PreviousStart(
    val boot: Int,
    val startId: Int,
    val network: Long?,
    val paused: Boolean,
) {
    fun resolve(
        request: Request,
        currentBoot: Int,
        id: Int,
        redelivery: Boolean,
        restore: Boolean,
    ): Request? {
        val sameBoot = currentBoot >= 0 && boot == currentBoot
        if (redelivery && (!sameBoot || id != startId)) return null
        if (sameBoot && network != null) {
            if (paused && (restore || redelivery || request == Request.Boot)) {
                return Request.Pause(network)
            }
            if (redelivery && request is Request.Manual) return request.copy(network = network)
        }
        return request
    }
}

internal fun VpnStart?.next(request: Request, startId: Int, phase: Phase): VpnStart =
    if (
        this != null &&
            request is Request.Manual &&
            this.request == request &&
            phase != Phase.IDLE &&
            phase != Phase.FAILED
    )
        copy(startId = startId)
    else VpnStart(request, startId)

internal data class Route(
    val profile: WarpProfile?,
    val server: SubscriptionServer?,
    val uplink: Uplink,
    val excludedApps: Set<String>,
    val blockOutside: Boolean,
    val monitor: Boolean,
    val includedApps: Set<String>? = null,
) {
    val missingServer: Boolean
        get() = profile?.handshake == Handshake.SUBSCRIPTION && server == null
}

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
                } else if (request.profileId == null) defaultProfile
                else profiles.find { it.id == request.profileId }
            is Request.Pause -> defaultProfile.takeIf { request.network != network.id && enabled }
            Request.Default -> defaultProfile
            Request.Auto -> defaultProfile.takeIf { enabled }
            Request.Boot ->
                defaultProfile.takeIf { settings.onBoot && (!settings.autoConnect || enabled) }
        }

    return Route(
        profile,
        profile?.let(::server)?.copy(name = ""),
        network,
        if (settings.splitMode == SplitMode.BYPASS) settings.excludedApps else emptySet(),
        settings.killSwitch,
        settings.autoConnect,
        settings.includedApps.takeIf { settings.splitMode == SplitMode.INCLUDE },
    )
}
