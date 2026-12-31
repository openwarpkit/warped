package org.openwarpkit.warped.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.PingTarget
import org.openwarpkit.warped.model.WarpedActions
import org.openwarpkit.warped.model.WarpedState

@Composable
internal fun TestUrlSetting(state: WarpedState, actions: WarpedActions) {
    var open by rememberSaveable { mutableStateOf(false) }
    val url = state.settings.testUrl
    LinkRow(
        title = R.string.warped_test_url,
        subtitle = url,
        icon = Icons.Outlined.Speed,
        enabled = !state.busy,
    ) {
        open = true
    }
    if (!open) return
    var input by rememberSaveable(url) { mutableStateOf(url) }
    val target = remember(input) { PingTarget.parse(input) }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.warped_test_url)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.warped_test_url_help))
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    modifier = Modifier.fillMaxWidth().testTag("test-url"),
                    value = input,
                    onValueChange = { input = it },
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Done,
                        ),
                    maxLines = 3,
                    textStyle = MaterialTheme.typography.bodyMedium,
                    isError = input.isNotEmpty() && target == null,
                    trailingIcon = {
                        if (input.isNotEmpty())
                            IconButton(onClick = { input = "" }) {
                                Icon(Icons.Outlined.Close, stringResource(R.string.clear))
                            }
                    },
                )
                if (input.isNotEmpty() && target == null)
                    FormError(R.string.warped_test_url_invalid)
                Spacer(Modifier.height(8.dp))
                Column(Modifier.selectableGroup()) {
                    TestUrlSuggestion(R.string.warped_test_google, PingTarget.GOOGLE, input) {
                        input = it
                    }
                    TestUrlSuggestion(
                        R.string.warped_test_cloudflare,
                        PingTarget.CLOUDFLARE,
                        input,
                    ) {
                        input = it
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = target != null && !state.busy,
                onClick = {
                    if (target != null && target.url != url)
                        actions.saveSettings(state.settings.copy(testUrl = target.url))
                    open = false
                },
            ) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun TestUrlSuggestion(
    @StringRes label: Int,
    url: String,
    input: String,
    select: (String) -> Unit,
) {
    val selected = input.trim() == url
    Row(
        Modifier.fillMaxWidth()
            .selectable(selected, role = Role.RadioButton, onClick = { select(url) })
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column {
            Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
            Text(
                url,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
