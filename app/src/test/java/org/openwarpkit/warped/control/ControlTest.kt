package org.openwarpkit.warped.control

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openwarpkit.warped.Approval
import org.openwarpkit.warped.PendingApproval
import org.openwarpkit.warped.R
import org.openwarpkit.warped.VpnStartup
import org.openwarpkit.warped.VpnStatus
import org.openwarpkit.warped.model.Appearance
import org.openwarpkit.warped.model.ExitLocation
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.WarpSettings
import org.openwarpkit.warped.model.WarpedState
import org.openwarpkit.warped.publish
import org.openwarpkit.warped.startupSettings
import org.openwarpkit.warped.storage.MemoryVault
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.storage.WarpRepository
import org.openwarpkit.warped.subscription.Subscription
import org.openwarpkit.warped.subscription.SubscriptionServer

class ControlTest {
    private val first = WarpProfile(name = "first")
    private val second = WarpProfile(name = "second")
    private val state = WarpedState(profiles = listOf(first, second))
    private val data = WarpData(profiles = state.profiles)

    @Test
    fun everyPhaseTransitionRefreshesTileAndWidgetWithoutUpdatingOnTraffic() {
        val status = MutableStateFlow(VpnStatus())
        val tile = mutableListOf<Phase>()
        val widget = mutableListOf<Phase>()
        fun report(next: VpnStatus) {
            status.publish(
                next,
                { tile.add(status.value.phase) },
                { widget.add(status.value.phase) },
            )
            assertEquals(next, status.value)
        }
        report(VpnStatus(first.id, Phase.STARTING))
        report(VpnStatus(first.id, Phase.CONNECTED))
        report(VpnStatus(first.id, Phase.CONNECTED, 15, 24, ExitLocation.Unavailable))
        report(VpnStatus(first.id, Phase.RECONNECTING))
        report(VpnStatus(second.id, Phase.RECONNECTING))
        report(VpnStatus(second.id, Phase.CONNECTED))
        report(VpnStatus(second.id, Phase.FAILED))
        report(VpnStatus(first.id, Phase.FAILED))
        report(VpnStatus())
        report(VpnStatus(second.id, Phase.STARTING))
        report(VpnStatus())
        assertEquals(widget.toMutableList().apply { add(3, Phase.RECONNECTING) }, tile)
        assertEquals(
            listOf(
                Phase.STARTING,
                Phase.CONNECTED,
                Phase.RECONNECTING,
                Phase.CONNECTED,
                Phase.FAILED,
                Phase.IDLE,
                Phase.STARTING,
                Phase.IDLE,
            ),
            widget,
        )
    }

    @Test
    fun tileUsesTheActiveProfileAndOnlyAvailableExitDetails() {
        val state = VpnStatus(second.id, Phase.CONNECTED)
        fun label(country: String?, colo: String?) =
            state.copy(exit = ExitLocation.Known("", country, colo)).tileStatus().label(data)

        assertEquals(TileLabel("second", "🇩🇪 · FRA"), label("DE", "FRA"))
        assertEquals(TileLabel("second", "🇩🇪"), label("DE", null))
        assertEquals(TileLabel("second", "FRA"), label(null, "FRA"))
        assertEquals(TileLabel("second"), label(null, null))
        assertEquals(
            TileLabel("second"),
            state.copy(exit = ExitLocation.Unavailable).tileStatus().label(data),
        )
        assertEquals(
            TileLabel("second"),
            state.copy(phase = Phase.STARTING).tileStatus().label(data),
        )
        val located = state.copy(exit = ExitLocation.Known("", "DE", "FRA"))
        val renamed = data.copy(profiles = listOf(second.copy(name = "WARP")))
        assertEquals(TileLabel("WARP", "🇩🇪 · FRA"), located.tileStatus().label(renamed))
        assertEquals(
            TileLabel("second"),
            located.copy(phase = Phase.RECONNECTING).tileStatus().label(data),
        )
        assertNull(located.tileStatus().label(null))
        assertNull(located.tileStatus().label(WarpData()))
        assertNull(located.copy(phase = Phase.FAILED).tileStatus().label(data))
        assertNull(located.copy(phase = Phase.IDLE).tileStatus().label(data))
    }

