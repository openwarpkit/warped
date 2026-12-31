package org.openwarpkit.warped.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Http
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.SettingsEthernet
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.*

internal class ProxyDraft(private val initial: WarpSettings) {
    var socks by mutableStateOf(initial.socksEnabled)
    var http by mutableStateOf(initial.httpEnabled)
    var socksPort by mutableStateOf(initial.proxyPort.toString())
    var httpPort by mutableStateOf(initial.httpPort.toString())
    var socks4 by mutableStateOf(initial.allowSocks4)
    var login by mutableStateOf(initial.proxyCredentials != null)
    var username by mutableStateOf(initial.proxyCredentials?.username.orEmpty())
    val password = TextFieldState(initial.proxyCredentials?.password.orEmpty())

    fun portError(value: String): Int? =
        if (value.toIntOrNull() !in WarpSettings.PROXY_PORTS) R.string.warped_socks_range else null

    val addressesError: Int?
        get() =
            when {
                !socks && !http -> R.string.warped_proxy_enable_one
                socks && portError(socksPort) != null -> R.string.warped_socks_range
                http && portError(httpPort) != null -> R.string.warped_socks_range
                socks && http && socksPort.toInt() == httpPort.toInt() ->
                    R.string.warped_proxy_distinct_ports
                else -> null
            }

    val loginError: Int?
        get() {
            if (!login) return null
            val secret = password.text.toString()
            return when {
                ':' in username -> R.string.warped_proxy_login_colon
                listOf(username, secret).any { it.isBlank() || it.any(Char::isISOControl) } ->
                    R.string.warped_proxy_login_missing
                username.encodeToByteArray().size > 255 || secret.encodeToByteArray().size > 255 ->
                    R.string.warped_proxy_login_length
                else -> null
            }
        }

    val valid
        get() = addressesError == null && loginError == null

    fun applyTo(settings: WarpSettings): WarpSettings {
        require(valid && settings.proxyMode)
        return settings.copy(
            socksEnabled = socks,
            proxyPort =
                socksPort.toIntOrNull()?.takeIf { it in WarpSettings.PROXY_PORTS }
                    ?: settings.proxyPort,
            httpEnabled = http,
            httpPort =
                httpPort.toIntOrNull()?.takeIf { it in WarpSettings.PROXY_PORTS }
                    ?: settings.httpPort,
            allowSocks4 = socks && socks4 && !login,
            proxyCredentials =
                if (login) ProxyCredentials(username, password.text.toString()) else null,
        )
    }

    val changed
        get() = !valid || applyTo(initial) != initial
}

@Composable
private fun PortField(
    @StringRes title: Int,
    tag: String,
    value: String,
    enabled: Boolean,
    invalid: Boolean,
    update: (String) -> Unit,
) {
    OutlinedTextField(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).testTag(tag),
        label = { Text(stringResource(title)) },
        value = value,
        onValueChange = update,
        prefix = { Text("127.0.0.1:") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        enabled = enabled,
        isError = invalid,
        supportingText =
            if (invalid) ({ Text(stringResource(R.string.warped_socks_range)) }) else null,
    )
}

@Composable
private fun ProxyHint(@StringRes id: Int) {
    Text(
        stringResource(id),
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
internal fun ColumnScope.ProxySettingsScreen(
    state: WarpedState,
    actions: WarpedActions,
    onBack: () -> Unit,
) {
    val draft = remember { ProxyDraft(state.settings) }
    val active = state.phase.isRunning
    val enabled = !state.busy && !active
    var confirm by remember { mutableStateOf(false) }
    val back: () -> Unit = { if (enabled && draft.changed) confirm = true else onBack() }
    val save: () -> Unit = {
        if (enabled && draft.valid) {
            if (draft.changed) actions.saveSettings(draft.applyTo(state.settings))
            onBack()
        }
    }
    BackHandler(onBack = back)
    Header(R.string.warped_proxy_settings, back) {
        TextButton(enabled = enabled && draft.valid, onClick = save) {
            Text(stringResource(R.string.save))
        }
    }
    Column(
        Modifier.fillMaxWidth()
            .weight(1f)
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp),
    ) {
        if (active) ProxyHint(R.string.warped_proxy_settings_busy)
        Section(R.string.warped_local_proxies)
        ToggleRow(
            R.string.warped_socks5,
            draft.socks,
            Icons.Outlined.SettingsEthernet,
            enabled = enabled,
        ) {
            draft.socks = it
            if (!it) draft.socks4 = false
        }
        if (draft.socks) {
            PortField(
                R.string.warped_socks_address,
                "proxy-port",
                draft.socksPort,
                enabled,
                draft.portError(draft.socksPort) != null,
            ) {
                draft.socksPort = it
            }
            ToggleRow(
                R.string.warped_socks4,
                draft.socks4 && !draft.login,
                subtitle = stringResource(R.string.warped_socks4_info),
                enabled = enabled && !draft.login,
            ) {
                draft.socks4 = it
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = 20.dp))
        ToggleRow(R.string.warped_http_proxy, draft.http, Icons.Outlined.Http, enabled = enabled) {
            draft.http = it
        }
        if (draft.http) {
            PortField(
                R.string.warped_http_address,
                "proxy-http-port",
                draft.httpPort,
                enabled,
                draft.portError(draft.httpPort) != null,
            ) {
                draft.httpPort = it
            }
        }
        draft.addressesError
            ?.takeUnless { it == R.string.warped_socks_range }
            ?.let { FormError(it) }
        Section(R.string.warped_credentials)
        ToggleRow(
            R.string.warped_require_login,
            draft.login,
            Icons.Outlined.Key,
            subtitle = stringResource(R.string.warped_shared_login),
            enabled = enabled,
        ) {
            draft.login = it
            if (it) draft.socks4 = false
        }
        if (draft.login) {
            OutlinedTextField(
                value = draft.username,
                onValueChange = { draft.username = it },
                label = { Text(stringResource(R.string.warped_username)) },
                enabled = enabled,
                singleLine = true,
                modifier =
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp).testTag("proxy-username"),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            )
            Spacer(Modifier.height(8.dp))
            SensitiveField(
                R.string.warped_password,
                draft.password,
                modifier = Modifier.padding(horizontal = 20.dp).testTag("proxy-password"),
                showLabel = R.string.warped_show_password,
                hideLabel = R.string.warped_hide_password,
                enabled = enabled,
            )
            draft.loginError?.let { FormError(it) }
        }
        ProxyHint(R.string.warped_socks_help)
    }
    if (confirm) SaveChangesDialog(enabled && draft.valid, { confirm = false }, onBack, save)
}
