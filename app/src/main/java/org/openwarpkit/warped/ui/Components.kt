package org.openwarpkit.warped.ui

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import org.openwarpkit.warped.R
import org.openwarpkit.warped.ui.common.label.GroupLabel

@Composable
internal fun Header(
    @StringRes title: Int,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(start = if (onBack == null) 20.dp else 4.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back))
            }
        }
        Text(
            text = stringResource(title),
            style =
                if (onBack == null) MaterialTheme.typography.headlineSmall
                else MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f).padding(vertical = 8.dp).semantics { heading() },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        actions()
    }
}

@Composable
internal fun Section(@StringRes label: Int) {
    GroupLabel(
        title = stringResource(label),
        modifier =
            Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 4.dp).semantics {
                heading()
            },
    )
}

@Composable
internal fun RowContent(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    subtitleMaxLines: Int = 2,
    supporting: (@Composable () -> Unit)? = null,
    trailing: @Composable () -> Unit,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 60.dp)
                .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (icon != null) Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (supporting != null) {
                supporting()
            } else if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = subtitleMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing()
    }
}

@Composable
internal fun LinkRow(
    @StringRes title: Int,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    supporting: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    RowContent(
        title = stringResource(title),
        subtitle = subtitle,
        icon = icon,
        supporting = supporting,
        modifier =
            modifier
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .alpha(if (enabled) 1f else 0.5f),
    ) {
        Icon(
            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun ToggleRow(
    @StringRes title: Int,
    value: Boolean,
    icon: ImageVector? = null,
    subtitle: String? = null,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    RowContent(
        title = stringResource(title),
        subtitle = subtitle,
        icon = icon,
        subtitleMaxLines = Int.MAX_VALUE,
        modifier =
            Modifier.toggleable(
                    value = value,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = onChange,
                )
                .alpha(if (enabled) 1f else 0.5f),
    ) {
        WarpedSwitch(value, enabled = enabled)
    }
}

@Composable
internal fun WarpedSwitch(
    checked: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onCheckedChange: ((Boolean) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Switch(
        checked = checked,
        modifier = modifier,
        enabled = enabled,
        onCheckedChange = onCheckedChange,
        colors =
            SwitchDefaults.colors(
                checkedTrackColor = colors.primaryContainer,
                checkedThumbColor = colors.onPrimaryContainer,
                uncheckedTrackColor = colors.surface,
                uncheckedThumbColor = colors.outline,
                uncheckedBorderColor = colors.outline,
            ),
    )
}

@Composable
internal fun <T> ChoiceRow(
    @StringRes title: Int,
    value: T?,
    options: List<T>,
    label: @Composable (T) -> String,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onChange: (T) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    LinkRow(
        title,
        subtitle = if (value == null) stringResource(R.string.not_set) else label(value),
        icon = icon,
        enabled = enabled && options.isNotEmpty(),
    ) {
        open = true
    }
    if (open) {
        ChoiceDialog(
            title = title,
            labels = options.map { label(it) },
            selected = options.indexOf(value),
            onDismiss = { open = false },
        ) {
            open = false
            onChange(options[it])
        }
    }
}

@Composable
internal fun ChoiceDialog(
    @StringRes title: Int,
    labels: List<String>,
    selected: Int,
    onDismiss: () -> Unit,
    onSelect: (Int) -> Unit,
) {
    var search by rememberSaveable { mutableStateOf("") }
    val matches =
        remember(search, labels) {
            labels.indices.filter { labels[it].contains(search.trim(), ignoreCase = true) }
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = {
            Column {
                if (labels.size > 8) SearchField(search) { search = it }
                LazyColumn(Modifier.heightIn(max = 420.dp).selectableGroup()) {
                    items(matches) { index ->
                        Row(
                            modifier =
                                Modifier.fillMaxWidth()
                                    .selectable(
                                        selected = index == selected,
                                        role = Role.RadioButton,
                                        onClick = { onSelect(index) },
                                    )
                                    .heightIn(min = 52.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(selected = index == selected, onClick = null)
                            Text(
                                text = labels[index],
                                color = MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(vertical = 8.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
internal fun SearchField(
    query: String,
    modifier: Modifier = Modifier,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onChange,
        label = { Text(stringResource(R.string.search)) },
        modifier = modifier.fillMaxWidth().padding(bottom = 8.dp),
        leadingIcon = { Icon(Icons.Outlined.Search, null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onChange("") }) {
                    Icon(Icons.Outlined.Clear, stringResource(R.string.clear))
                }
            }
        },
        singleLine = true,
    )
}

@Composable
internal fun SensitiveField(
    @StringRes label: Int,
    input: TextFieldState,
    modifier: Modifier = Modifier,
    @StringRes showLabel: Int = R.string.toggle_sensitive_data_visibility,
    @StringRes hideLabel: Int = R.string.toggle_sensitive_data_visibility,
    enabled: Boolean = true,
    @StringRes error: Int? = null,
) {
    var reveal by remember(input) { mutableStateOf(false) }
    LifecycleResumeEffect(input) { onPauseOrDispose { reveal = false } }
    if (reveal) ProtectEditorWindow()
    OutlinedSecureTextField(
        state = input,
        label = { Text(stringResource(label)) },
        enabled = enabled,
        modifier = modifier.fillMaxWidth(),
        textObfuscationMode =
            if (reveal) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
        trailingIcon = {
            IconButton(enabled = enabled, onClick = { reveal = !reveal }) {
                Icon(
                    imageVector =
                        if (reveal) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    contentDescription = stringResource(if (reveal) hideLabel else showLabel),
                )
            }
        },
        isError = error != null,
        supportingText = error?.let { { Text(stringResource(it)) } },
    )
}

@Composable
internal fun ProtectEditorWindow() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        val preserve = window.attributes.flags and secure != 0
        if (!preserve) window.addFlags(secure)
        onDispose { if (!preserve) window.clearFlags(secure) }
    }
}

@Composable
internal fun SaveChangesDialog(
    enabled: Boolean,
    onDismiss: () -> Unit,
    onDiscard: () -> Unit,
    onSave: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.warped_save_changes)) },
        dismissButton = {
            TextButton(onClick = onDiscard) { Text(stringResource(R.string.warped_discard)) }
        },
        confirmButton = {
            TextButton(onClick = onSave, enabled = enabled) { Text(stringResource(R.string.save)) }
        },
    )
}

@Composable
internal fun ConfirmAction(
    @StringRes title: Int,
    @StringRes action: Int,
    onDismiss: () -> Unit,
    message: String? = null,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = message?.let { { Text(it) } },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(action), color = MaterialTheme.colorScheme.error)
            }
        },
    )
}
