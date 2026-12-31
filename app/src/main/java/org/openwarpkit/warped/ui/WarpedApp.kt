package org.openwarpkit.warped.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.WarpedActions
import org.openwarpkit.warped.model.WarpedState
import org.openwarpkit.warped.subscription.Subscription
import org.openwarpkit.warped.subscription.SubscriptionServer
import org.openwarpkit.warped.ui.common.animations.AnimatedFloatIcon
import org.openwarpkit.warped.update.UpdateBanner

private enum class Tab(
    @StringRes val label: Int,
    val icon: ImageVector,
    val selectedIcon: ImageVector,
) {
    TUNNELS(R.string.tunnels, Icons.Outlined.Home, Icons.Filled.Home),
    AUTO(R.string.auto_tunnel, Icons.Outlined.Bolt, Icons.Filled.Bolt),
    SUBSCRIPTIONS(R.string.warped_subscriptions, Icons.Outlined.Dns, Icons.Filled.Dns),
    SETTINGS(R.string.settings, Icons.Outlined.Settings, Icons.Filled.Settings),
    ABOUT(R.string.warped_about, Icons.Outlined.Info, Icons.Filled.Info),
}

internal class WarpedNavigation : ViewModel() {
    var editor by mutableStateOf<ProfileDraft?>(null)
    var choosingServer by mutableStateOf(false)
        private set

    var split by mutableStateOf<SplitDraft?>(null)
    var importing by mutableStateOf<SubscriptionDraft?>(null)
    private var scanKey: Any? = null

    fun startScan(): Boolean {
        val draft = importing ?: return false
        if (scanKey != null) return false
        scanKey = draft.scanKey
        return true
    }

    fun acceptsScan(): Boolean = scanKey != null && scanKey === importing?.scanKey

    fun finishScan(): SubscriptionDraft? {
        val draft = importing.takeIf { acceptsScan() }
        scanKey = null
        return draft
    }

    fun edit(
        profile: WarpProfile? = null,
        dns: Boolean = false,
        state: WarpedState? = null,
        initialProtocol: Protocol = Protocol.MASQUE_H3,
    ) {
        choosingServer = false
        editor =
            ProfileDraft(
                profile,
                dns,
                initialProtocol = initialProtocol,
                existing = state?.profiles.orEmpty(),
                manualAvailable = state?.manualAvailable == true,
            )
    }

    fun openProviders() {
        val draft = editor ?: return
        if (!draft.dnsOnly && !draft.pending && draft.profile.protocol.supportsHandoff)
            choosingServer = true
    }

    fun closeProviders() {
        choosingServer = false
    }

    fun selectServer(source: Subscription, server: SubscriptionServer) {
        if (choosingServer && editor?.selectServer(source, server) == true) closeProviders()
    }

    fun selectPsiphon(region: String) {
        val draft = editor ?: return
        if (!choosingServer || !region.isPsiphonRegion()) return
        draft.selectHandshake(Handshake.PSIPHON)
        draft.profile = draft.profile.copy(region = region, subscriptionId = null, serverId = null)
        closeProviders()
    }
}

