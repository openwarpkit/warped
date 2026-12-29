package org.openwarpkit.warped.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DeleteOutline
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.ManualSettings
import org.openwarpkit.warped.model.ProfileError
import org.openwarpkit.warped.model.WarpedActions
import org.openwarpkit.warped.model.WarpedState
import org.openwarpkit.warped.ui.common.functions.rememberClipboardHelper

@Composable
internal fun SniField(draft: ProfileDraft, error: ProfileError?) {
    val invalid = error == ProfileError.ADVANCED
    OutlinedTextField(
        value = draft.profile.sni,
        onValueChange = { draft.profile = draft.profile.copy(sni = it) },
        label = { Text("SNI") },
        modifier = Modifier.formField().testTag("SNI"),
        singleLine = true,
        isError = invalid,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        supportingText =
            if (invalid) {
                { Text(stringResource(R.string.config_error)) }
            } else null,
    )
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
