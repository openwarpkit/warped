package org.openwarpkit.warped.ui

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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

internal class ProfileDraft(
    original: WarpProfile?,
    val dnsOnly: Boolean,
    firstProfile: Boolean = false,
) {
    private val initial = original ?: WarpProfile(name = if (firstProfile) "WARP" else "")
    val isNew = original == null
    val proxy = TextFieldState(initial.proxyUrl)
    val token = TextFieldState(initial.accessToken)

    var profile by mutableStateOf(initial)
    var count by mutableStateOf(initial.manual.jc.toString())
    var minimum by mutableStateOf(initial.manual.jmin.toString())
    var maximum by mutableStateOf(initial.manual.jmax.toString())
    var attempted by mutableStateOf(false)
    var saving by mutableStateOf<WarpProfile?>(null)
    var deleting by mutableStateOf(false)
    var preset by mutableStateOf<String?>(null)
    var advanced by
        mutableStateOf(
            initial.sni.isNotBlank() ||
                initial.ech ||
                initial.verifyCertificate ||
                initial.team.isNotBlank() ||
                initial.nat64.isNotBlank(),
        )
    private var directIp = initial.ip
    private var previousWireguardNoise = initial.noise.takeIf { initial.protocol.allowsManual }

    val dirty: Boolean
        get() =
            profile != initial ||
                proxy.text.toString() != initial.proxyUrl ||
                token.text.toString() != initial.accessToken ||
                count != initial.manual.jc.toString() ||
                minimum != initial.manual.jmin.toString() ||
                maximum != initial.manual.jmax.toString()

    val pending: Boolean
        get() = saving != null || deleting

    fun selectProtocol(protocol: Protocol) {
        if (protocol == profile.protocol) return
        if (profile.protocol.allowsManual) previousWireguardNoise = profile.noise
        if (!protocol.supportsHandoff) selectHandshake(Handshake.DIRECT)
        val noise =
            when {
                protocol.allowsManual -> previousWireguardNoise ?: profile.noise
                profile.noise == Noise.MANUAL -> Noise.OFF
                else -> profile.noise
            }
        profile = profile.copy(protocol = protocol, noise = noise)
    }

    fun selectHandshake(method: Handshake) {
        if (profile.handshake == Handshake.DIRECT) directIp = profile.ip
        val ip = if (method == Handshake.DIRECT) directIp else IpMode.IPV4
        profile = profile.copy(handshake = method, ip = ip)
    }

    fun selectSubscription(source: Subscription) {
        profile = profile.copy(subscriptionId = source.id, serverId = source.selectedId)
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
                accessToken = token.text.toString(),
            )
            .normalized()
    }

    fun duplicate(state: WarpedState): Boolean =
        state.profiles.any {
            it.id != profile.id && it.name.equals(profile.name.trim(), ignoreCase = true)
        }

    fun error(state: WarpedState): ProfileError? {
        if (duplicate(state)) return ProfileError.NAME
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
    get() = this == Protocol.GOOL || this == Protocol.GOOL_CLASSIC || this == Protocol.MIM

internal val Protocol.masque: Boolean
    get() = supportsHandoff || this == Protocol.MASQUE_H2
