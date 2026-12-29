package org.openwarpkit.warped.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.openwarpkit.warped.R
import org.openwarpkit.warped.control.ConnectionCode
import org.openwarpkit.warped.control.ConnectionEvent
import org.openwarpkit.warped.control.ConnectionLog
import org.openwarpkit.warped.ui.common.functions.rememberClipboardHelper

@get:StringRes
private val ConnectionCode.description: Int
    get() =
        when (this) {
            ConnectionCode.STARTING,
            ConnectionCode.ENTRY_START,
            ConnectionCode.CORE_START -> R.string.tunnel_state_starting
            ConnectionCode.REGISTERING -> R.string.warped_registering
            ConnectionCode.SCANNING -> R.string.warped_scan
            ConnectionCode.GATEWAY_TIMEOUT -> R.string.warped_gateway_timeout
            ConnectionCode.VPN_START_FAILED -> R.string.warped_vpn_failed
            ConnectionCode.ENTRY_READY -> R.string.warped_entry_connected
            ConnectionCode.CONNECTED -> R.string.tunnel_state_connected
            ConnectionCode.ENTRY_RELEASED -> R.string.warped_entry_released
            ConnectionCode.STOPPED -> R.string.tunnel_state_disconnected
            ConnectionCode.XRAY_STOP -> R.string.warped_proxy_stopped
            ConnectionCode.XRAY_START -> R.string.warped_proxy_starting
            ConnectionCode.FORWARDING -> R.string.warped_vpn_starting
            ConnectionCode.HANDSHAKE_REPLY -> R.string.warped_handshake_reply
            ConnectionCode.ENTRY_HANDOFF_FAILED -> R.string.warped_entry_handoff_failed
            ConnectionCode.HANDOFF_FAILED -> R.string.warped_handoff_failed
            ConnectionCode.HANDSHAKE_DONE -> R.string.warped_handshake_done
            ConnectionCode.HANDSHAKE -> R.string.warped_handshake
            ConnectionCode.RETRY_GATEWAY,
            ConnectionCode.RECONNECTING -> R.string.warped_reconnecting
            ConnectionCode.BLOCKED -> R.string.lockdown
            ConnectionCode.NETWORK_MISSING -> R.string.warped_network_missing
            ConnectionCode.CORE_NO_ENDPOINT,
            ConnectionCode.NO_ENDPOINT -> R.string.warped_no_endpoint
            ConnectionCode.DNS_FAILED -> R.string.warped_dns_unresponsive
            ConnectionCode.CORE_DNS -> R.string.warped_dns_failed
            ConnectionCode.ENTRY_CYCLE -> R.string.warped_entry_cycle
            ConnectionCode.ENTRY_LIMIT -> R.string.warped_entry_limit
            ConnectionCode.ENTRY_MISSING,
            ConnectionCode.ENTRY_UNSUPPORTED,
            ConnectionCode.ENTRY_UNAVAILABLE,
            ConnectionCode.ENTRY_TIMEOUT,
            ConnectionCode.ENTRY_FAILED,
            ConnectionCode.ENTRY_DISCONNECTED,
            ConnectionCode.ENTRY_CLEANUP -> R.string.warped_entry_unavailable
            ConnectionCode.HANDSHAKE_FAILED,
            ConnectionCode.CORE_HANDOFF -> R.string.warped_handshake_failed
            ConnectionCode.SERVER_MISSING -> R.string.warped_select_server
            ConnectionCode.UNSUPPORTED_SERVER -> R.string.warped_unsupported_server
            ConnectionCode.PROXY_FAILED -> R.string.warped_proxy_failed
            ConnectionCode.CORE_PSIPHON -> R.string.warped_psiphon_failed
            ConnectionCode.CORE_TOR -> R.string.warped_tor_failed
            ConnectionCode.VPN_PERMISSION,
            ConnectionCode.REVOKED -> R.string.vpn_permission_required
            ConnectionCode.CONFIG_ERROR,
            ConnectionCode.CORE_CONFIG,
            ConnectionCode.INVALID_ARGUMENTS,
            ConnectionCode.INVALID_PATH,
            ConnectionCode.INVALID_BIND,
            ConnectionCode.INVALID_HANDOFF -> R.string.config_error
            ConnectionCode.INVALID_NOISE -> R.string.warped_invalid_noise
            ConnectionCode.MANUAL_UNAVAILABLE -> R.string.warped_manual_unavailable
            ConnectionCode.IP_FAILED,
            ConnectionCode.CORE_EXIT_LOCATION -> R.string.warped_ip_failed
            ConnectionCode.LOAD_FAILED -> R.string.warped_load_failed
            ConnectionCode.SAVE_FAILED -> R.string.warped_save_failed
            ConnectionCode.TIMEOUT -> R.string.warped_timeout
            ConnectionCode.CORE_BIND_TIMEOUT,
            ConnectionCode.CORE_STOP_TIMEOUT -> R.string.warped_no_response
            ConnectionCode.CORE_IDENTITY -> R.string.warped_registration_failed
            ConnectionCode.CORE_WIREGUARD -> R.string.warped_wireguard_failed
            ConnectionCode.CORE_MASQUE -> R.string.warped_masque_failed
            ConnectionCode.FAILED,
            ConnectionCode.CORE_IO,
            ConnectionCode.CORE_SOCKS,
            ConnectionCode.CORE_FAILED,
            ConnectionCode.CORE_ABI,
            ConnectionCode.CORE_BUSY,
            ConnectionCode.CORE_EXIT,
            ConnectionCode.CORE_PERMISSION,
            ConnectionCode.CORE_BIND_FAILED -> R.string.warped_failed
        }

