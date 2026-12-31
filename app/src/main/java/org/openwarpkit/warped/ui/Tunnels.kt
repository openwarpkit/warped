package org.openwarpkit.warped.ui

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.Carrier
import org.openwarpkit.warped.model.ExitLocation
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.Noise
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.WarpedActions
import org.openwarpkit.warped.model.WarpedState
import org.openwarpkit.warped.ui.common.EmptyStateHeader

internal val Protocol.label: String
    get() =
        when (this) {
            Protocol.MASQUE_H3 -> "MASQUE HTTP/3"
            Protocol.MASQUE_H2 -> "MASQUE HTTP/2"
            Protocol.WIREGUARD -> "WireGuard"
            Protocol.GOOL -> "Gool"
            Protocol.GOOL_CLASSIC -> "Gool Classic"
            Protocol.MIM -> "MiM"
        }

internal fun WarpProfile.protocolLabel(amnezia: String): String =
    if (protocol == Protocol.WIREGUARD && noise != Noise.OFF) amnezia else protocol.label

@Composable
private fun AddTunnelDialog(
    enabled: Boolean,
    onDismiss: () -> Unit,
    onAdd: (Protocol) -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 12.dp)) {
                Text(
                    text = stringResource(R.string.add_tunnel),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier =
                        Modifier.padding(horizontal = 20.dp, vertical = 12.dp).semantics {
                            heading()
                        },
                )
                RowContent(
                    title = stringResource(R.string.warped_masque),
                    icon = Icons.Outlined.Cloud,
                    modifier =
                        Modifier.clickable(enabled = enabled, role = Role.Button) {
                            onAdd(Protocol.MASQUE_H3)
                        },
                ) {}
                RowContent(
                    title = stringResource(R.string.warped_amneziawg),
                    icon = Icons.Outlined.Shield,
                    modifier =
                        Modifier.clickable(enabled = enabled, role = Role.Button) {
                            onAdd(Protocol.WIREGUARD)
                        },
                ) {}
            }
        }
    }
}

