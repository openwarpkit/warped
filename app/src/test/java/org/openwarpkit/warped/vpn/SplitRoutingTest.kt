package org.openwarpkit.warped.vpn

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.SplitMode
import org.openwarpkit.warped.model.WarpSettings
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.ui.SplitDraft

class SplitRoutingTest {
    private val self = "example.vpn"

    private fun WarpSettings.plan() =
        WarpData(settings = this).route(Request.Default, Uplink(1, Transport.WIFI))

    private fun WarpSettings.tunPlan() = TunPlan("profile", listOf("192.0.2.1"), plan())

    @Test
    fun legacyExclusionsSkipUninstalledAppsAndExcludeTheServiceExactlyOnce() {
        val old =
            Json.decodeFromString<WarpSettings>(
                """{"excludedApps":["example.maps","example.removed","example.vpn"]}""",
            )
        for (killSwitch in listOf(false, true)) {
            val bypassed = mutableListOf<String>()
            old.copy(killSwitch = killSwitch).tunPlan().applyApplications(self) { app, include ->
                assertFalse(include)
                app != "example.removed" && bypassed.add(app)
            }
            assertEquals(listOf(self, "example.maps"), bypassed)
        }
    }

    @Test
    fun disabledSplitRequiresTheServiceExclusionAndIgnoresBothSavedLists() {
        val plan =
            WarpSettings(
                    splitMode = SplitMode.OFF,
                    excludedApps = setOf("example.maps"),
                    includedApps = setOf("example.browser"),
                )
                .tunPlan()
        val bypassed = mutableListOf<String>()
        plan.applyApplications(self) { app, include ->
            assertFalse(include)
            bypassed.add(app)
        }
        assertEquals(listOf(self), bypassed)
        assertThrows(IllegalStateException::class.java) {
            plan.applyApplications(self) { _, _ -> false }
        }
    }

    @Test
    fun onlySelectedRechecksEveryPackageAndCannotFallBackToAllApps() {
        val selected = mutableSetOf(self, "example.removed", "example.browser", "example.maps")
        val plan =
            WarpSettings(
                    splitMode = SplitMode.INCLUDE,
                    includedApps = selected,
                    excludedApps = setOf("example.other"),
                    killSwitch = true,
                )
                .tunPlan()
        selected.clear()
        val allowed = mutableListOf<String>()
        plan.applyApplications(self) { app, include ->
            assertTrue(include)
            assertNotEquals(self, app)
            app != "example.removed" && allowed.add(app)
        }
        assertEquals(listOf("example.browser", "example.maps"), allowed)
        val missing =
            assertThrows(TunnelFailure::class.java) {
                plan.applyApplications(self) { _, _ -> false }
            }
        assertEquals(R.string.warped_choose_app, missing.stringId)
    }

    @Test
    fun emptyOrSelfOnlySelectionNeverInstallsAnUnrestrictedInterface() {
        for (apps in listOf(emptySet(), setOf(self))) {
            val plan = WarpSettings(splitMode = SplitMode.INCLUDE, includedApps = apps).tunPlan()
            val error =
                assertThrows(TunnelFailure::class.java) {
                    plan.applyApplications(self) { _, _ -> throw AssertionError() }
                }
            assertEquals(R.string.warped_choose_app, error.stringId)
        }
    }

    @Test
    fun removalDuringStartupKeepsThePendingTunAndReinstallAllowsRetry() = runBlocking {
        val plan =
            WarpSettings(
                    splitMode = SplitMode.INCLUDE,
                    includedApps = setOf("example.browser"),
                    killSwitch = true,
                )
                .tunPlan()
        var installed = true
        var closes = 0
        val tun = TunInterface { current, _, _ ->
            current.applyApplications(self) { app, include ->
                include && app == "example.browser" && installed
            }
            TunRequest(null) { AutoCloseable { closes++ } }
        }
        tun.establish(plan)
        installed = false
        val failure = runCatching { tun.activate { throw AssertionError() } }.exceptionOrNull()
        assertEquals(R.string.warped_choose_app, (failure as TunnelFailure).stringId)
        tun.ensureBlocked()
        assertEquals(0, closes)
        installed = true
        tun.activate { assertEquals(1, closes) }
        tun.close()
        assertEquals(2, closes)
    }

    @Test
    fun newWifiNetworkHasTheSameApplicationMembership() {
        for (mode in SplitMode.entries) {
            val names = linkedSetOf("missing", "app.a", "app.b", self)
            val plan =
                WarpSettings(splitMode = mode, includedApps = names, excludedApps = names).tunPlan()
            fun policy(renewed: Boolean): List<Pair<String, Boolean>> = buildList {
                plan.applyApplications(self, renewed) { app, include ->
                    app != "missing" && add(app to include)
                }
            }
            val normal = policy(false)
            val renewed = policy(true)
            assertEquals(normal + normal.first(), renewed)
            assertEquals(normal.toSet(), renewed.toSet())
            assertTrue(renewed.all { it.second == (mode == SplitMode.INCLUDE) })
        }
    }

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