    @Test
    fun tileRefreshesWhenExitDetailsArriveWithoutRefreshingForTrafficOrIpChanges() {
        val connected = VpnStatus(first.id, Phase.CONNECTED)
        val status = MutableStateFlow(connected)
        val labels = mutableListOf<TileLabel?>()
        var widgets = 0
        fun report(next: VpnStatus) {
            status.publish(
                next,
                { labels.add(status.value.tileStatus().label(data)) },
                { widgets++ },
            )
        }
        val exit = ExitLocation.Known("", "DE")
        report(connected.copy(exit = exit))
        report(connected.copy(exit = exit.copy(colo = "FRA")))
        report(
            connected.copy(
                uploaded = 55,
                downloaded = 88,
                connectedSeconds = 11,
                exit = exit.copy(address = "192.0.2.1", colo = "FRA"),
            ),
        )
        report(connected.copy(exit = ExitLocation.Known("", "NL", "AMS")))
        report(connected.copy(id = second.id))
        assertEquals(
            listOf(
                TileLabel("first", "🇩🇪"),
                TileLabel("first", "🇩🇪 · FRA"),
                TileLabel("first", "🇳🇱 · AMS"),
                TileLabel("second"),
            ),
            labels,
        )
        assertEquals(0, widgets)
    }

    @Test
    fun widgetClickUsesLatestDefaultWithoutRefreshingForUnrelatedEdits() {
        val updates = WidgetUpdates()
        val changed =
            data.copy(settings = WarpSettings(defaultId = second.id, theme = Appearance.DARK))
        assertTrue(updates.changed(WarpData(), Phase.IDLE))
        assertFalse(updates.changed(WarpData(), Phase.IDLE))
        assertTrue(updates.changed(data, Phase.IDLE))
        assertFalse(updates.changed(changed, Phase.IDLE))
        assertEquals(QuickAction.Connect(second.id), quickAction(true, Phase.IDLE, changed))
        assertEquals(QuickAction.Open, quickAction(false, Phase.IDLE, changed))
        assertFalse(updates.changed(WarpData(), Phase.CONNECTED))
        assertEquals(QuickAction.Disconnect, quickAction(true, Phase.CONNECTED, WarpData()))
        assertFalse(updates.changed(WarpData(), Phase.IDLE))
        assertTrue(updates.changed(data, Phase.FAILED))
    }

    @Test
    fun widgetTracksAvailabilityOfThePinnedServerAcrossRefreshes() {
        val updates = WidgetUpdates()
        val server = SubscriptionServer("pin", "Node", "vless", "fixture")
        val source = Subscription(null, listOf(server), server.id, 1)
        val profile =
            first.copy(
                handshake = Handshake.SUBSCRIPTION,
                subscriptionId = source.id,
                serverId = server.id,
            )
        val saved = WarpData(profiles = listOf(profile), subscriptions = listOf(source))
        assertTrue(updates.changed(saved, Phase.IDLE))
        assertFalse(updates.changed(saved.put(source.copy(updatedAt = 2)), Phase.IDLE))
        assertTrue(updates.changed(saved.removeSource(source.id), Phase.IDLE))
        assertFalse(updates.changed(saved.put(source.copy(servers = emptyList())), Phase.IDLE))
        assertTrue(updates.changed(saved, Phase.IDLE))
    }

    @Test
    fun startupUsesChangesPublishedWhileCapabilitiesAreLoading() = runBlocking {
        val repo = WarpRepository(MemoryVault(data))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val loading = async {
            repo.startupSettings {
                entered.complete(Unit)
                release.await()
            }
        }
        withTimeout(5_000) { entered.await() }
        val updated = repo.change {
            it.copy(
                profiles = listOf(second),
                settings =
                    it.settings.copy(
                        defaultId = second.id,
                        refreshSubscriptions = true,
                        autoConnect = true,
                    ),
            )
        }
        release.complete(Unit)
        val restored = withTimeout(5_000) { loading.await() }
        assertEquals(updated.settings, restored)
        assertEquals(updated, repo.data.value)
    }

