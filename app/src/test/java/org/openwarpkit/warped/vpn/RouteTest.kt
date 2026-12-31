package org.openwarpkit.warped.vpn

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.SplitMode
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.WarpSettings
import org.openwarpkit.warped.storage.WarpData

class RouteTest {
    private val default = WarpProfile(name = "A")
    private val alternate = WarpProfile(name = "B")
    private val wifi = Uplink(10, Transport.WIFI)
    private val mobile = Uplink(11, Transport.MOBILE)
    private val settings =
        WarpSettings(true, onMobile = false, defaultId = default.id, killSwitch = true)
    private val data = WarpData(listOf(default, alternate), settings = settings)

    @Test
    fun displayEditsKeepTheActiveSessionWhileRouteChangesRestartIt() {
        val request = Request.Manual(default.id, wifi.id)
        val original = data.route(request, wifi)
        val renamed = data.save(default.copy(name = "Renamed"))
        val moved = renamed.groupProfiles(setOf(default.id), "Office")
        assertEquals("Renamed", moved.route(request, wifi).profile?.name)
        assertEquals("Office", moved.route(request, wifi).profile?.group)
        assertEquals(original.connectionKey(), renamed.route(request, wifi).connectionKey())
        assertEquals(original.connectionKey(), moved.route(request, wifi).connectionKey())
        assertNotEquals(original.connectionKey(), data.route(request, mobile).connectionKey())
        assertNotEquals(
            original.connectionKey(),
            data.save(default.copy(dns = "1.1.1.1")).route(request, wifi).connectionKey(),
        )
        assertNotEquals(
            original.connectionKey(),
            data.route(Request.Manual(alternate.id, wifi.id), wifi).connectionKey(),
        )
    }

    @Test
    fun entryNamesAndGroupsDoNotChangeTheActiveRoute() {
        val request = Request.Manual(default.id, wifi.id)
        val initial = data.save(default.copy(entryProfileId = alternate.id))
        val before = initial.route(request, wifi)
        assertTrue(before.entries.valid)
        assertEquals(alternate.id, before.entries.permanentId)
        val moved = initial.save(alternate.copy(name = "Entry", group = "Office"))
        assertEquals(before.connectionKey(), moved.route(request, wifi).connectionKey())
        val edited = moved.save(alternate.copy(dns = "1.1.1.1"))
        assertNotEquals(before.connectionKey(), edited.route(request, wifi).connectionKey())
    }

    @Test
    fun proxySettingsAreOptInAndIgnoreVpnAppFilters() {
        val old = Json.decodeFromString<WarpSettings>("{}")
        assertFalse(old.proxyMode)
        assertEquals(1080, old.proxyPort)
        val proxy =
            old.copy(
                proxyMode = true,
                proxyPort = 10808,
                splitMode = SplitMode.INCLUDE,
                includedApps = setOf("browser"),
            )
        val route = data.copy(settings = proxy).route(Request.Default, wifi)
        assertEquals(10808, route.proxyPort)
        assertNull(route.includedApps)
        assertTrue(route.excludedApps.isEmpty())
        assertFalse(route.blockOutside)
        assertNull(data.route(Request.Default, wifi).proxyPort)
        assertThrows(IllegalArgumentException::class.java) { proxy.copy(killSwitch = true) }
        assertThrows(IllegalArgumentException::class.java) { proxy.copy(proxyPort = 1023) }
        assertThrows(IllegalArgumentException::class.java) { proxy.copy(proxyPort = 65536) }
    }

    @Test
    fun wifiAccessOpensOnlyAfterAndroidUnblocksTheSameNetwork() = runBlocking {
        val tracker = UplinkTracker()
        tracker.update(wifi, true, true)
        tracker.setBlocked(wifi.id, true)
        val waiter = async(start = CoroutineStart.UNDISPATCHED) { tracker.awaitAccess(wifi) }
        tracker.update(wifi, false, true)
        tracker.setBlocked(wifi.id + 1, false)
        yield()
        assertTrue(tracker.isBlocked(wifi))
        assertFalse(waiter.isCompleted)
        tracker.setBlocked(wifi.id, false)
        withTimeout(2_000) { waiter.await() }
        assertFalse(tracker.isBlocked(wifi))
        tracker.awaitAccess(wifi)
    }

    @Test
    fun losingBlockedWifiDoesNotResumeAStaleSession() = runBlocking {
        val tracker = UplinkTracker()
        tracker.update(wifi, true, true)
        tracker.setBlocked(wifi.id, true)
        val old = async(start = CoroutineStart.UNDISPATCHED) { tracker.awaitAccess(wifi) }
        val replacement = wifi.copy(id = wifi.id + 2)
        tracker.update(replacement, true, true)
        tracker.remove(wifi.id)
        tracker.setBlocked(wifi.id, false)
        tracker.awaitAccess(replacement)
        yield()
        assertFalse(old.isCompleted)
        old.cancelAndJoin()
        assertTrue(old.isCancelled)
        assertFalse(tracker.isBlocked(replacement))
    }

