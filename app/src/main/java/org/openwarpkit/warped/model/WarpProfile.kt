package org.openwarpkit.warped.model

import java.util.UUID
import kotlinx.serialization.Serializable
import org.openwarpkit.warped.engine.ManualNoise
import org.openwarpkit.warped.subscription.Subscription

enum class Protocol {
    MASQUE_H3,
    MASQUE_H2,
    WIREGUARD,
    GOOL,
    GOOL_CLASSIC,
    MIM;

    val supportsHandoff: Boolean
        get() = this == MASQUE_H3 || this == GOOL || this == MIM

    val allowsManual: Boolean
        get() = this == WIREGUARD || this == GOOL_CLASSIC
}

enum class Scan {
    TURBO,
    BALANCED,
    THOROUGH,
    VERIFIED,
    IRONCLAD,
}

enum class Noise {
    OFF,
    LIGHT,
    FIREWALL,
    BALANCED,
    GFW,
    AGGRESSIVE,
    MANUAL,
}

enum class Handshake {
    DIRECT,
    PSIPHON,
    PROXY,
    SUBSCRIPTION,
}

enum class IpMode {
    IPV4,
    IPV6,
    DUAL,
}

enum class Appearance {
    SYSTEM,
    LIGHT,
    DARK,
    ADAPTIVE,
}

enum class SplitMode {
    OFF,
    INCLUDE,
    BYPASS,
}

enum class Carrier {
    DIRECT,
    PSIPHON,
    TOR,
}

enum class Phase {
    IDLE,
    STARTING,
    CONNECTED,
    RECONNECTING,
    FAILED,
}

@Serializable
data class ManualSettings(
    val jc: Int = 4,
    val jmin: Int = 48,
    val jmax: Int = 190,
    val i1: String = "",
    val i2: String = "",
    val i3: String = "",
    val i4: String = "",
    val i5: String = "",
) {
    fun toNoise() = ManualNoise(jc, jmin, jmax, i1, i2, i3, i4, i5)
}

@Serializable
data class WarpProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val group: String = "",
    val protocol: Protocol = Protocol.MASQUE_H3,
    val endpoint: String = "",
    val generatedEndpoint: Boolean = false,
    val trafficIp: IpMode = IpMode.DUAL,
    val scan: Scan = Scan.BALANCED,
    val noise: Noise = Noise.FIREWALL,
    val manual: ManualSettings = ManualSettings(),
    val handshake: Handshake = Handshake.DIRECT,
    val region: String = "",
    val proxyUrl: String = "",
    val subscriptionId: String? = null,
    val serverId: String? = null,
    val ip: IpMode = IpMode.IPV4,
    val dns: String = "",
    val carrier: Carrier = Carrier.DIRECT,
    val verifyCertificate: Boolean = false,
    val sni: String = "",
    val ech: Boolean = false,
    val innerEndpoint: String = "",
    val nat64: String = "",
    val team: String = "",
    val accessToken: String = "",
    val entryProfileId: String? = null,
) {
    override fun toString() = "WarpProfile(id=$id, protocol=$protocol, handshake=$handshake)"
}

internal const val MASQUE_HANDOFF_PEER = "162.159.198.1:4500"

internal val WarpProfile.automaticHandoff: Boolean
    get() =
        protocol == Protocol.MASQUE_H3 &&
            handshake == Handshake.SUBSCRIPTION &&
            team.isBlank() &&
            (generatedEndpoint || endpoint.isBlank())

internal val WarpProfile.preferredEndpoint: String
    get() = if (automaticHandoff) MASQUE_HANDOFF_PEER else endpoint

@Serializable
data class WarpSettings(
    val autoConnect: Boolean = false,
    val onWifi: Boolean = true,
    val onMobile: Boolean = true,
    val onBoot: Boolean = false,
    val killSwitch: Boolean = false,
    val excludedApps: Set<String> = emptySet(),
    val defaultId: String? = null,
    val refreshSubscriptions: Boolean = false,
    val theme: Appearance = Appearance.SYSTEM,
    val includedApps: Set<String> = emptySet(),
    val splitMode: SplitMode = if (excludedApps.isEmpty()) SplitMode.OFF else SplitMode.BYPASS,
    val psiphonRegions: Set<String> = emptySet(),
    val psiphonEntries: Map<String, String> = emptyMap(),
    val proxyMode: Boolean = false,
    val proxyPort: Int = 1080,
    val testUrl: String = PingTarget.GOOGLE,
    val socksEnabled: Boolean = true,
    val httpEnabled: Boolean = !proxyMode && proxyPort != 8080,
    val httpPort: Int = 8080,
    val allowSocks4: Boolean = false,
    val proxyCredentials: ProxyCredentials? = null,
) {
    init {
        require(PingTarget.parse(testUrl) != null)
        require(proxyPort in PROXY_PORTS && httpPort in PROXY_PORTS && !(proxyMode && killSwitch))
        require(socksEnabled || httpEnabled)
        require(!socksEnabled || !httpEnabled || proxyPort != httpPort)
        require(!allowSocks4 || (socksEnabled && proxyCredentials == null))
    }

    internal val localProxy: LocalProxy?
        get() =
            if (proxyMode)
                LocalProxy(
                    proxyPort.takeIf { socksEnabled },
                    httpPort.takeIf { httpEnabled },
                    allowSocks4,
                    proxyCredentials,
                )
            else null

    companion object {
        val PROXY_PORTS = 1024..65535
    }
}

data class AppEntry(val packageName: String, val label: String)

sealed interface ExitLocation {
    data class Known(val address: String, val country: String?, val colo: String? = null) :
        ExitLocation {
        override fun toString() = "ExitLocation.Known"
    }

    data object Unavailable : ExitLocation
}

data class ImportedSource(val id: String, val serial: Long)

data class WarpedState(
    val profiles: List<WarpProfile> = emptyList(),
    val subscriptions: List<Subscription> = emptyList(),
    val settings: WarpSettings = WarpSettings(),
    val activeId: String? = null,
    val phase: Phase = Phase.IDLE,
    val uploaded: Long = 0,
    val downloaded: Long = 0,
    val busy: Boolean = false,
    val errorRes: Int? = null,
    val manualAvailable: Boolean = false,
    val apps: List<AppEntry> = emptyList(),
    val presets: Map<String, ManualSettings> = emptyMap(),
    val lastImported: ImportedSource? = null,
    val exit: ExitLocation? = null,
    val connectedSeconds: Long = 0,
)

interface WarpedActions : WarpCommands {
    fun scanQr()
}

interface WarpCommands {
    fun saveProfile(profile: WarpProfile)

    fun deleteProfile(id: String)

    fun connect(id: String)

    fun disconnect()

    fun saveSettings(settings: WarpSettings)

    fun importSubscription(input: String)

    fun refreshSubscription(id: String)

    fun deleteSubscription(id: String)

    fun toggleFavorite(subscriptionId: String, serverId: String)

    fun addPresetSubscription(url: String)

    fun setPsiphonEntry(region: String, profileId: String?)

    fun deleteProfiles(ids: Set<String>)

    fun groupProfiles(ids: Set<String>, group: String)

    fun moveProfile(id: String, targetId: String)

    fun setSubscriptionEntry(subscriptionId: String, profileId: String?)

    fun clearError()

    fun loadApps()

    fun savePreset(name: String, manual: ManualSettings)

    fun deletePreset(name: String)
}
