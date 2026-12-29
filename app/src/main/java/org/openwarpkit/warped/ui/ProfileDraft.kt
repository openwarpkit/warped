package org.openwarpkit.warped.ui

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.openwarpkit.warped.model.Carrier
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.IpMode
import org.openwarpkit.warped.model.ManualSettings
import org.openwarpkit.warped.model.Noise
import org.openwarpkit.warped.model.ProfileError
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.WarpedState
import org.openwarpkit.warped.model.normalized
import org.openwarpkit.warped.model.validationError
import org.openwarpkit.warped.subscription.Subscription
import org.openwarpkit.warped.subscription.SubscriptionServer

private val Protocol.outer: Protocol
    get() =
        when (this) {
            Protocol.GOOL,
            Protocol.MIM -> Protocol.MASQUE_H3
            Protocol.GOOL_CLASSIC -> Protocol.WIREGUARD
            else -> this
        }

private val Protocol.inner: Protocol?
    get() =
        when (this) {
            Protocol.GOOL,
            Protocol.GOOL_CLASSIC -> Protocol.WIREGUARD
            Protocol.MIM -> Protocol.MASQUE_H3
            else -> null
        }

private class OuterOptions(
    val ip: IpMode,
    val noise: Noise,
    val endpoint: String = "",
    val handshake: Handshake = Handshake.DIRECT,
    val carrier: Carrier = Carrier.DIRECT,
    val region: String = "",
    val sni: String = "",
    val verifyCertificate: Boolean = false,
    val ech: Boolean = false,
)

internal class ProfileDraft(
    original: WarpProfile?,
    val dnsOnly: Boolean,
    firstProfile: Boolean = false,
    initialProtocol: Protocol = Protocol.MASQUE_H3,
) {
    private val initial =
        original ?: WarpProfile(name = if (firstProfile) "WARP" else "", protocol = initialProtocol)
    val isNew = original == null
    val dnsEditor = DnsEditor(initial.dns)
    val proxy = TextFieldState(initial.proxyUrl)

    var profile by mutableStateOf(initial)
    var count by mutableStateOf(initial.manual.jc.toString())
    var minimum by mutableStateOf(initial.manual.jmin.toString())
    var maximum by mutableStateOf(initial.manual.jmax.toString())
    var attempted by mutableStateOf(false)
    var saving by mutableStateOf<WarpProfile?>(null)
    var deleting by mutableStateOf(false)
    var preset by mutableStateOf<String?>(null)
    private var directIp = initial.ip
    private val outerOptions = mutableMapOf<Protocol, OuterOptions>()
    private val innerEndpoints = mutableMapOf<Protocol, String>()
    private var goolNat64 = initial.nat64

    val dirty: Boolean
        get() {
            val current = profile
            val direct = current.protocol.supportsHandoff && current.handshake == Handshake.DIRECT
            val comparable =
                if (direct)
                    current.copy(
                        region = initial.region,
                        subscriptionId = initial.subscriptionId,
                        serverId = initial.serverId,
                    )
                else current
            return comparable != initial ||
                (!direct && proxy.text.toString() != initial.proxyUrl) ||
                count != initial.manual.jc.toString() ||
                minimum != initial.manual.jmin.toString() ||
                maximum != initial.manual.jmax.toString()
        }

    val pending: Boolean
        get() = saving != null || deleting

    fun selectProtocol(protocol: Protocol) {
        val previous = profile.protocol
        if (protocol == previous) return
        if (profile.handshake == Handshake.DIRECT) directIp = profile.ip
        outerOptions[previous.outer] =
            OuterOptions(
                ip = directIp,
                noise = profile.noise,
                endpoint = profile.endpoint,
                handshake = profile.handshake,
                carrier = profile.carrier,
                region = profile.region,
                sni = profile.sni,
                verifyCertificate = profile.verifyCertificate,
                ech = profile.ech,
            )
        previous.inner?.let { innerEndpoints[it] = profile.innerEndpoint }
        if (previous == Protocol.GOOL) goolNat64 = profile.nat64
        val keepTls = previous.masque && protocol.masque
        val next =
            outerOptions[protocol.outer]
                ?: OuterOptions(
                    ip = directIp,
                    noise = profile.noise.takeUnless { it == Noise.MANUAL } ?: Noise.OFF,
                    sni = if (keepTls) profile.sni else "",
                    verifyCertificate = keepTls && profile.verifyCertificate,
                    ech = keepTls && profile.ech,
                )
        directIp = next.ip
        profile =
            profile.copy(
                protocol = protocol,
                ip = if (next.handshake == Handshake.DIRECT) next.ip else IpMode.IPV4,
                endpoint = next.endpoint,
                innerEndpoint = protocol.inner?.let { innerEndpoints[it] }.orEmpty(),
                noise = next.noise,
                handshake = next.handshake,
                carrier = next.carrier,
                region = next.region,
                sni = next.sni,
                verifyCertificate = next.verifyCertificate,
                ech = next.ech,
                nat64 = if (protocol == Protocol.GOOL) goolNat64 else "",
            )
    }

    fun selectHandshake(method: Handshake) {
        if (profile.handshake == Handshake.DIRECT) directIp = profile.ip
        val ip = if (method == Handshake.DIRECT) directIp else IpMode.IPV4
        profile = profile.copy(handshake = method, ip = ip)
    }

    fun selectServer(source: Subscription, server: SubscriptionServer): Boolean {
        if (!profile.protocol.supportsHandoff || source.servers.none { it.id == server.id })
            return false
        if (profile.handshake == Handshake.DIRECT) directIp = profile.ip
        profile =
            profile.copy(
                handshake = Handshake.SUBSCRIPTION,
                ip = IpMode.IPV4,
                subscriptionId = source.id,
                serverId = server.id,
            )
        return true
    }

    fun usePreset(name: String?, manual: ManualSettings) {
        preset = name
        count = manual.jc.toString()
        minimum = manual.jmin.toString()
        maximum = manual.jmax.toString()
        profile = profile.copy(manual = manual)
    }

    fun pasteManualFields(input: String?): Boolean {
        val settings = manualSettings().importFields(input ?: return false) ?: return false
        usePreset(null, settings)
        return true
    }

    fun manualSettings() =
        profile.manual.copy(
            jc = count.toIntOrNull() ?: -1,
            jmin = minimum.toIntOrNull() ?: -1,
            jmax = maximum.toIntOrNull() ?: -1,
        )

    fun candidate(): WarpProfile {
        val manual = manualSettings()
        val keep = profile.noise == Noise.MANUAL || manual.toNoise().isValid()
        return profile
            .copy(
                manual = if (keep) manual else initial.manual,
                proxyUrl = proxy.text.toString(),
            )
            .normalized()
    }

    fun duplicate(state: WarpedState): Boolean =
        state.profiles.any {
            it.id != profile.id && it.name.equals(profile.name.trim(), ignoreCase = true)
        }

    fun error(state: WarpedState): ProfileError? {
        if (duplicate(state)) return ProfileError.NAME
        if (dnsEditor.custom && profile.dns.isBlank()) return ProfileError.DNS
        candidate().validationError()?.let {
            if (it == ProfileError.SIZE && maximum.toIntOrNull() == null) return ProfileError.NOISE
            return it
        }
        if (profile.noise == Noise.MANUAL && !state.manualAvailable) return ProfileError.NOISE
        if (profile.missingServer(state)) return ProfileError.SERVER
        return null
    }
}

internal val Protocol.multihop: Boolean
    get() = inner != null

internal val Protocol.masque: Boolean
    get() = supportsHandoff || this == Protocol.MASQUE_H2
