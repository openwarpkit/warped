package org.openwarpkit.warped.ui

import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.Noise
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.WarpedState

internal val Phase.isRunning: Boolean
    get() = this == Phase.STARTING || this == Phase.CONNECTED || this == Phase.RECONNECTING

internal fun WarpProfile.missingServer(state: WarpedState): Boolean =
    handshake == Handshake.SUBSCRIPTION &&
        state.subscriptions.none { source ->
            source.id == subscriptionId && source.servers.any { it.id == serverId }
        }

internal enum class TunnelIssue {
    MISSING_SERVER,
    MANUAL_UNAVAILABLE,
}

internal data class TunnelControl(val phase: Phase, val issue: TunnelIssue?, val busy: Boolean) {
    val checked: Boolean
        get() = phase.isRunning

    val enabled: Boolean
        get() = checked || (!busy && issue == null)
}

internal fun WarpProfile.control(state: WarpedState): TunnelControl {
    val phase = if (id == state.activeId) state.phase else Phase.IDLE
    val issue =
        when {
            phase.isRunning -> null
            missingServer(state) -> TunnelIssue.MISSING_SERVER
            noise == Noise.MANUAL && !state.manualAvailable -> TunnelIssue.MANUAL_UNAVAILABLE
            else -> null
        }
    return TunnelControl(phase, issue, state.busy)
}
