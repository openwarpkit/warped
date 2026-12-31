package org.openwarpkit.warped

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.model.*
import org.openwarpkit.warped.ui.WarpedApp

@RunWith(AndroidJUnit4::class)
class OfflineDnsPickerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    companion object {
        @BeforeClass
        @JvmStatic
        fun offlineOnly() {
            assumeTrue(
                InstrumentationRegistry.getArguments().getString("warpedOfflinePicker") == "true",
            )
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName == "org.openwarpkit.warped.debug")
            requireOfflineEmulator(context)
        }
    }

    private class Session(val initial: WarpProfile) : WarpedActions {
        var profile by mutableStateOf(initial)
        var writes = 0

        override fun saveProfile(profile: WarpProfile) {
            this.profile = profile.checkedProfile()
            writes++
        }

        override fun clearError() = Unit

        private fun unexpected(): Nothing = error("Unexpected DNS editor command")

        override fun deleteProfile(id: String) = unexpected()

        override fun connect(id: String) = unexpected()

        override fun disconnect() = unexpected()

        override fun saveSettings(settings: WarpSettings) = unexpected()

        override fun importSubscription(input: String) = unexpected()

        override fun refreshSubscription(id: String) = unexpected()

        override fun deleteSubscription(id: String) = unexpected()

        override fun toggleFavorite(subscriptionId: String, serverId: String) = unexpected()

        override fun addPresetSubscription(url: String) = unexpected()

        override fun setPsiphonEntry(region: String, profileId: String?) = unexpected()

        override fun deleteProfiles(ids: Set<String>) = unexpected()

        override fun groupProfiles(ids: Set<String>, group: String) = unexpected()

        override fun moveProfile(id: String, targetId: String) = unexpected()

        override fun setSubscriptionEntry(subscriptionId: String, profileId: String?) = unexpected()

        override fun loadApps() = unexpected()

        override fun savePreset(name: String, manual: ManualSettings) = unexpected()

        override fun deletePreset(name: String) = unexpected()

        override fun scanQr() = unexpected()
    }

    private val selector = hasTestTag("dns-selector")
    private val custom = hasTestTag("dns-custom")
    private val menu = hasTestTag("dns-options")

    private fun screen(dns: String = "", scale: Float = 1f): Session {
        val session =
            Session(WarpProfile(name = "WARP", group = "", dns = dns, sni = "example.org"))
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, scale)) {
                WarpedApp(
                    WarpedState(
                        profiles = listOf(session.profile),
                        settings = WarpSettings(defaultId = session.profile.id),
                    ),
                    session,
                )
            }
        }
        await(hasText(session.initial.name))
        return session
    }

    private fun label(id: Int) = compose.activity.getString(id)

    private fun await(matcher: SemanticsMatcher) {
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tap(matcher: SemanticsMatcher) {
        await(matcher)
        compose.onNode(matcher).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun dnsOnly() {
        tap(hasText(label(R.string.dns_settings)))
        await(selector)
        compose.onNodeWithTag("tunnel_name").assertDoesNotExist()
        compose.onNodeWithText(label(R.string.save)).assertIsEnabled()
    }

    private fun choose(option: SemanticsMatcher) {
        compose.onNode(selector).performScrollTo().assertIsDisplayed().performTouchInput { click() }
        await(menu)
        val item = option and hasAnyAncestor(menu)
        await(item)
        compose.onNode(item).performScrollTo().assertIsDisplayed().performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(menu).fetchSemanticsNodes().isEmpty() }
    }

    private fun saveAndReturnToSettings() {
        tap(hasText(label(R.string.save)))
        await(hasContentDescription(label(R.string.settings)))
    }

    @Test
    fun dnsOnlyRetainsThePresetWithoutRewritingOtherProfileFields() {
        val session = screen()
        tap(hasContentDescription(label(R.string.settings)))
        dnsOnly()
        compose.onNode(selector).assert(hasText("1.1.1.1"))
        compose.onNode(custom).assertDoesNotExist()
        saveAndReturnToSettings()
        assertEquals(0, session.writes)
        dnsOnly()
        choose(hasText("8.8.8.8"))
        compose.onNode(custom).assertDoesNotExist()
        saveAndReturnToSettings()
        val google = DnsCatalog.providers.first { it.label == "8.8.8.8" }
        assertEquals(session.initial.copy(dns = google.value), session.profile)
        dnsOnly()
        compose.onNode(selector).assert(hasText("8.8.8.8"))
        saveAndReturnToSettings()
        assertEquals(1, session.writes)
    }

    @Test
    fun manualInputSurvivesPresetChangesAndInvalidInputCannotBeSaved() {
        val session = screen("192.0.2.9")
        tap(hasContentDescription(label(R.string.settings)))
        dnsOnly()
        compose.onNode(custom).assert(hasText("192.0.2.9"))
        val endpoint = "https://dns.example.org/custom"
        compose.onNode(custom).performTextReplacement(endpoint)
        choose(hasText("8.8.8.8"))
        compose.onNode(custom).assertDoesNotExist()
        choose(hasTestTag("dns-option-custom"))
        compose.onNode(custom).assert(hasText(endpoint))
        compose.onNode(custom).performTextClearance()
        tap(hasText(label(R.string.save)))
        await(hasText(label(R.string.warped_dns_invalid)))
        assertEquals(0, session.writes)
        compose.onNode(custom).performTextReplacement(endpoint)
        saveAndReturnToSettings()
        assertEquals(session.initial.copy(dns = endpoint), session.profile)
        dnsOnly()
        compose.onNode(custom).assert(hasText(endpoint))
        saveAndReturnToSettings()
        assertEquals(1, session.writes)
    }

    @Test
    fun largeFontInFullEditorStillAllowsScrollingToCustomAndSavingDoh() {
        val session = screen(scale = 1.55f)
        tap(hasText(session.initial.name))
        await(hasTestTag("tunnel_name"))
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(selector)
        choose(hasTestTag("dns-option-custom"))
        compose.onNode(custom).performScrollTo().assertIsDisplayed()
        choose(hasText("DoH · dns.google"))
        compose.onNode(custom).assertDoesNotExist()
        compose.onNode(selector).assert(hasText("DoH · dns.google"))
        tap(hasText(label(R.string.save)))
        await(hasContentDescription(label(R.string.settings)))
        assertEquals(session.initial.copy(dns = "https://dns.google/dns-query"), session.profile)
        assertEquals(1, session.writes)
    }
}
