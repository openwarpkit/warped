package org.openwarpkit.warped.vpn

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import org.openwarpkit.warped.model.Carrier
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.normalized

internal val WarpProfile.mayReuseGateway: Boolean
    get() =
        endpoint.isBlank() &&
            handshake == Handshake.DIRECT &&
            carrier == Carrier.DIRECT &&
            team.isBlank() &&
            protocol in setOf(Protocol.MASQUE_H2, Protocol.MASQUE_H3, Protocol.WIREGUARD)

internal class GatewayHistory(directory: File, profile: WarpProfile) {
    private val marker = File(directory, "verified-route")
    private val key =
        if (profile.mayReuseGateway) {
            val route = profile.normalized().copy(name = "", group = "")
            MessageDigest.getInstance("SHA-256")
                .digest(Json.encodeToString(route).encodeToByteArray())
        } else null

    fun begin(): Boolean {
        val matches =
            try {
                key != null &&
                    marker.length() == key.size.toLong() &&
                    marker.readBytes().contentEquals(key)
            } catch (_: IOException) {
                false
            }
        return marker.delete() && matches
    }

    fun connected() {
        if (key == null) return
        try {
            marker.writeBytes(key)
        } catch (_: IOException) {
            marker.delete()
        }
    }
}