@Composable
internal fun ColumnScope.Tunnels(
    state: WarpedState,
    actions: WarpedActions,
    onEdit: (WarpProfile) -> Unit,
    onAdd: (Protocol) -> Unit,
) {
    var searching by rememberSaveable { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf(false) }
    val openAdd = { adding = true }
    val selection = remember { mutableStateListOf<String>() }
    val list = rememberLazyListState()
    var destination by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.profiles) {
        selection.retainAll(state.profiles.map { it.id }.toSet())
    }
    val amnezia = stringResource(R.string.warped_amneziawg)
    var query by rememberSaveable { mutableStateOf("") }
    var collapsed by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val search = query.trim()
    val groups =
        remember(state.profiles, search, amnezia) {
            state.profiles
                .filter {
                    it.name.contains(search, ignoreCase = true) ||
                        it.group.contains(search, ignoreCase = true) ||
                        it.protocolLabel(amnezia).contains(search, ignoreCase = true)
                }
                .groupBy { it.group }
        }

    BackHandler(enabled = searching) {
        searching = false
        query = ""
    }
    if (adding) {
        AddTunnelDialog(enabled = !state.busy, onDismiss = { adding = false }) {
            adding = false
            onAdd(it)
        }
    }

    if (selection.isNotEmpty()) {
        SelectionBar(selection, groups.values.flatten().map { it.id }, state, actions)
    } else
        Header(R.string.tunnels) {
            if (state.profiles.isNotEmpty()) {
                IconButton(
                    onClick = {
                        query = ""
                        searching = !searching
                    },
                ) {
                    if (searching) Icon(Icons.Outlined.Close, stringResource(R.string.clear))
                    else Icon(Icons.Outlined.Search, stringResource(R.string.search))
                }
                IconButton(onClick = openAdd, enabled = !state.busy) {
                    Icon(Icons.Outlined.Add, stringResource(R.string.add_tunnel))
                }
            }
        }

    if (state.profiles.isEmpty()) {
        if (state.busy) return
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            EmptyStateHeader(
                icon = painterResource(R.drawable.warped_logo),
                branded = true,
                title = stringResource(R.string.no_tunnels_yet),
            )
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = openAdd,
                enabled = !state.busy,
                colors = ButtonDefaults.filledTonalButtonColors(),
            ) {
                Icon(Icons.Outlined.Add, null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.add_tunnel))
            }
        }
        return
    }
    if (searching) {
        val requester = remember { FocusRequester() }
        SearchField(query, Modifier.padding(horizontal = 20.dp).focusRequester(requester)) {
            query = it
        }
        LaunchedEffect(Unit) { requester.requestFocus() }
    }
    LazyColumn(Modifier.fillMaxWidth().weight(1f).imePadding(), state = list) {
        if (groups.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.no_tunnels_match),
                    modifier = Modifier.padding(20.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        groups.keys
            .sortedBy { it.isNotBlank() }
            .forEach { group ->
                val profiles = groups.getValue(group)
                val open = group !in collapsed || search.isNotEmpty()
                if (group.isNotBlank()) {
                    item(key = "group:$group") {
                        FolderRow(
                            name = group,
                            count = profiles.size,
                            active =
                                state.phase.isRunning && profiles.any { it.id == state.activeId },
                            open = open,
                            onToggle =
                                if (search.isEmpty()) {
                                    {
                                        collapsed =
                                            if (open) collapsed + group else collapsed - group
                                    }
                                } else null,
                        )
                    }
                }
                if (open) {
                    val members = profiles.map { it.id }.toSet()
                    items(profiles, key = { it.id }) { profile ->
                        val selected = profile.id in selection
                        val draggable = selected && selection.size == 1 && !state.busy
                        val drag =
                            if (draggable)
                                Modifier.dragTunnel(
                                    profile.id,
                                    members,
                                    list,
                                    { destination = it },
                                ) {
                                    actions.moveProfile(profile.id, it)
                                }
                            else Modifier
                        TunnelRow(
                            modifier = Modifier.animateItem().then(drag),
                            selecting = selection.isNotEmpty(),
                            selected = selected,
                            dragging = draggable,
                            destination = destination == profile.id,
                            onHold = { if (!selected) selection.add(profile.id) },
                            profile = profile,
                            protocol = profile.protocolLabel(amnezia),
                            control = profile.control(state),
                            isDefault = profile.id == state.settings.defaultId,
                            downloaded = state.downloaded,
                            uploaded = state.uploaded,
                            exit = state.exit,
                            seconds = state.connectedSeconds,
                            handshake = profile.handshakeLabel(state),
                            onEdit = {
                                when {
                                    selection.isEmpty() -> onEdit(profile)
                                    selected -> selection.remove(profile.id)
                                    else -> selection.add(profile.id)
                                }
                            },
                            onToggle = { connect ->
                                if (connect) actions.connect(profile.id) else actions.disconnect()
                            },
                        )
                    }
                }
            }
    }
}

@Composable
private fun FolderRow(
    name: String,
    count: Int,
    active: Boolean,
    open: Boolean,
    onToggle: (() -> Unit)?,
) {
    val label = stringResource(if (open) R.string.collapse_group else R.string.expand_group)
    RowContent(
        title = name,
        subtitle =
            if (!open && active) stringResource(R.string.group_active_count, 1)
            else pluralStringResource(R.plurals.group_tunnel_count, count, count),
        icon = Icons.Outlined.Folder,
        modifier =
            if (onToggle == null) Modifier
            else Modifier.clickable(role = Role.Button, onClickLabel = label, onClick = onToggle),
    ) {
        if (onToggle != null) {
            Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
        }
    }
}

internal fun WarpProfile.handshakeServerLabel(state: WarpedState): String? {
    val source = state.subscriptions.firstOrNull { it.id == subscriptionId } ?: return null
    val server = source.servers.firstOrNull { it.id == serverId }?.publicName() ?: return null
    return server
}

internal val WarpProfile.psiphonCountry: String?
    get() =
        when {
            protocol.supportsHandoff && handshake == Handshake.PSIPHON -> region
            protocol == Protocol.MASQUE_H2 && carrier == Carrier.PSIPHON -> region
            else -> null
        }?.takeIf { it.isNotBlank() }

@Composable
private fun WarpProfile.handshakeLabel(state: WarpedState): String? {
    if (protocol == Protocol.MASQUE_H2) {
        return when (carrier) {
            Carrier.DIRECT -> null
            Carrier.PSIPHON -> "Psiphon"
            Carrier.TOR -> "Tor"
        }
    }
    if (!protocol.supportsHandoff) return null
    val method =
        when (handshake) {
            Handshake.DIRECT -> return null
            Handshake.PSIPHON -> "Psiphon"
            Handshake.PROXY -> stringResource(R.string.proxy)
            Handshake.SUBSCRIPTION -> handshakeServerLabel(state) ?: return null
        }
    return stringResource(R.string.warped_handshake_prefix) + " " + method
}

