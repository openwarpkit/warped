package org.openwarpkit.warped.vpn

import org.junit.Assert.*
import org.junit.Test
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
