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
import org.openwarpkit.warped.model.Appearance
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.WarpSettings
import org.openwarpkit.warped.model.WarpedState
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