@Composable
private fun TunnelRow(
    modifier: Modifier,
    selecting: Boolean,
    selected: Boolean,
    dragging: Boolean,
    destination: Boolean,
    onHold: () -> Unit,
    profile: WarpProfile,
    protocol: String,
    control: TunnelControl,
    isDefault: Boolean,
    downloaded: Long,
    uploaded: Long,
    exit: ExitLocation?,
    seconds: Long,
    handshake: String?,
    onEdit: () -> Unit,
    onToggle: (Boolean) -> Unit,
) {
    val phase = control.phase
    val checked = control.checked
    val connecting = phase == Phase.STARTING || phase == Phase.RECONNECTING
    val colors = MaterialTheme.colorScheme
    val status =
        stringResource(
            when (control.issue) {
                TunnelIssue.MISSING_SERVER -> R.string.warped_select_server
                TunnelIssue.MANUAL_UNAVAILABLE -> R.string.warped_manual_unavailable
                null ->
                    when (phase) {
                        Phase.IDLE -> R.string.tunnel_state_disconnected
                        Phase.STARTING -> R.string.tunnel_state_establishing_connection
                        Phase.CONNECTED -> R.string.tunnel_state_connected
                        Phase.RECONNECTING -> R.string.warped_reconnecting
                        Phase.FAILED -> R.string.warped_failed
                    }
            },
        )
    val dot =
        when {
            phase == Phase.CONNECTED -> colors.tertiary
            phase == Phase.FAILED || control.issue != null -> colors.error
            else -> colors.outline
        }
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .background(
                    when {
                        selected -> colors.secondaryContainer
                        destination -> colors.primary.copy(alpha = 0.22f)
                        checked -> colors.primary.copy(alpha = 0.07f)
                        else -> Color.Transparent
                    },
                )
                .padding(end = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier =
                Modifier.weight(1f)
                    .combinedClickable(
                        role = Role.Button,
                        onClickLabel =
                            if (selecting) null else stringResource(R.string.edit_tunnel),
                        onLongClick = if (dragging) null else onHold,
                        onClick = onEdit,
                    )
                    .heightIn(min = 76.dp)
                    .padding(
                        start = if (profile.group.isEmpty()) 20.dp else 48.dp,
                        end = 12.dp,
                        top = 12.dp,
                        bottom = 12.dp,
                    ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                if (dragging) {
                    Icon(Icons.Outlined.DragHandle, stringResource(R.string.warped_move))
                } else if (selecting) {
                    Checkbox(checked = selected, onCheckedChange = null)
                } else if (connecting) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Box(Modifier.size(10.dp).background(dot, CircleShape))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = profile.name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isDefault) {
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            Icons.Filled.Star,
                            contentDescription = stringResource(R.string.primary_tunnel),
                            tint = colors.surfaceTint,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                Text(
                    text = protocol,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
                if (handshake != null) {
                    HandshakeValue(
                        text = handshake,
                        country = profile.psiphonCountry,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (phase != Phase.IDLE || control.issue != null) {
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (connecting) colors.primary else dot,
                    )
                }
                if (phase == Phase.CONNECTED) {
                    val context = LocalContext.current
                    ExitDetails(exit)
                    Text(
                        stringResource(
                            R.string.notification_transfer_format,
                            Formatter.formatShortFileSize(context, downloaded),
                            Formatter.formatShortFileSize(context, uploaded),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        stringResource(R.string.warped_duration) +
                            " " +
                            "%02d:%02d:%02d"
                                .format(
                                    java.util.Locale.ROOT,
                                    seconds / 3600,
                                    seconds / 60 % 60,
                                    seconds % 60,
                                ),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
        if (selecting) return@Row
        VerticalDivider(Modifier.height(32.dp))
        Spacer(Modifier.width(16.dp))
        WarpedSwitch(
            checked = checked,
            enabled = control.enabled,
            onCheckedChange = onToggle,
            modifier =
                Modifier.semantics {
                    contentDescription = profile.name
                    stateDescription = status
                },
        )
    }
}