    @Test
    fun legacyNetworkSelectionKeepsAccessPerWifiHandle() = runBlocking {
        val other = wifi.copy(id = wifi.id + 3)
        val tracker = UplinkTracker()
        tracker.update(wifi, true, false)
        tracker.setBlocked(wifi.id, true)
        tracker.update(other, true, false)
        tracker.awaitAccess(other)
        assertEquals(wifi, tracker.prefer(wifi.id))
        assertTrue(tracker.isBlocked(wifi))
        tracker.remove(wifi.id)
        tracker.update(wifi, true, false)
        assertFalse(tracker.isBlocked(wifi))
    }

    @Test
    fun bootBeforeWifiKeepsTheRequestUntilARealUplinkArrives() {
        val tracker = UplinkTracker()
        val boot = data.copy(settings = settings.copy(onBoot = true, autoConnect = false))
        val awaiting = tracker.remove(0)
        assertEquals(Transport.NONE, awaiting.type)
        assertEquals(default, boot.route(Request.Boot, awaiting).profile)
        val connected = tracker.update(wifi, validated = true, selected = true)
        assertEquals(wifi, boot.route(Request.Boot, connected).uplink)
        assertEquals(default, boot.route(Request.Boot, connected).profile)
    }

    @Test
    fun replacementDoesNotResurrectStaleNetworkHandles() {
        val tracker = UplinkTracker()
        tracker.update(wifi, validated = true, selected = true)
        assertEquals(mobile, tracker.update(mobile, validated = true, selected = true))
        assertEquals(mobile, tracker.remove(wifi.id))
        assertEquals(Transport.NONE, tracker.remove(mobile.id).type)
    }

    @Test
    fun olderAndroidKeepsTheDefaultAndFallsBackToAnotherActiveNetwork() {
        val tracker = UplinkTracker()
        tracker.prefer(mobile.id)
        tracker.update(mobile, validated = true, selected = false)
        assertEquals(mobile, tracker.update(wifi, validated = true, selected = false))
        assertEquals(wifi, tracker.remove(mobile.id))
        assertEquals(Transport.NONE, tracker.remove(wifi.id).type)
    }

    @Test
    fun autoRespectsNetworksAndKeepsLockdownIndependently() {
        assertEquals(default, data.route(Request.Auto, wifi).profile)
        val route = data.route(Request.Auto, mobile)
        assertNull(route.profile)
        assertTrue(route.monitor)
        assertTrue(route.blockOutside)
    }

    @Test
    fun manualConnectionAndPauseLastUntilANetworkChange() {
        val choice = Request.Manual(alternate.id, mobile.id)
        assertEquals(alternate, data.route(choice, mobile).profile)
        assertEquals(default, data.route(choice, wifi).profile)
        val pause = Request.Pause(wifi.id)
        assertNull(data.route(pause, wifi).profile)
        assertEquals(default, data.route(pause, wifi.copy(id = 101)).profile)
    }

    @Test
    fun quickControlsUseTheSameNetworkRulesAsAnExplicitDefaultProfile() {
        val quick = Request.Manual(null, wifi.id)
        val explicit = Request.Manual(default.id, wifi.id)
        for (link in listOf(wifi, mobile, wifi.copy(id = 12))) {
            assertEquals(data.route(explicit, link), data.route(quick, link))
        }
        assertEquals(default, data.route(quick, wifi).profile)
        assertNull(data.route(quick, mobile).profile)
        assertEquals(default, data.route(Request.Default, mobile).profile)
    }

    @Test
    fun quickLaunchOverridesDisabledTransportOnlyOnTheCurrentNetwork() {
        val quick = Request.Manual(null, mobile.id)
        assertEquals(default, data.route(quick, mobile).profile)
        assertNull(data.route(quick, mobile.copy(id = 15)).profile)
        assertEquals(default, data.route(quick, wifi).profile)
        assertNull(data.route(Request.Manual("removed", mobile.id), mobile).profile)
        assertNull(WarpData().route(quick, mobile).profile)
    }

    @Test
    fun manualProfileRemainsPinnedWhenAnotherProfileBecomesTheDefault() {
        val pinned = Request.Manual(default.id, wifi.id)
        val changed = data.copy(settings = settings.copy(defaultId = alternate.id))
        assertEquals(default, changed.route(pinned, wifi).profile)
        assertEquals(alternate, changed.route(Request.Default, wifi).profile)
        assertNull(changed.removeProfile(default.id).route(pinned, wifi).profile)
    }

    @Test
    fun missingServerRequiresSelectionEvenWhileOffline() {
        val lost =
            default.copy(
                handshake = Handshake.SUBSCRIPTION,
                subscriptionId = "source",
                serverId = "gone",
            )
        val request = Request.Manual(default.id, 0)
        val disconnected = Uplink(0, Transport.NONE)
        assertTrue(WarpData(listOf(lost)).route(request, disconnected).missingServer)
        assertFalse(data.route(request, disconnected).missingServer)
        assertFalse(data.route(Request.Pause(0), disconnected).missingServer)
    }

