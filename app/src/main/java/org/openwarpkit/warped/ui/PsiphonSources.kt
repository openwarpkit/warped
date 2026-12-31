package org.openwarpkit.warped.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.util.Locale
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.WarpedActions
import org.openwarpkit.warped.model.WarpedState

private val countries = Locale.getISOCountries().toSet() + "XK"

internal fun String.isPsiphonRegion() = this in countries

internal fun psiphonChoices(saved: Set<String>, active: String?): List<String> =
    (saved + listOfNotNull(active)).filter { it.isPsiphonRegion() }.sorted()

@Composable
private fun CountryName(code: String) {
    val locale = LocalConfiguration.current.locales[0]
    val name =
        remember(code, locale) {
            Locale.Builder().setRegion(code).build().getDisplayCountry(locale).ifBlank { code }
        }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        CountryFlag(code)
        Text(
            name,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun PsiphonSourceRow(
    region: String,
    state: WarpedState,
    actions: WarpedActions,
    selection: ProviderSelection?,
) {
    var deleting by rememberSaveable(region) { mutableStateOf(false) }
    val modifier = Modifier.testTag("psiphon-$region")
    RowContent(
        title = "Psiphon",
        modifier =
            if (selection == null) modifier
            else
                modifier.clickable(enabled = !state.busy, role = Role.Button) {
                    selection.onPsiphon(region)
                },
        supporting = { CountryName(region) },
    ) {
        if (selection != null) {
            Icon(
                Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            IconButton(enabled = !state.busy, onClick = { deleting = true }) {
                Icon(Icons.Outlined.DeleteOutline, stringResource(R.string.warped_delete_psiphon))
            }
        }
    }
    if (deleting) {
        ConfirmAction(
            title = R.string.warped_delete_psiphon,
            action = R.string.delete,
            message = region,
            onDismiss = { deleting = false },
        ) {
            deleting = false
            actions.saveSettings(
                state.settings.copy(
                    psiphonRegions = state.settings.psiphonRegions - region,
                    psiphonEntries = state.settings.psiphonEntries - region,
                ),
            )
        }
    }
}

@Composable
internal fun RegionChoice(
    code: String,
    optional: Boolean,
    enabled: Boolean,
    onChange: (String) -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    val names =
        remember(locale) {
            countries.associateWith {
                Locale.Builder().setRegion(it).build().getDisplayCountry(locale).ifBlank { it }
            }
        }
    val options =
        remember(locale, optional) {
            val collator = java.text.Collator.getInstance(locale)
            (if (optional) listOf("") else emptyList()) +
                names.keys.sortedWith { a, b ->
                    collator.compare(names.getValue(a), names.getValue(b))
                }
        }
    ChoiceRow(
        title = R.string.warped_country,
        value = code.takeIf { it in options },
        options = options,
        enabled = enabled,
        label = { if (it.isEmpty()) stringResource(R.string.automatic) else names.getValue(it) },
        onChange = onChange,
    )
}

@Composable
internal fun AddPsiphonDialog(
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var region by rememberSaveable { mutableStateOf("") }
    val valid = region.isPsiphonRegion()
    AlertDialog(
        title = { Text(stringResource(R.string.warped_add_psiphon)) },
        onDismissRequest = onDismiss,
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RegionChoice(region, optional = false, enabled = !busy) { region = it }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid && !busy,
                modifier = Modifier.testTag("psiphon-commit"),
                onClick = { onSave(region) },
            ) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