    @Test
    fun missingConsentWarnsOnceForProtectedSettingsWithoutStartingTheService() {
        for (settings in
            listOf(
                WarpSettings(autoConnect = true),
                WarpSettings(onBoot = true),
                WarpSettings(killSwitch = true),
            )) {
            val startup = VpnStartup()
            val error = MutableStateFlow<Int?>(null)
            val saved = settings.copy()
            startup.restore(settings, false, error, { false }) { error("unexpected start") }
            assertEquals(R.string.vpn_permission_required, error.value)
            error.value = null
            startup.restore(settings, false, error, { false }) { error("unexpected retry") }
            assertNull(error.value)
            assertEquals(saved, settings)
        }
    }

    @Test
    fun proxyAutomationCanStartWithoutVpnConsentAndSwitchingBackRequestsIt() {
        val proxy = WarpSettings(proxyMode = true)
        val automatic = proxy.copy(autoConnect = true)
        assertFalse(Approval.Settings(proxy, automatic).required)
        val vpn = automatic.copy(proxyMode = false)
        val request = Approval.Settings(automatic, vpn)
        assertTrue(request.required)
        assertEquals(vpn, request.applyTo(automatic))
        var restored = false
        VpnStartup().restore(automatic, false, MutableStateFlow(null), { error("VPN consent") }) {
            restored = true
        }
        assertTrue(restored)
    }

    @Test
    fun startupLeavesExistingErrorsAndInactiveConfigurationsAlone() {
        val previous = MutableStateFlow<Int?>(R.string.warped_load_failed)
        VpnStartup().restore(WarpSettings(killSwitch = true), false, previous, { false }) {
            error("unauthorized start")
        }
        assertEquals(R.string.warped_load_failed, previous.value)
        val error = MutableStateFlow<Int?>(null)
        val startup = VpnStartup()
        startup.restore(WarpSettings(), false, error, { error("unexpected check") }) {
            error("unexpected start")
        }
        assertNull(error.value)
        startup.restore(WarpSettings(onBoot = true), false, error, { true }) { error("boot only") }
        val enabled = WarpSettings(autoConnect = true)
        startup.restore(enabled, true, error, { true }) { error("already running") }
        var starts = 0
        startup.restore(enabled, false, error, { true }) { starts++ }
        assertEquals(1, starts)
        assertNull(error.value)
    }

    @Test
    fun firstConsentActionCannotBeReplacedOrReplayed() {
        val gate = PendingApproval()
        val connect = Approval.Connect(first.id)
        assertTrue(gate.begin(connect, state))
        assertFalse(gate.begin(Approval.Connect(second.id), state))
        assertSame(connect, gate.take())
        assertNull(gate.take())
        assertTrue(gate.begin(Approval.Connect(second.id), state))
        assertEquals(Approval.Connect(second.id), gate.take())
        assertNull(PendingApproval().take())
    }

    @Test
    fun loadingAndActiveRowsRejectConnectWhileFailedRowsCanRetry() {
        val gate = PendingApproval()
        val connect = Approval.Connect(first.id)
        assertFalse(gate.begin(connect, state.copy(busy = true)))
        assertFalse(gate.begin(Approval.Connect("missing"), state))
        for (phase in listOf(Phase.STARTING, Phase.CONNECTED, Phase.RECONNECTING)) {
            assertFalse(gate.begin(connect, state.copy(activeId = first.id, phase = phase)))
        }
        assertNull(gate.take())
        assertTrue(gate.begin(connect, state.copy(activeId = first.id, phase = Phase.FAILED)))
        assertEquals(connect, gate.take())
    }