    @Test
    fun pendingDnsIsNeverTheLocalAddressOrAConfiguredResolver() {
        for (servers in
            listOf(emptyList(), listOf("192.0.2.1", "192.0.2.3", "192.0.2.4", "192.0.2.5"))) {
            val pending = TunBridge.pendingDns(servers)
            assertFalse(pending in servers)
            assertNotEquals("192.0.2.2", pending)
            assertTrue(pending.startsWith("192.0.2."))
        }
    }

    @Test
    fun duplicateConnectInFlightKeepsTheAttemptAndUpdatesTheServiceStartId() {
        for (id in listOf(null, alternate.id)) {
            val request = Request.Manual(id, wifi.id)
            var current = VpnStart(request, 1)
            for (phase in listOf(Phase.STARTING, Phase.CONNECTED, Phase.RECONNECTING)) {
                val nextId = current.startId + 1
                current = current.next(request, nextId, phase)
                assertEquals(1, current.attempt)
                assertEquals(nextId, current.startId)
            }
        }
    }

    @Test
    fun retryPauseOrNetworkAndProfileChangesAlwaysStartNewAttempts() {
        val request = Request.Manual(default.id, wifi.id)
        val current = VpnStart(request, 1)
        for (phase in listOf(Phase.FAILED, Phase.IDLE)) {
            assertEquals(2, current.next(request, 2, phase).attempt)
        }
        for (other in
            listOf(
                request.copy(network = mobile.id),
                request.copy(profileId = alternate.id),
                Request.Pause(wifi.id),
                Request.Auto,
                Request.Boot,
                Request.Default,
            )) {
            assertEquals(VpnStart(other, 2), current.next(other, 2, Phase.CONNECTED))
        }
    }

    @Test
    fun coldRestorePreservesAnExplicitPauseOnlyForTheOriginalNetwork() {
        val pause = PreviousStart(9, 12, wifi.id, paused = true)
        val restored =
            checkNotNull(pause.resolve(Request.Auto, 9, 1, redelivery = false, restore = true))
        assertEquals(Request.Pause(wifi.id), restored)
        val paused = data.route(restored, wifi)
        assertNull(paused.profile)
        assertTrue(paused.blockOutside && paused.monitor)
        assertNull(data.route(restored, mobile).profile)
        assertEquals(default, data.route(restored, wifi.copy(id = 25)).profile)
        assertEquals(
            restored,
            pause.resolve(Request.Boot, 9, 2, redelivery = false, restore = false),
        )
    }

    @Test
    fun explicitActionsAndNewBootsAreNotVetoedByAnOldPause() {
        val pause = PreviousStart(9, 12, wifi.id, paused = true)
        for (request in
            listOf(Request.Default, Request.Manual(default.id, wifi.id), Request.Auto)) {
            assertEquals(
                request,
                pause.resolve(request, 9, 13, redelivery = false, restore = false),
            )
        }
        assertEquals(
            Request.Boot,
            pause.resolve(Request.Boot, 10, 1, redelivery = false, restore = false),
        )
        assertEquals(
            Request.Auto,
            pause.resolve(Request.Auto, 10, 1, redelivery = false, restore = true),
        )
    }

    @Test
    fun androidRedeliveryCannotResurrectAStartSupersededByStopOrRevocation() {
        val request = Request.Manual(default.id, wifi.id)
        val pause = PreviousStart(9, 12, wifi.id, paused = true)
        assertNull(pause.resolve(request, 9, 11, redelivery = true, restore = false))
        assertNull(pause.resolve(request, 10, 12, redelivery = true, restore = false))
        val revoked = PreviousStart(-1, 0, null, paused = false)
        assertNull(revoked.resolve(request, 9, 12, redelivery = true, restore = false))
        val replay =
            pause.resolve(Request.Pause(mobile.id), 9, 12, redelivery = true, restore = false)
        assertEquals(Request.Pause(wifi.id), replay)
    }

    @Test
    fun redeliveryUsesOriginalUplinkAndRechecksCurrentAutoRules() {
        val last = PreviousStart(9, 17, wifi.id, paused = false)
        val request = Request.Manual(alternate.id, mobile.id)
        val replay = checkNotNull(last.resolve(request, 9, 17, redelivery = true, restore = false))
        assertEquals(alternate, data.route(replay, wifi).profile)
        assertNull(data.route(replay, mobile).profile)
        assertEquals(default, data.route(replay, wifi.copy(id = 42)).profile)
    }

    @Test
    fun disconnectedTunnelCannotResumeByItselfOnBoot() {
        assertNull(data.route(Request.Boot, wifi).profile)
        assertEquals(
            default,
            data.copy(settings = settings.copy(onBoot = true)).route(Request.Boot, wifi).profile,
        )
        val saved = data.copy(settings = settings.copy(autoConnect = false, onBoot = false))
        val boot = saved.route(Request.Boot, wifi)
        assertNull(boot.profile)
        assertTrue(boot.blockOutside)
        assertEquals(alternate, saved.route(Request.Manual(alternate.id, mobile.id), wifi).profile)
        assertNull(saved.route(Request.Manual("missing", wifi.id), wifi).profile)
    }
}
