package org.openwarpkit.warped.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SettingsEthernet
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.WarpSettings
import org.openwarpkit.warped.model.WarpedActions
import org.openwarpkit.warped.model.WarpedState

@Composable
internal fun ConnectionMode(state: WarpedState, actions: WarpedActions) {
    val settings = state.settings
    val active = state.phase.isRunning
    val editable = !active && !state.busy && !settings.killSwitch
    var editing by rememberSaveable { mutableStateOf(false) }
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
    if (!settings.proxyMode) return
    LinkRow(
        title = R.string.warped_socks_port,
        subtitle = settings.proxyPort.toString(),
        enabled = editable,
        icon = Icons.Outlined.SettingsEthernet,
    ) {
        editing = true
    }
    SelectionContainer {
        RowContent(
            title = stringResource(R.string.warped_socks_address),
            subtitle = stringResource(R.string.warped_socks_endpoint, settings.proxyPort),
        ) {}
    }
    Text(
        stringResource(R.string.warped_socks_help),
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
    if (editing && editable) {
        var input by
            rememberSaveable(settings.proxyPort) { mutableStateOf(settings.proxyPort.toString()) }
        val port = input.toIntOrNull()?.takeIf { it in WarpSettings.PROXY_PORTS }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(stringResource(R.string.warped_socks_port)) },
            text = {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = port == null,
                    supportingText = {
                        if (port == null) Text(stringResource(R.string.warped_socks_range))
                    },
                    modifier = Modifier.fillMaxWidth().testTag("proxy-port"),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = port != null,
                    onClick = {
                        if (port != null) actions.saveSettings(settings.copy(proxyPort = port))
                        editing = false
                    },
                ) {
                    Text(stringResource(R.string.save))
                }
            },
            dismissButton = {
                TextButton(onClick = { editing = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}
