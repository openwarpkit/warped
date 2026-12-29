package org.openwarpkit.warped.vpn

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.openwarpkit.warped.model.SplitMode
import org.openwarpkit.warped.model.WarpSettings
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.ui.SplitDraft

class SplitRoutingTest {
    private fun WarpSettings.plan() =
        WarpData(settings = this).route(Request.Default, Uplink(1, Transport.WIFI))

    @Test
    fun oldSettingsKeepTheirExactRoutes() {
        val old = Json.decodeFromString<WarpSettings>("""{"excludedApps":["example.maps"]}""")
        assertEquals(SplitMode.BYPASS, old.splitMode)
        assertEquals(setOf("example.maps"), old.plan().excludedApps)
        assertNull(old.plan().includedApps)
        assertEquals(SplitMode.OFF, Json.decodeFromString<WarpSettings>("{}").splitMode)
        assertEquals(
            SplitMode.OFF,
            Json.decodeFromString<WarpSettings>("""{"excludedApps":[]}""").splitMode,
        )
    }

    @Test
    fun modesKeepSeparateListsAndApplyOnlyOneEvenWithLockdown() {
        val settings = WarpSettings(killSwitch = true, excludedApps = setOf("example.maps"))
        val only =
            SplitDraft(settings).copy(mode = SplitMode.INCLUDE).toggle("example.browser", true)
        val saved = only.applyTo(settings)
        assertEquals(setOf("example.browser"), saved.plan().includedApps)
        assertTrue(saved.plan().excludedApps.isEmpty())
        assertTrue(saved.plan().blockOutside)
        val off = only.copy(mode = SplitMode.OFF).applyTo(settings)
        val restored = Json.decodeFromString<WarpSettings>(Json.encodeToString(off))
        assertEquals(SplitMode.OFF, restored.splitMode)
        assertNull(restored.plan().includedApps)
        assertTrue(restored.plan().excludedApps.isEmpty())
        val bypass = SplitDraft(restored).copy(mode = SplitMode.BYPASS)
        assertEquals(setOf("example.maps"), bypass.selected)
        assertEquals(only, bypass.copy(mode = SplitMode.INCLUDE))
        assertNull(bypass.applyTo(settings).plan().includedApps)
        assertEquals(
            emptySet<String>(),
            only.toggle("example.browser", false).applyTo(settings).plan().includedApps,
        )
    }
}
