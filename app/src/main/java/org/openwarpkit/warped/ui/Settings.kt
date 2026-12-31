package org.openwarpkit.warped.ui

import android.content.Intent
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SignalCellularAlt
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.Appearance
import org.openwarpkit.warped.model.SplitMode
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.WarpedActions
import org.openwarpkit.warped.model.WarpedState
import org.openwarpkit.warped.warped

@Composable
internal fun ColumnScope.Automation(state: WarpedState, actions: WarpedActions) {
    val settings = state.settings
    val available = !state.busy && state.profiles.isNotEmpty()
    val preferred =
        state.profiles.find { it.id == settings.defaultId } ?: state.profiles.firstOrNull()
    Header(R.string.auto_tunnel)
    LazyColumn(Modifier.weight(1f)) {
        item {
            ChoiceRow(
                title = R.string.primary_tunnel,
                value = preferred,
                options = state.profiles,
                label = { it.name },
                icon = Icons.Outlined.StarOutline,
                enabled = available,
            ) {
                actions.saveSettings(settings.copy(defaultId = it.id))
            }
            ToggleRow(
                title = R.string.auto_tunnel_title,
                value = settings.autoConnect,
                icon = Icons.Outlined.Bolt,
                enabled = !state.busy && (state.profiles.isNotEmpty() || settings.autoConnect),
            ) {
                actions.saveSettings(settings.copy(autoConnect = it))
            }
            ToggleRow(
                title = R.string.restart_at_boot,
                value = settings.onBoot,
                icon = Icons.Outlined.PowerSettingsNew,
                enabled = !state.busy && (state.profiles.isNotEmpty() || settings.onBoot),
            ) {
                actions.saveSettings(settings.copy(onBoot = it))
            }
        }
        item {
            Section(R.string.networks)
            ToggleRow(
                title = R.string.tunnel_on_wifi,
                value = settings.onWifi,
                icon = Icons.Outlined.Wifi,
                enabled = available && settings.autoConnect,
            ) {
                actions.saveSettings(settings.copy(onWifi = it))
            }
            ToggleRow(
                title = R.string.tunnel_mobile_data,
                value = settings.onMobile,
                icon = Icons.Outlined.SignalCellularAlt,
                enabled = available && settings.autoConnect,
            ) {
                actions.saveSettings(settings.copy(onMobile = it))
            }
        }
    }
}

@Composable
internal fun ColumnScope.Settings(
    state: WarpedState,
    actions: WarpedActions,
    onDns: (WarpProfile) -> Unit,
    onApps: () -> Unit,
) {
    val context = LocalContext.current
    val settings = state.settings
    var showProxy by rememberSaveable { mutableStateOf(false) }
    if (showProxy && settings.proxyMode) {
        ProxySettingsScreen(state, actions) { showProxy = false }
        return
    }
    var showLog by rememberSaveable { mutableStateOf(false) }
    if (showLog) {
        ConnectionLogScreen(context.warped.log) { showLog = false }
        return
    }
    val split = SplitDraft(settings)
    var confirmKillSwitch by rememberSaveable { mutableStateOf(false) }
    var chooseDns by rememberSaveable { mutableStateOf(false) }
    Header(R.string.settings)
    LazyColumn(Modifier.weight(1f)) {
        item {
            Section(R.string.network)
            ConnectionMode(state, actions) { showProxy = true }
            TestUrlSetting(state, actions)
            if (!settings.proxyMode)
                ToggleRow(
                    title = R.string.lockdown,
                    value = settings.killSwitch,
                    subtitle = stringResource(R.string.warped_kill_switch_hint),
                    icon = Icons.Outlined.Lock,
                    enabled = !state.busy,
                ) {
                    confirmKillSwitch = true
                }
            LinkRow(
                title = R.string.dns_settings,
                icon = Icons.Outlined.Dns,
                enabled = !state.busy && state.profiles.isNotEmpty(),
            ) {
                if (state.profiles.size == 1) onDns(state.profiles.single()) else chooseDns = true
            }
            if (!settings.proxyMode)
                LinkRow(
                    title = R.string.splt_tunneling,
                    subtitle =
                        when {
                            split.mode == SplitMode.OFF ->
                                stringResource(R.string.all_apps_tunneled)
                            split.mode == SplitMode.BYPASS && split.selected.isNotEmpty() ->
                                pluralStringResource(
                                    R.plurals.apps_bypassed,
                                    split.selected.size,
                                    split.selected.size,
                                )
                            else -> stringResource(split.mode.label) + " · " + split.selected.size
                        },
                    icon = Icons.Outlined.Apps,
                    enabled = !state.busy,
                    onClick = onApps,
                )
            LinkRow(
                title = R.string.warped_log,
                icon = Icons.AutoMirrored.Outlined.ReceiptLong,
                modifier = Modifier.testTag("connection-log"),
            ) {
                showLog = true
            }
            if (!settings.proxyMode)
                LinkRow(title = R.string.vpn_settings, icon = Icons.Outlined.Settings) {
                    val vpn = Intent(AndroidSettings.ACTION_VPN_SETTINGS)
                    val settingsIntent =
                        if (vpn.resolveActivity(context.packageManager) != null) vpn
                        else Intent(AndroidSettings.ACTION_SETTINGS)
                    context.startActivity(settingsIntent)
                }
        }
        item {
            Section(R.string.appearance)
            ChoiceRow(
                title = R.string.display_theme,
                value = settings.theme,
                options =
                    Appearance.entries.filter {
                        it != Appearance.ADAPTIVE || Build.VERSION.SDK_INT >= 31
                    },
                label = {
                    stringResource(
                        when (it) {
                            Appearance.SYSTEM -> R.string.automatic
                            Appearance.LIGHT -> R.string.light
                            Appearance.DARK -> R.string.dark
                            Appearance.ADAPTIVE -> R.string.warped_adaptive
                        },
                    )
                },
                icon = Icons.Outlined.Palette,
                enabled = !state.busy,
            ) {
                actions.saveSettings(settings.copy(theme = it))
            }
        }
    }
    if (chooseDns) {
        ChoiceDialog(
            title = R.string.dns_settings,
            labels = state.profiles.map { it.name },
            selected = -1,
            onDismiss = { chooseDns = false },
        ) {
            chooseDns = false
            onDns(state.profiles[it])
        }
    }
    if (confirmKillSwitch) {
        ConfirmAction(
            title =
                if (settings.killSwitch) R.string.kill_switch_turn_off
                else R.string.kill_switch_turn_on,
            action = R.string.yes,
            message = stringResource(R.string.warped_kill_switch_hint),
            onDismiss = { confirmKillSwitch = false },
        ) {
            confirmKillSwitch = false
            actions.saveSettings(settings.copy(killSwitch = !settings.killSwitch))
        }
    }
}