    @Test
    fun settingsConsentAppliesOnlyRequestedFlagsAndKeepsConcurrentChanges() {
        val before = WarpSettings()
        val changed =
            before.copy(
                defaultId = second.id,
                onWifi = false,
                theme = Appearance.DARK,
                excludedApps = setOf("test.local"),
                refreshSubscriptions = true,
            )
        val gate = PendingApproval()
        for (change in
            listOf(
                before.copy(killSwitch = true),
                before.copy(autoConnect = true),
                before.copy(onBoot = true),
            )) {
            val request = Approval.Settings(before, change)
            assertTrue(request.required)
            assertFalse(gate.begin(request, state.copy(settings = changed)))
            assertTrue(gate.begin(request, state))
            val authorized = gate.take() as Approval.Settings
            val expected =
                changed.copy(
                    autoConnect = change.autoConnect,
                    killSwitch = change.killSwitch,
                    onBoot = change.onBoot,
                )
            assertEquals(expected, authorized.applyTo(changed))
            assertFalse(Approval.Settings(change, before).required)
        }
        assertFalse(Approval.Settings(before, changed).required)
    }

    @Test
    fun quickControlsRequireAuthorizationAndAllowStoppingWithoutAnyProfile() {
        for (phase in Phase.entries) {
            assertEquals(QuickAction.Open, quickAction(false, phase, data))
        }
        for (phase in listOf(Phase.IDLE, Phase.FAILED)) {
            assertEquals(QuickAction.Open, quickAction(true, phase, null))
            assertEquals(QuickAction.Open, quickAction(true, phase, WarpData()))
            assertEquals(QuickAction.Connect(first.id), quickAction(true, phase, data))
        }
        for (phase in listOf(Phase.STARTING, Phase.CONNECTED, Phase.RECONNECTING)) {
            assertEquals(QuickAction.Disconnect, quickAction(true, phase, null))
        }
    }

    @Test
    fun quickConnectCapturesValidatedSubscriptionProfileBeforeDefaultChanges() {
        val server = SubscriptionServer("selected", "Node", "vless", "fixture")
        val source = Subscription(null, listOf(server), server.id, 1)
        val viaServer =
            second.copy(
                handshake = Handshake.SUBSCRIPTION,
                subscriptionId = source.id,
                serverId = server.id,
            )
        val initial =
            WarpData(
                profiles = listOf(first, viaServer),
                subscriptions = listOf(source),
                settings = WarpSettings(defaultId = viaServer.id),
            )
        val issued = quickAction(true, Phase.IDLE, initial) as QuickAction.Connect
        val changed = initial.copy(settings = initial.settings.copy(defaultId = first.id))
        assertEquals(first.id, changed.defaultProfile?.id)
        assertEquals(viaServer.id, issued.profileId)
        assertEquals(QuickAction.Connect(first.id), quickAction(true, Phase.IDLE, changed))
    }

    @Test
    fun staleDefaultServerCannotFallbackThroughQuickControls() {
        val server = SubscriptionServer("chosen", "Node", "vless", "fixture")
        val source = Subscription(null, listOf(server), server.id, 1)
        val profile =
            second.copy(
                handshake = Handshake.SUBSCRIPTION,
                subscriptionId = source.id,
                serverId = server.id,
            )
        val saved =
            WarpData(
                profiles = listOf(first, profile),
                subscriptions = listOf(source),
                settings = WarpSettings(defaultId = profile.id),
            )
        val missing = saved.copy(subscriptions = emptyList())
        assertEquals(QuickAction.Connect(profile.id), quickAction(true, Phase.IDLE, saved))
        assertEquals(QuickAction.Open, quickAction(true, Phase.IDLE, missing))
        assertEquals(QuickAction.Disconnect, quickAction(true, Phase.CONNECTED, missing))
        val pending = PendingApproval()
        assertFalse(
            pending.begin(Approval.Connect(profile.id), state.copy(profiles = missing.profiles)),
        )
    }
}