@Composable
fun WarpedApp(state: WarpedState, actions: WarpedActions) {
    WarpedTheme(state.settings.theme) {
        val navigation = viewModel<WarpedNavigation>()
        val editor = navigation.editor
        val split = navigation.split
        val importing = navigation.importing
        val servers = viewModel<ServerResults>()
        val serverSource = servers.sourceId?.let { id -> state.subscriptions.find { it.id == id } }
        val root = editor == null && split == null && serverSource == null
        val editorState = if (editor != null) rememberSaveableStateHolder() else null
        LaunchedEffect(servers.sourceId, serverSource == null, state.busy) {
            if (servers.sourceId != null && serverSource == null && !state.busy) servers.close()
        }
        val snackbar = remember { SnackbarHostState() }
        val tabs = rememberSaveableStateHolder()
        var tab by rememberSaveable { mutableStateOf(Tab.TUNNELS) }
        val error = state.errorRes?.let { stringResource(it) }
        LaunchedEffect(error, importing) {
            if (error != null && importing == null) {
                snackbar.showSnackbar(error)
                actions.clearError()
            }
        }

        BackHandler(enabled = root && tab != Tab.TUNNELS && importing == null) {
            tab = Tab.TUNNELS
        }

        val showImport: () -> Unit = {
            actions.clearError()
            navigation.importing = SubscriptionDraft()
        }

        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (root) {
                    Column {
                        UpdateBanner()
                        WarpedNavigationBar(tab, state) { tab = it }
                    }
                }
            },
        ) { padding ->
            Box(
                modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
                    when {
                        serverSource != null -> {
                            ServerPicker(
                                source = serverSource,
                                selectedId =
                                    if (editor == null) null
                                    else
                                        editor.profile
                                            .takeIf {
                                                it.handshake == Handshake.SUBSCRIPTION &&
                                                    it.subscriptionId == serverSource.id
                                            }
                                            ?.serverId,
                                state = state,
                                results = servers,
                                choosing = editor != null,
                                onFavorite = { actions.toggleFavorite(serverSource.id, it) },
                            ) { server ->
                                if (editor != null) {
                                    navigation.selectServer(serverSource, server)
                                }
                                servers.close()
                            }
                        }
                        editor != null && navigation.choosingServer -> {
                            checkNotNull(editorState).SaveableStateProvider("providers") {
                                Subscriptions(
                                    state = state,
                                    actions = actions,
                                    onAdd = showImport,
                                    onServers = servers::open,
                                    selection =
                                        ProviderSelection(
                                            profile = editor.profile,
                                            onBack = navigation::closeProviders,
                                            onPsiphon = navigation::selectPsiphon,
                                        ),
                                )
                            }
                        }
                        editor != null -> {
                            checkNotNull(editorState).SaveableStateProvider("editor") {
                                ProfileEditor(
                                    draft = editor,
                                    state = state,
                                    actions = actions,
                                    onChooseServer = navigation::openProviders,
                                    onBack = { navigation.editor = null },
                                )
                            }
                        }
                        split != null -> {
                            SplitTunneling(
                                draft = split,
                                state = state,
                                actions = actions,
                                onChange = { navigation.split = it },
                                onBack = { navigation.split = null },
                            )
                        }
                        else -> {
                            tabs.SaveableStateProvider(tab.name) {
                                when (tab) {
                                    Tab.TUNNELS ->
                                        Tunnels(
                                            state,
                                            actions,
                                            onEdit = { navigation.edit(it) },
                                            onAdd = { protocol ->
                                                navigation.edit(
                                                    state = state,
                                                    initialProtocol = protocol,
                                                )
                                            },
                                        )
                                    Tab.AUTO -> Automation(state, actions)
                                    Tab.SUBSCRIPTIONS ->
                                        Subscriptions(state, actions, showImport, servers::open)
                                    Tab.ABOUT -> AboutScreen(snackbar)
                                    Tab.SETTINGS ->
                                        Settings(
                                            state,
                                            actions,
                                            onDns = { navigation.edit(it, dns = true) },
                                            onApps = {
                                                navigation.split = SplitDraft(state.settings)
                                                actions.loadApps()
                                            },
                                        )
                                }
                            }
                        }
                    }
                }
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }

        if (importing != null) {
            ImportSubscription(
                draft = importing,
                state = state,
                actions = actions,
                onClose = { navigation.importing = null },
                onImported = { source ->
                    navigation.importing = null
                    if (editor != null && navigation.choosingServer) {
                        servers.open(source.id, false)
                    }
                },
            )
        }
    }
}

@Composable
private fun WarpedNavigationBar(tab: Tab, state: WarpedState, onSelect: (Tab) -> Unit) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
        Tab.entries.forEach { item ->
            val selected = tab == item
            val active =
                when (item) {
                    Tab.TUNNELS -> state.phase == Phase.CONNECTED
                    Tab.AUTO -> state.settings.autoConnect
                    else -> false
                }
            NavigationBarItem(
                selected = selected,
                onClick = { onSelect(item) },
                icon = {
                    BadgedBox(
                        badge = {
                            if (active && !selected) {
                                Badge(containerColor = MaterialTheme.colorScheme.tertiary)
                            }
                        },
                    ) {
                        AnimatedFloatIcon(
                            inactiveIcon = item.icon,
                            activeIcon = item.selectedIcon,
                            isSelected = selected,
                            contentDescription = stringResource(item.label),
                            modifier = Modifier.size(24.dp),
                        )
                    }
                },
            )
        }
    }
}
