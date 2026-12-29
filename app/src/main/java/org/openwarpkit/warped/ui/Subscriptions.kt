package org.openwarpkit.warped.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import java.net.URI
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.ImportedSource
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.WarpedActions
import org.openwarpkit.warped.model.WarpedState
import org.openwarpkit.warped.subscription.Subscription
import org.openwarpkit.warped.subscription.SubscriptionServer
import org.openwarpkit.warped.ui.common.EmptyStateHeader
import org.openwarpkit.warped.ui.common.banner.InfoNotice
import org.openwarpkit.warped.ui.common.functions.rememberClipboardHelper

internal fun SubscriptionServer.publicName(): String {
    if (name.none { it == '@' || it == '?' || it == '=' } && "://" !in name) return name
    return runCatching { URI(link).host }.getOrNull() ?: protocol.uppercase()
}

internal fun Subscription.publicName(): String =
    url?.let { runCatching { URI(it).host }.getOrNull() }
        ?: servers.firstOrNull()?.publicName().orEmpty()

internal class SubscriptionDraft {
    val input = TextFieldState()
    val scanKey = Any()
    private var awaiting by mutableStateOf(false)
    private var previous by mutableStateOf<ImportedSource?>(null)

    fun begin(lastImported: ImportedSource?) {
        previous = lastImported
        awaiting = true
    }

    fun result(state: WarpedState): Subscription? {
        val completed = state.lastImported ?: return null
        if (!awaiting || completed == previous) return null
        return state.subscriptions.firstOrNull { it.id == completed.id }
    }
}

@Composable
internal fun ColumnScope.Subscriptions(
    state: WarpedState,
    actions: WarpedActions,
    onAdd: () -> Unit,
    onServers: (String, Boolean) -> Unit,
) {
    Header(R.string.warped_subscriptions) {
        if (state.subscriptions.isNotEmpty()) {
            IconButton(enabled = !state.busy, onClick = onAdd) {
                Icon(Icons.Outlined.Add, stringResource(R.string.warped_add_subscription))
            }
        }
    }
    if (state.subscriptions.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
        ) {
            EmptyStateHeader(
                icon = rememberVectorPainter(Icons.Outlined.Dns),
                title = stringResource(R.string.warped_no_servers),
                message = stringResource(R.string.warped_handshake_only),
            )
            Button(
                onClick = onAdd,
                enabled = !state.busy,
                colors = ButtonDefaults.filledTonalButtonColors(),
            ) {
                Text(stringResource(R.string.warped_add_subscription))
            }
        }
        return
    }
    LazyColumn(Modifier.weight(1f).imePadding()) {
        item {
            InfoNotice(title = stringResource(R.string.warped_handshake_only))
            if (state.subscriptions.any { it.url != null }) {
                ToggleRow(
                    title = R.string.warped_refresh_automatically,
                    value = state.settings.refreshSubscriptions,
                    enabled = !state.busy,
                ) {
                    actions.saveSettings(state.settings.copy(refreshSubscriptions = it))
                }
            }
        }
        items(state.subscriptions, key = { it.id }) { source ->
            SourceRow(source, state, actions, onServers)
        }
    }
}

@Composable
private fun SourceRow(
    source: Subscription,
    state: WarpedState,
    actions: WarpedActions,
    onServers: (String, Boolean) -> Unit,
) {
    val busy = state.busy
    var deleting by rememberSaveable { mutableStateOf(false) }
    val name = remember(source) { source.publicName() }
    val updated =
        remember(source.updatedAt) {
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                .format(Date(source.updatedAt))
        }
    val direct = source.servers.singleOrNull()?.takeIf { source.url == null }
    val server =
        direct?.protocol?.uppercase()
            ?: source.selected?.publicName()
            ?: stringResource(R.string.warped_select_server)
    val title =
        if (direct != null) name
        else stringResource(R.string.group_with_count, name, source.servers.size)
    Row(
        modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier =
                Modifier.weight(1f)
                    .clickable(
                        enabled = !busy,
                        role = Role.Button,
                        onClickLabel = stringResource(R.string.warped_server),
                    ) {
                        onServers(source.id, false)
                    }
                    .padding(start = 20.dp, top = 20.dp, bottom = 20.dp, end = 8.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                server,
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                updated,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        IconButton(
            enabled =
                !busy &&
                    source.servers.isNotEmpty() &&
                    state.phase != Phase.STARTING &&
                    state.phase != Phase.RECONNECTING,
            onClick = {
                onServers(source.id, true)
            },
        ) {
            Icon(
                Icons.Outlined.Speed,
                stringResource(
                    if (direct == null) R.string.warped_test_servers
                    else R.string.warped_test_server,
                ),
            )
        }
        if (source.url != null) {
            IconButton(enabled = !busy, onClick = { actions.refreshSubscription(source.id) }) {
                Icon(Icons.Outlined.Refresh, stringResource(R.string.warped_refresh))
            }
        }
        IconButton(enabled = !busy, onClick = { deleting = true }) {
            Icon(Icons.Outlined.DeleteOutline, stringResource(R.string.warped_delete_subscription))
        }
    }
    if (deleting) {
        ConfirmAction(
            title = R.string.warped_delete_subscription,
            action = R.string.delete,
            message = title,
            onDismiss = { deleting = false },
        ) {
            deleting = false
            actions.deleteSubscription(source.id)
        }
    }
}

@Composable
internal fun ImportSubscription(
    draft: SubscriptionDraft,
    state: WarpedState,
    actions: WarpedActions,
    onClose: () -> Unit,
    onImported: (Subscription) -> Unit,
) {
    val clipboard = rememberClipboardHelper()
    val dismiss: () -> Unit = {
        actions.clearError()
        onClose()
    }
    val imported = draft.result(state)
    LaunchedEffect(imported) { imported?.let(onImported) }
    LaunchedEffect(state.errorRes) {
        if (state.errorRes != null) {
            snapshotFlow { draft.input.text }.drop(1).first()
            actions.clearError()
        }
    }
    fun begin() {
        actions.clearError()
        draft.begin(state.lastImported)
    }
    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.warped_add_subscription)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.warped_handshake_only))
                SensitiveField(
                    label = R.string.warped_source,
                    modifier = Modifier.testTag("warped_source"),
                    input = draft.input,
                    enabled = !state.busy,
                    error = state.errorRes,
                )
                TextButton(
                    enabled = !state.busy,
                    onClick = {
                        clipboard.paste { text ->
                            if (!text.isNullOrBlank()) {
                                actions.clearError()
                                draft.input.setTextAndPlaceCursorAtEnd(text.trim())
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.add_from_clipboard))
                }
                TextButton(
                    enabled = !state.busy,
                    onClick = actions::scanQr,
                ) {
                    Text(stringResource(R.string.add_from_qr))
                }
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = !state.busy && draft.input.text.isNotBlank(),
                onClick = {
                    begin()
                    actions.importSubscription(draft.input.text.toString().trim())
                },
            ) {
                Text(stringResource(R.string.add))
            }
        },
    )
}
