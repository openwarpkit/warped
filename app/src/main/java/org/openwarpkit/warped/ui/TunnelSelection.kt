package org.openwarpkit.warped.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.WarpedActions
import org.openwarpkit.warped.model.WarpedState

@Composable
internal fun SelectionBar(
    selection: MutableList<String>,
    visible: List<String>,
    state: WarpedState,
    actions: WarpedActions,
) {
    var deleting by remember { mutableStateOf(false) }
    var grouping by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    BackHandler { selection.clear() }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = selection::clear) {
            Icon(Icons.Outlined.Close, stringResource(R.string.warped_close))
        }
        Text(
            stringResource(R.string.warped_selected, selection.size),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
        )
        IconButton(enabled = !state.busy, onClick = { grouping = true }) {
            Icon(Icons.Outlined.Folder, stringResource(R.string.move_to_group))
        }
        IconButton(enabled = !state.busy, onClick = { deleting = true }) {
            Icon(Icons.Outlined.DeleteOutline, stringResource(R.string.delete))
        }
        Box {
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Outlined.MoreVert, stringResource(R.string.advanced))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.warped_select_all)) },
                    onClick = {
                        selection.addAll(visible.filterNot { it in selection })
                        menu = false
                    },
                )
            }
        }
    }
    if (deleting) {
        val chosen = state.profiles.filter { it.id in selection }
        val blocked =
            when {
                state.phase.isRunning && state.activeId in selection ->
                    R.string.delete_active_message
                state.profiles.any { it.entryProfileId in selection } ||
                    state.subscriptions.any { it.entryProfileId in selection } ||
                    state.settings.psiphonEntries.values.any { it in selection } ->
                    R.string.warped_entry_in_use
                else -> null
            }
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(blocked ?: R.string.warped_delete_selected)) },
            text = {
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(chosen) { Text(it.name, Modifier.padding(vertical = 4.dp)) }
                }
            },
            confirmButton = {
                if (blocked == null)
                    TextButton(
                        enabled = !state.busy,
                        onClick = {
                            actions.deleteProfiles(selection.toSet())
                            selection.clear()
                        },
                    ) {
                        Text(
                            stringResource(R.string.delete),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
            },
            dismissButton = {
                TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    if (grouping) {
        var name by rememberSaveable { mutableStateOf("") }
        val groups = state.profiles.map { it.group }.filter { it.isNotBlank() }.distinct()
        fun move(group: String) {
            actions.groupProfiles(selection.toSet(), group)
            selection.clear()
        }
        AlertDialog(
            onDismissRequest = { grouping = false },
            title = { Text(stringResource(R.string.move_to_group)) },
            text = {
                Column {
                    OutlinedTextField(
                        value = name,
                        singleLine = true,
                        onValueChange = {
                            if (it.length <= 128 && it.none(Char::isISOControl)) name = it
                        },
                        label = { Text(stringResource(R.string.group_name)) },
                    )
                    LazyColumn(Modifier.heightIn(max = 270.dp)) {
                        items(groups) { label ->
                            Text(
                                label,
                                Modifier.fillMaxWidth()
                                    .clickable(enabled = !state.busy) { move(label) }
                                    .padding(14.dp),
                            )
                        }
                        item {
                            TextButton(enabled = !state.busy, onClick = { move("") }) {
                                Text(stringResource(R.string.ungroup))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && !state.busy, onClick = { move(name) }) {
                    Text(stringResource(R.string.warped_move))
                }
            },
            dismissButton = {
                TextButton(onClick = { grouping = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
internal fun Modifier.dragTunnel(
    id: String,
    group: Set<String>,
    list: LazyListState,
    target: (String?) -> Unit,
    move: (String) -> Unit,
): Modifier {
    var shift by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    return this.zIndex(if (shift != 0f) 1f else 0f)
        .graphicsLayer { translationY = shift }
        .pointerInput(id, group) {
            var destination: String? = null
            fun reset() {
                destination = null
                target(null)
                shift = 0f
            }
            detectDragGesturesAfterLongPress(
                onDragCancel = ::reset,
                onDragEnd = {
                    destination?.takeUnless { it == id }?.let(move)
                    reset()
                },
            ) { change, delta ->
                change.consume()
                shift += delta.y
                val layout = list.layoutInfo
                val current =
                    layout.visibleItemsInfo.firstOrNull { it.key == id }
                        ?: return@detectDragGesturesAfterLongPress
                val center = current.offset + current.size / 2 + shift
                destination =
                    layout.visibleItemsInfo
                        .filter { it.key in group }
                        .minByOrNull { kotlin.math.abs(it.offset + it.size / 2 - center) }
                        ?.key as? String
                target(destination)
                val overscroll =
                    when {
                        center < layout.viewportStartOffset + 40.dp.toPx() ->
                            -delta.y.coerceAtMost(0f)
                        center > layout.viewportEndOffset - 40.dp.toPx() ->
                            -delta.y.coerceAtLeast(0f)
                        else -> 0f
                    }
                if (
                    overscroll != 0f &&
                        layout.visibleItemsInfo.size > 2 &&
                        kotlin.math.abs(shift) < layout.viewportSize.height / 2f
                ) {
                    scope.launch { shift += list.scrollBy(-overscroll) }
                }
            }
        }
}