@Composable
internal fun ColumnScope.ConnectionLogScreen(log: ConnectionLog, onBack: () -> Unit) {
    val events by log.events.collectAsStateWithLifecycle()
    val clipboard = rememberClipboardHelper()
    val title = stringResource(R.string.warped_log)
    BackHandler(onBack = onBack)
    Header(R.string.warped_log, onBack = onBack) {
        IconButton(
            enabled = events.isNotEmpty(),
            onClick = { clipboard.copy(log.export(), title) },
        ) {
            Icon(Icons.Outlined.ContentCopy, stringResource(R.string.warped_log_copy))
        }
        IconButton(enabled = events.isNotEmpty(), onClick = log::clear) {
            Icon(Icons.Outlined.DeleteSweep, stringResource(R.string.clear))
        }
    }
    if (events.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.warped_log_empty),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    val clock = remember {
        DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT).withZone(ZoneId.systemDefault())
    }
    LazyColumn(Modifier.weight(1f).testTag("connection-log")) {
        items(events.asReversed()) { event -> ConnectionRow(event, clock) }
    }
}

@Composable
private fun ConnectionRow(event: ConnectionEvent, clock: DateTimeFormatter) {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val subject =
        when (event.code) {
            ConnectionCode.ENTRY_START,
            ConnectionCode.ENTRY_READY,
            ConnectionCode.ENTRY_RELEASED -> stringResource(R.string.warped_entry)
            ConnectionCode.XRAY_START,
            ConnectionCode.XRAY_STOP -> "Xray"
            ConnectionCode.HANDSHAKE_REPLY,
            ConnectionCode.HANDOFF_FAILED,
            ConnectionCode.HANDSHAKE_DONE -> stringResource(R.string.warped_handshake)
            else ->
                if (event.obfuscated) stringResource(R.string.warped_amneziawg)
                else event.protocol?.label
        }
    val tint =
        when (event.code) {
            ConnectionCode.CONNECTED,
            ConnectionCode.ENTRY_READY,
            ConnectionCode.HANDSHAKE_REPLY,
            ConnectionCode.HANDSHAKE_DONE -> colors.tertiary
            ConnectionCode.STARTING,
            ConnectionCode.ENTRY_START,
            ConnectionCode.XRAY_START,
            ConnectionCode.CORE_START,
            ConnectionCode.REGISTERING,
            ConnectionCode.SCANNING,
            ConnectionCode.HANDSHAKE,
            ConnectionCode.RECONNECTING,
            ConnectionCode.RETRY_GATEWAY,
            ConnectionCode.FORWARDING -> colors.primary
            ConnectionCode.ENTRY_RELEASED,
            ConnectionCode.XRAY_STOP,
            ConnectionCode.STOPPED -> colors.onSurfaceVariant
            else -> colors.error
        }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                clock.format(event.timestamp),
                style = typography.labelMedium,
                color = colors.onSurfaceVariant,
                fontFamily = FontFamily.Monospace,
            )
            subject?.let {
                Text(it, style = typography.labelMedium, color = colors.onSurfaceVariant)
            }
        }
        Text(stringResource(event.code.description), style = typography.bodyLarge)
        Text(
            event.code.name,
            style = typography.labelMedium,
            color = tint,
            fontFamily = FontFamily.Monospace,
        )
    }
    HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = colors.outlineVariant)
}
