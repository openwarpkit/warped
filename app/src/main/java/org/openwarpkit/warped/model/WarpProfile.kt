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
) {
    override fun toString() = "WarpProfile(id=$id, protocol=$protocol, handshake=$handshake)"
}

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
)

data class AppEntry(val packageName: String, val label: String)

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

    fun selectServer(subscriptionId: String, serverId: String)

    fun clearError()

    fun loadApps()

    fun savePreset(name: String, manual: ManualSettings)

    fun deletePreset(name: String)
}
