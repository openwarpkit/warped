package org.openwarpkit.warped.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.ManualSettings
import org.openwarpkit.warped.model.ProfileError
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.WarpedActions
import org.openwarpkit.warped.model.WarpedState
import org.openwarpkit.warped.model.validationError
import org.openwarpkit.warped.ui.common.functions.rememberClipboardHelper
import org.openwarpkit.warped.ui.common.label.GroupLabel

@Composable
internal fun AdvancedFields(draft: ProfileDraft, error: ProfileError?) {
    val profile = draft.profile
    val invalid = error == ProfileError.ADVANCED
    RowContent(
        title = stringResource(R.string.advanced),
        modifier = Modifier.clickable(role = Role.Button) { draft.advanced = !draft.advanced },
        icon = Icons.Outlined.Settings,
    ) {
        Icon(if (draft.advanced) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
    }
    if (!draft.advanced) return

    if (profile.protocol == Protocol.GOOL) {
        val natError =
            when (error) {
                ProfileError.NAT64 -> R.string.warped_invalid_nat64
                ProfileError.NAT64_IPV6 -> R.string.warped_nat64_ipv6
                else -> null
            }
        TechnicalField("NAT64", profile.nat64, natError) {
            draft.profile = profile.copy(nat64 = it)
        }
    }
    if (profile.protocol.masque) {
        GroupLabel("TLS", modifier = Modifier.formField())
        ToggleRow(title = R.string.warped_verify_certificate, value = profile.verifyCertificate) {
            draft.profile = profile.copy(verifyCertificate = it)
        }
        RowContent(
            title = "ECH",
            modifier =
                Modifier.toggleable(value = profile.ech, role = Role.Switch) {
                    draft.profile = profile.copy(ech = it)
                },
        ) {
            WarpedSwitch(checked = profile.ech)
        }
        val badSni =
            invalid &&
                draft.candidate().copy(nat64 = "", team = "", accessToken = "").validationError() ==
                    ProfileError.ADVANCED
        TechnicalField("SNI", profile.sni, R.string.config_error.takeIf { badSni }) {
            draft.profile = profile.copy(sni = it)
        }
    }
    GroupLabel("Zero Trust", modifier = Modifier.formField().padding(top = 12.dp))
    val invalidTeam =
        invalid &&
            draft.candidate().copy(nat64 = "", sni = "").validationError() == ProfileError.ADVANCED
    FormField(
        label = R.string.warped_team,
        value = profile.team,
        error = R.string.config_error.takeIf { invalidTeam },
        keyboard = KeyboardOptions(keyboardType = KeyboardType.Ascii),
    ) {
        draft.profile = profile.copy(team = it)
    }
    SensitiveField(
        label = R.string.warped_token,
        input = draft.token,
        modifier = Modifier.formField(),
        error = R.string.config_error.takeIf { invalidTeam },
    )
}

@Composable
private fun TechnicalField(
    protocol: String,
    value: String,
    @StringRes error: Int?,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(protocol) },
        modifier = Modifier.formField().testTag(protocol),
        singleLine = true,
        isError = error != null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
    )
    if (error != null) FormError(error)
}

@Composable
internal fun PresetControls(draft: ProfileDraft, state: WarpedState, actions: WarpedActions) {
    val presets = state.presets
    val manual = draft.manualSettings()
    val valid = remember(manual) { manual.toNoise().isValid() }
    val clipboard = rememberClipboardHelper()
    var invalidClipboard by remember(draft, manual) { mutableStateOf(false) }
    val active =
        draft.preset?.takeIf { presets[it] == manual }
            ?: presets.entries.firstOrNull { it.value == manual }?.key
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    TextButton(
        modifier = Modifier.padding(horizontal = 12.dp),
        enabled = !draft.pending && !state.busy,
        onClick = {
            clipboard.paste { input -> invalidClipboard = !draft.pasteManualFields(input) }
        },
    ) {
        Icon(Icons.Outlined.ContentPaste, null)
        Text(stringResource(R.string.add_from_clipboard), modifier = Modifier.padding(start = 8.dp))
    }
    if (invalidClipboard) FormError(R.string.warped_invalid_noise)
    if (presets.isNotEmpty()) {
        ChoiceRow(
            title = R.string.warped_preset,
            value = active,
            options = presets.keys.sorted(),
            label = { it },
            enabled = !state.busy,
        ) {
            draft.usePreset(it, presets.getValue(it))
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        TextButton(
            onClick = {
                name = ""
                naming = true
            },
            modifier = Modifier.weight(1f, fill = false),
            enabled = valid && !state.busy,
        ) {
            Text(stringResource(R.string.warped_save_preset))
        }
        TextButton(onClick = { draft.usePreset(null, ManualSettings()) }) {
            Text(stringResource(R.string.warped_reset))
        }
        if (active != null) {
            IconButton(enabled = !state.busy, onClick = { deleting = active }) {
                Icon(Icons.Outlined.DeleteOutline, stringResource(R.string.warped_delete_preset))
            }
        }
    }
    if (naming) {
        val key = name.trim()
        val duplicate = presets.keys.any { it.equals(key, ignoreCase = true) }
        AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text(stringResource(R.string.warped_save_preset)) },
            text = {
                Column {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { if (it.length <= 64) name = it },
                        label = { Text(stringResource(R.string.warped_preset_name)) },
                        singleLine = true,
                        isError = duplicate,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !state.busy && valid && !duplicate && key.isNotEmpty(),
                    onClick = {
                        actions.savePreset(key, manual)
                        draft.preset = key
                        naming = false
                    },
                ) {
                    Text(stringResource(R.string.save))
                }
            },
            dismissButton = {
                TextButton(onClick = { naming = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    deleting?.let { key ->
        ConfirmAction(
            title = R.string.warped_delete_preset,
            action = R.string.delete,
            message = key,
            onDismiss = { deleting = null },
        ) {
            actions.deletePreset(key)
            deleting = null
        }
    }
}
