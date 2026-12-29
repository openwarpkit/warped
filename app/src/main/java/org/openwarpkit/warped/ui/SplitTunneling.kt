package org.openwarpkit.warped.ui

import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.AppEntry
import org.openwarpkit.warped.model.SplitMode
import org.openwarpkit.warped.model.WarpSettings
import org.openwarpkit.warped.model.WarpedActions
import org.openwarpkit.warped.model.WarpedState

internal val SplitMode.label: Int
    get() =
        when (this) {
            SplitMode.OFF -> R.string.warped_split_off
            SplitMode.INCLUDE -> R.string.warped_split_on
            SplitMode.BYPASS -> R.string.warped_split_bypass
        }

internal data class SplitDraft(
    val mode: SplitMode,
    val included: Set<String>,
    val bypassed: Set<String>,
) {
    constructor(
        settings: WarpSettings,
    ) : this(settings.splitMode, settings.includedApps, settings.excludedApps)

    val selected: Set<String>
        get() =
            when (mode) {
                SplitMode.INCLUDE -> included
                SplitMode.BYPASS -> bypassed
                SplitMode.OFF -> emptySet()
            }

    fun toggle(pkg: String, checked: Boolean): SplitDraft {
        val next = if (checked) selected + pkg else selected - pkg
        return when (mode) {
            SplitMode.INCLUDE -> copy(included = next)
            SplitMode.BYPASS -> copy(bypassed = next)
            SplitMode.OFF -> this
        }
    }

    fun applyTo(settings: WarpSettings) =
        settings.copy(
            splitMode = mode,
            includedApps = included,
            excludedApps = bypassed,
        )
}

@Composable
internal fun ColumnScope.SplitTunneling(
    draft: SplitDraft,
    state: WarpedState,
    actions: WarpedActions,
    onChange: (SplitDraft) -> Unit,
    onBack: () -> Unit,
) {
    val saved = SplitDraft(state.settings)
    var search by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf(false) }
    var saving by rememberSaveable { mutableStateOf(false) }
    val installed = remember(state.apps) { state.apps.mapTo(hashSetOf()) { it.packageName } }
    val valid = draft.mode != SplitMode.INCLUDE || draft.included.any { it in installed }
    val back = {
        if (!saving) {
            if (saved != draft) confirm = true else onBack()
        }
    }
    val save = {
        confirm = false
        if (saved == draft) onBack()
        else if (valid) {
            actions.clearError()
            saving = true
            actions.saveSettings(draft.applyTo(state.settings))
        }
    }
    LaunchedEffect(saved, state.errorRes, saving) {
        if (state.errorRes != null) saving = false else if (saving && draft == saved) onBack()
    }
    BackHandler(onBack = back)
    val canSave = !state.busy && !saving && valid
    Header(R.string.splt_tunneling, onBack = back) {
        TextButton(enabled = canSave, onClick = save) { Text(stringResource(R.string.save)) }
    }
    if (confirm) {
        SaveChangesDialog(
            enabled = canSave,
            onDismiss = { confirm = false },
            onDiscard = onBack,
            onSave = save,
        )
    }
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        SplitMode.entries.forEachIndexed { index, option ->
            SegmentedButton(
                selected = draft.mode == option,
                enabled = !saving,
                onClick = { onChange(draft.copy(mode = option)) },
                shape = SegmentedButtonDefaults.itemShape(index, SplitMode.entries.size),
                colors =
                    SegmentedButtonDefaults.colors(
                        activeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        activeContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                icon = {},
            ) {
                Text(stringResource(option.label))
            }
        }
    }
    Text(
        stringResource(
            when (draft.mode) {
                SplitMode.OFF -> R.string.all_apps_tunneled
                SplitMode.INCLUDE -> R.string.warped_only_selected
                SplitMode.BYPASS -> R.string.warped_bypass_selected
            },
        ),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
    )
    if (draft.mode == SplitMode.OFF) return
    if (!valid && !state.busy) FormError(R.string.warped_choose_app)
    val apps =
        remember(state.apps, saved, draft.mode) {
            val initial = saved.copy(mode = draft.mode).selected
            val missing = initial - installed
            (state.apps + missing.map { AppEntry(it, it) }).sortedBy { it.packageName !in initial }
        }
    val visible =
        remember(search, apps) {
            val query = search.trim()
            apps.filter { it.label.contains(query, true) || it.packageName.contains(query, true) }
        }
    SearchField(search, Modifier.padding(horizontal = 20.dp)) { search = it }
    val icons = remember(state.apps, LocalDensity.current) { LruCache<String, ImageBitmap>(64) }
    key(draft.mode, search) {
        LazyColumn(Modifier.weight(1f).imePadding()) {
            items(visible, key = { it.packageName }) { app ->
                val checked = app.packageName in draft.selected
                Row(
                    modifier =
                        Modifier.fillMaxWidth()
                            .toggleable(
                                value = checked,
                                enabled = !saving && (app.packageName in installed || checked),
                                role = Role.Checkbox,
                                onValueChange = { onChange(draft.toggle(app.packageName, it)) },
                            )
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    AppIcon(app.packageName, icons)
                    Column(Modifier.weight(1f)) {
                        Text(
                            app.label,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (app.label != app.packageName) {
                            Text(
                                app.packageName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Checkbox(checked = checked, onCheckedChange = null)
                }
            }
        }
    }
}

@Composable
private fun AppIcon(pkg: String, cache: LruCache<String, ImageBitmap>) {
    val size = 38.dp
    val pixels = with(LocalDensity.current) { size.roundToPx() }
    val manager = LocalContext.current.packageManager
    val icon by
        produceState(cache[pkg], pkg, cache) {
            if (value == null)
                value =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            manager.getApplicationIcon(pkg).toBitmap(pixels, pixels).asImageBitmap()
                        }
                            .getOrNull()
                            ?.also { cache.put(pkg, it) }
                    }
        }
    val loaded = icon
    if (loaded != null) Image(loaded, null, Modifier.size(size).testTag("app-icon"))
    else
        Icon(
            Icons.Outlined.Apps,
            null,
            Modifier.size(size),
            tint = MaterialTheme.colorScheme.outline,
        )
}
