package org.openwarpkit.warped.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.DnsCatalog
import org.openwarpkit.warped.model.DnsProvider
import org.openwarpkit.warped.model.ProfileError

internal class DnsEditor(private val initial: String) {
    private val initialChoice = DnsCatalog.find(initial)
    private var manual = if (initialChoice == null) initial else ""
    var choice by mutableStateOf(initialChoice)
        private set

    val custom: Boolean
        get() = choice == null

    fun select(provider: DnsProvider?, current: String): String {
        if (custom) manual = current
        choice = provider
        return when (provider) {
            null -> manual
            initialChoice -> initial
            else -> provider.value
        }
    }
}

private fun DnsProvider.displayName(): String = if (encrypted) "DoH · $label" else label

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DnsField(draft: ProfileDraft, error: ProfileError?) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val editor = draft.dnsEditor
    val custom = stringResource(R.string.warped_dns_custom)
    fun select(provider: DnsProvider?) {
        val value = editor.select(provider, draft.profile.dns)
        draft.profile = draft.profile.copy(dns = value)
        expanded = false
    }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = Modifier.formField(),
    ) {
        OutlinedTextField(
            modifier =
                Modifier.fillMaxWidth()
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                    .testTag("dns-selector"),
            readOnly = true,
            value = editor.choice?.displayName() ?: custom,
            onValueChange = {},
            label = { Text(stringResource(R.string.dns_servers)) },
            maxLines = 2,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.heightIn(max = 380.dp).testTag("dns-options"),
        ) {
            DnsCatalog.providers.forEachIndexed { index, option ->
                val previous = DnsCatalog.providers.getOrNull(index - 1)
                if (
                    previous != null &&
                        (previous.isCommunity != option.isCommunity ||
                            previous.encrypted != option.encrypted)
                )
                    HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(option.displayName()) },
                    leadingIcon = {
                        RadioButton(selected = editor.choice == option, onClick = null)
                    },
                    onClick = { select(option) },
                )
            }
            HorizontalDivider()
            DropdownMenuItem(
                modifier = Modifier.testTag("dns-option-custom"),
                text = { Text(custom) },
                leadingIcon = { RadioButton(selected = editor.custom, onClick = null) },
                onClick = { select(null) },
            )
        }
    }
    if (editor.custom) {
        FormField(
            label = R.string.dns_servers,
            value = draft.profile.dns,
            modifier = Modifier.testTag("dns-custom"),
            error = R.string.warped_dns_invalid.takeIf { error == ProfileError.DNS },
            helper = R.string.warped_dns_hint,
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri),
            clearable = true,
        ) {
            draft.profile = draft.profile.copy(dns = it)
        }
    }
}
