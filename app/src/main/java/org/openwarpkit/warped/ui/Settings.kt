package org.openwarpkit.warped.ui

import android.content.Intent
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.AppEntry
import org.openwarpkit.warped.model.Appearance
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.WarpedActions
import org.openwarpkit.warped.model.WarpedState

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
    val count = settings.excludedApps.size
    var confirmKillSwitch by rememberSaveable { mutableStateOf(false) }
    var chooseDns by rememberSaveable { mutableStateOf(false) }
    Header(R.string.settings)
    LazyColumn(Modifier.weight(1f)) {
        item {
            Section(R.string.network)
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
            LinkRow(
                title = R.string.splt_tunneling,
                subtitle =
                    if (count == 0) stringResource(R.string.all_apps_tunneled)
                    else pluralStringResource(R.plurals.apps_bypassed, count, count),
                icon = Icons.Outlined.Apps,
                enabled = !state.busy,
                onClick = onApps,
            )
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
                options = Appearance.entries,
                label = {
                    stringResource(
                        when (it) {
                            Appearance.SYSTEM -> R.string.automatic
                            Appearance.LIGHT -> R.string.light
                            Appearance.DARK -> R.string.dark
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

@Composable
internal fun ColumnScope.AppExclusions(
    selected: Set<String>,
    state: WarpedState,
    actions: WarpedActions,
    onChange: (Set<String>) -> Unit,
    onBack: () -> Unit,
) {
    var search by rememberSaveable { mutableStateOf("") }
    var discard by rememberSaveable { mutableStateOf(false) }
    var saving by rememberSaveable { mutableStateOf(false) }
    val saved = state.settings.excludedApps
    val apps =
        remember(state.apps, saved) {
            val missing = saved - state.apps.map { it.packageName }.toSet()
            (state.apps + missing.map { AppEntry(it, it) }).sortedBy { it.packageName !in saved }
        }
    val visible =
        remember(search, apps) {
            val query = search.trim()
            apps.filter {
                it.label.contains(query, ignoreCase = true) ||
                    it.packageName.contains(query, ignoreCase = true)
            }
        }
    val back: () -> Unit = {
        if (!saving) {
            if (selected != saved) discard = true else onBack()
        }
    }
    LaunchedEffect(saved, state.errorRes, saving) {
        if (state.errorRes != null) saving = false else if (saving && selected == saved) onBack()
    }
    BackHandler(onBack = back)
    Header(R.string.select_apps_to_exclude, onBack = back) {
        TextButton(
            enabled = !state.busy && !saving,
            onClick = {
                if (selected == saved) onBack()
                else {
                    actions.clearError()
                    saving = true
                    actions.saveSettings(state.settings.copy(excludedApps = selected))
                }
            },
        ) {
            Text(stringResource(R.string.save))
        }
    }
    SearchField(search, Modifier.padding(horizontal = 20.dp)) { search = it }
    LazyColumn(Modifier.weight(1f).imePadding()) {
        items(visible, key = { it.packageName }) { app ->
            val checked = app.packageName in selected
            Row(
                modifier =
                    Modifier.fillMaxWidth()
                        .toggleable(
                            value = checked,
                            enabled = !saving,
                            role = Role.Checkbox,
                            onValueChange = {
                                onChange(
                                    if (it) selected + app.packageName
                                    else selected - app.packageName,
                                )
                            },
                        )
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(app.label, style = MaterialTheme.typography.bodyLarge)
                    if (app.label != app.packageName) {
                        Text(
                            app.packageName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Checkbox(checked = checked, onCheckedChange = null)
            }
        }
    }
    if (discard) {
        ConfirmAction(
            title = R.string.warped_discard_changes,
            action = R.string.warped_discard,
            onDismiss = { discard = false },
            onConfirm = onBack,
        )
    }
}
