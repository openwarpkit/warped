package org.openwarpkit.warped.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.WarpedActions
import org.openwarpkit.warped.model.WarpedState

@Composable
internal fun ConnectionMode(state: WarpedState, actions: WarpedActions, onProxy: () -> Unit) {
    val settings = state.settings
    val active = state.phase.isRunning
    val editable = !active && !state.busy && !settings.killSwitch
    ChoiceRow(
        title = R.string.warped_connection_mode,
        value = settings.proxyMode,
        options = listOf(false, true),
        label = {
            stringResource(if (it) R.string.warped_socks_mode else R.string.warped_vpn_mode)
        },
        icon = Icons.Outlined.SwapHoriz,
        enabled = editable,
    ) { mode ->
        if (editable && mode != settings.proxyMode)
            actions.saveSettings(settings.copy(proxyMode = mode))
    }
    if (settings.proxyMode) {
        FilledTonalButton(
            onClick = onProxy,
            modifier =
                Modifier.fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp)
                    .testTag("proxy-settings"),
        ) {
            Text(stringResource(R.string.warped_proxy_settings))
        }
    }
    if (active || settings.killSwitch) {
        Text(
            stringResource(
                if (active) R.string.warped_socks_busy else R.string.warped_socks_lockdown,
            ),
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
