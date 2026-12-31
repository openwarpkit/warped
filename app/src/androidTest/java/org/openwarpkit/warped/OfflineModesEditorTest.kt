package org.openwarpkit.warped

import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.model.Carrier
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.ManualSettings
import org.openwarpkit.warped.model.Noise
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.storage.WarpRepository

@RunWith(AndroidJUnit4::class)
class OfflineModesEditorTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    companion object {
        @BeforeClass
        @JvmStatic
        fun isolatedOnly() {
            assumeTrue(
                InstrumentationRegistry.getArguments().getString("warpedOfflineModes") == "true",
            )
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName == "org.openwarpkit.warped.debug")
            requireOfflineEmulator(context)
        }
    }

    private fun string(id: Int) = compose.activity.getString(id)

    private fun awaitNode(matcher: SemanticsMatcher) {
        compose.waitUntil(timeoutMillis = 20_000) {
            compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun show(matcher: SemanticsMatcher) {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(matcher)
        compose.onNode(matcher).performScrollTo()
    }

    private fun tap(matcher: SemanticsMatcher) {
        show(matcher)
        compose.onNode(matcher).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun choose(id: Int, value: String) {
        tap(hasText(string(id)))
        val option = hasText(value) and hasAnyAncestor(isDialog())
        awaitNode(option)
        compose.onNode(option).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun httpVersion(label: Int) {
        tap(hasText(string(R.string.protocol)))
        val choice = hasAnyAncestor(isDialog())
        awaitNode(hasText(string(R.string.warped_http3)) and choice)
        compose
            .onAllNodes(choice and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
            .assertCountEquals(2)
        for (item in listOf(R.string.warped_http3, R.string.warped_http2)) {
            compose.onNode(hasText(string(item)) and choice).assertIsDisplayed()
        }
        for (excluded in
            listOf("MASQUE HTTP/3", "MASQUE HTTP/2", "WireGuard", "Gool", "Gool Classic", "MiM")) {
            compose.onNode(hasText(excluded) and choice).assertDoesNotExist()
        }
        compose
            .onNode(hasText(string(label)) and choice)
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
        }
        show(hasText(string(label)))
    }

    private fun pickNewTunnel(option: Int, empty: Boolean) {
        val title = string(R.string.add_tunnel)
        val action = if (empty) hasText(title) else hasContentDescription(title)
        awaitNode(action and isEnabled())
        compose.onNode(action).performClick()
        val dialog = hasAnyAncestor(isDialog())
        awaitNode(hasText(string(R.string.warped_masque)) and dialog)
        compose.onNodeWithTag("tunnel_name").assertDoesNotExist()
        compose.onAllNodes(dialog and hasClickAction()).assertCountEquals(2)
        for (label in listOf(R.string.warped_masque, R.string.warped_amneziawg)) {
            compose.onNode(hasText(string(label)) and dialog).assertIsDisplayed()
        }
        compose.onNode(hasText(string(option)) and dialog).performClick()
        awaitNode(hasTestTag("tunnel_name"))
        compose.onNode(isDialog()).assertDoesNotExist()
    }

    private fun field(tag: String, expected: String) {
        show(hasTestTag(tag))
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        assertEquals(expected, node.config[SemanticsProperties.EditableText].text)
    }

    private fun replace(tag: String, value: String) {
        show(hasTestTag(tag))
        compose.onNodeWithTag(tag).performTextReplacement(value)
    }

    private fun open(name: String) {
        awaitNode(hasText(name))
        tap(hasText(name))
        awaitNode(hasTestTag("tunnel_name"))
    }

    private fun save() {
        compose
            .onNodeWithText(string(R.string.save))
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun assertSaveError(message: Int) {
        save()
        val matcher = hasText(string(message))
        awaitNode(matcher)
        compose.waitForIdle()
        show(matcher)
        compose.onNode(matcher).assertIsDisplayed()
    }

    private fun saveAndReopen(expected: WarpProfile) {
        save()
        awaitNode(hasText(string(R.string.tunnels)))
        val file = compose.activity.noBackupFilesDir
        val saved = runBlocking { WarpRepository(file).read() }
        assertEquals(expected, saved.profiles.single { it.id == expected.id })
        compose.activityRule.scenario.recreate()
        open(expected.name)
        when (expected.protocol) {
            Protocol.MASQUE_H3 -> show(hasText(string(R.string.warped_http3)))
            Protocol.MASQUE_H2 -> show(hasText(string(R.string.warped_http2)))
            else -> compose.onNodeWithText(string(R.string.protocol)).assertDoesNotExist()
        }
    }

    private fun isolated(data: WarpData = WarpData(), block: (WarpRepository) -> Unit) {
        val app = compose.activity.warped
        val repo = app.repository
        val saved = runBlocking { repo.read() }
        check(!saved.settings.autoConnect && !saved.settings.killSwitch && !app.serviceRunning)
        try {
            runBlocking { repo.change { data } }
            block(repo)
            assertFalse(app.serviceRunning)
            requireOfflineEmulator(app)
        } finally {
            runBlocking { repo.change { saved } }
        }
    }

    private fun edit(profile: WarpProfile, block: () -> Unit) =
        isolated(WarpData().save(profile)) {
            open(profile.name)
            block()
        }

    private fun ordinaryScreenCanBeCaptured() {
        compose.waitForIdle()
        val window = compose.activity.window
        val flags = compose.runOnIdle { window.attributes.flags }
        assertEquals(0, flags and WindowManager.LayoutParams.FLAG_SECURE)
        val screen = compose.onRoot().captureToImage()
        assertTrue(screen.width > 0 && screen.height > 0)
    }

    private fun legacy(mode: Protocol) =
        WarpProfile(
            name = "Existing",
            protocol = mode,
            endpoint = "192.0.2.10:443",
            innerEndpoint = "192.0.2.11:2408",
            nat64 = if (mode == Protocol.GOOL) "GB" else "",
            sni = if (mode == Protocol.GOOL_CLASSIC) "" else "edge.example.org",
            verifyCertificate = mode != Protocol.GOOL_CLASSIC,
        )

    @Test
    fun amneziaDomainAndGatewayButtonsChangeGeneratedProfile() = isolated { repo ->
        pickNewTunnel(R.string.warped_amneziawg, empty = true)
        field("tunnel_name", "WARP")
        show(hasText(string(R.string.warped_on)))
        tap(hasContentDescription(string(R.string.warped_change_i1)))
        tap(hasContentDescription(string(R.string.warped_generate_i1)))
        val input = hasTestTag("i1-domain")
        awaitNode(input)
        compose.onNode(input).performTextReplacement("https://example.org")
        compose.onNodeWithText(string(R.string.warped_generate)).assertIsNotEnabled()
        compose.onNode(input).performTextReplacement("example.org")
        compose.onNodeWithText(string(R.string.warped_generate)).performClick()
        compose.waitUntil(10000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        val endpoint = hasTestTag("endpoint")
        show(endpoint)
        val first =
            compose
                .onNode(endpoint)
                .fetchSemanticsNode()
                .config[SemanticsProperties.EditableText]
                .text
        tap(hasContentDescription(string(R.string.warped_change_endpoint)))
        save()
        awaitNode(hasContentDescription("WARP"))
        val saved = runBlocking { repo.read().profiles.single() }
        assertEquals(126, saved.manual.i1.length)
        assertTrue(saved.manual.i1.matches(Regex("<b 0xc[0-9a-f]0000000101[0-9a-f]{108}>")))
        assertEquals(7, saved.manual.jc)
        assertEquals(40, saved.manual.jmin)
        assertEquals(70, saved.manual.jmax)
        assertTrue(saved.endpoint.isNotBlank() && saved.endpoint != first)
        pickNewTunnel(R.string.warped_masque, empty = false)
        field("tunnel_name", "WARP 2")
    }

    @Test
    fun bothAddButtonsChooseTheTunnelFamilyAndSaveTheRightType() = isolated { repo ->
        awaitNode(hasText(string(R.string.no_tunnels_yet)))
        pickNewTunnel(R.string.warped_amneziawg, empty = true)
        compose.onNodeWithText(string(R.string.protocol)).assertDoesNotExist()
        compose.onNodeWithText(string(R.string.warped_handshake)).assertDoesNotExist()
        replace("tunnel_name", "A")
        save()
        awaitNode(hasContentDescription("A"))
        compose.onNodeWithText(string(R.string.warped_amneziawg)).assertIsDisplayed()
        val wg = runBlocking { repo.read().profiles.single() }
        assertEquals(Protocol.WIREGUARD, wg.protocol)
        assertTrue(wg.noise != Noise.OFF)

        open(wg.name)
        choose(R.string.warped_obfuscation, string(R.string.warped_off))
        save()
        awaitNode(hasContentDescription("A"))
        compose.onNodeWithText("WireGuard").assertIsDisplayed()
        compose.onNodeWithText(string(R.string.warped_amneziawg)).assertDoesNotExist()
        assertEquals(Noise.OFF, runBlocking { repo.read().profiles.single().noise })

        pickNewTunnel(R.string.warped_masque, empty = false)
        show(hasText(string(R.string.warped_http3)))
        show(hasText(string(R.string.warped_traffic_ip)))
        compose.onNodeWithText(string(R.string.warped_traffic_ip)).assertIsEnabled()
        replace("tunnel_name", "B")
        httpVersion(R.string.warped_http2)
        show(hasText(string(R.string.warped_carrier)))
        httpVersion(R.string.warped_http3)
        show(hasText(string(R.string.warped_handshake)))
        save()
        awaitNode(hasContentDescription("B"))
        assertEquals(Protocol.MASQUE_H3, runBlocking { repo.read().profiles.last().protocol })
        compose
            .onNode(hasText(string(R.string.warped_handshake_prefix), substring = true))
            .assertDoesNotExist()
        compose.onNodeWithText(string(R.string.warped_direct)).assertDoesNotExist()
    }

    @Test
    fun psiphonCarrierSavesAnExplicitRegionAndCanReturnToAutomatic() {
        val profile = WarpProfile(name = "A", handshake = Handshake.PSIPHON, region = "DE")
        edit(profile) {
            show(hasText(string(R.string.warped_traffic_ip)))
            compose.onNodeWithText(string(R.string.warped_traffic_ip)).assertIsEnabled()
            httpVersion(R.string.warped_http2)
            choose(R.string.warped_carrier, "Psiphon")
            tap(hasText(string(R.string.warped_country)))
            val country =
                java.util.Locale.UK.getDisplayCountry(
                    compose.activity.resources.configuration.locales[0],
                )
            val search = hasSetTextAction() and hasAnyAncestor(isDialog())
            awaitNode(search)
            compose.onNode(search).performTextReplacement(country)
            val option =
                hasText(country) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)
            awaitNode(option)
            compose.onNode(option).performClick()
            show(hasText(country))
            httpVersion(R.string.warped_http3)
            show(hasText(string(R.string.warped_handshake)))
            httpVersion(R.string.warped_http2)
            show(hasText(country))
            val h2 =
                profile.copy(
                    protocol = Protocol.MASQUE_H2,
                    handshake = Handshake.DIRECT,
                    carrier = Carrier.PSIPHON,
                    region = "GB",
                )
            saveAndReopen(h2)
            show(hasText(country))
            choose(R.string.warped_country, string(R.string.automatic))
            saveAndReopen(h2.copy(region = ""))
            show(hasText(string(R.string.automatic)))
        }
    }

    @Test
    fun sniRemainsEditableWithoutExposingSavedSecretsOrBlockingScreenshots() {
        val profile =
            WarpProfile(
                name = "TLS",
                team = "example",
                accessToken = "hidden-test-credential",
                sni = "edge.example.org",
                ech = true,
                verifyCertificate = true,
            )
        edit(profile) {
            field("SNI", profile.sni)
            for (id in
                listOf(
                    R.string.advanced,
                    R.string.warped_team,
                    R.string.warped_token,
                    R.string.warped_verify_certificate,
                )) {
                compose.onNodeWithText(string(id)).assertDoesNotExist()
            }
            compose
                .onNodeWithText(profile.accessToken, substring = true, useUnmergedTree = true)
                .assertDoesNotExist()
            ordinaryScreenCanBeCaptured()
            replace("SNI", "bad host")
            assertSaveError(R.string.config_error)
            replace("SNI", "updated.example.org")
            val saved = profile.copy(sni = "updated.example.org")
            saveAndReopen(saved)
            field("SNI", saved.sni)
            ordinaryScreenCanBeCaptured()
        }
    }

    @Test
    fun proxySecretOnlyPreventsScreenshotsWhileRevealed() {
        val profile =
            WarpProfile(
                name = "Local",
                handshake = Handshake.PROXY,
                proxyUrl = "socks5://fixture:demo@127.0.0.1:1080",
            )
        edit(profile) {
            val reveal = hasContentDescription(string(R.string.toggle_sensitive_data_visibility))
            show(reveal)
            ordinaryScreenCanBeCaptured()
            val window = compose.activity.window
            compose.onNode(reveal).assertIsEnabled().performClick()
            val revealedFlags = compose.runOnIdle { window.attributes.flags }
            assertTrue(revealedFlags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            compose.onNode(reveal).performClick()
            ordinaryScreenCanBeCaptured()
        }
    }

    @Test
    fun existingMimKeepsBothEndpointsAndRejectsConflicts() {
        val profile = legacy(Protocol.MIM)
        edit(profile) {
            compose.onNodeWithText(string(R.string.protocol)).assertDoesNotExist()
            field("endpoint", profile.endpoint)
            field("inner_endpoint", profile.innerEndpoint)
            replace("inner_endpoint", "300.0.2.10:443")
            assertSaveError(R.string.config_error)
            replace("inner_endpoint", "192.0.2.10:8443")
            assertSaveError(R.string.warped_distinct_servers)
            val updated = profile.copy(innerEndpoint = "192.0.2.12:443")
            replace("inner_endpoint", updated.innerEndpoint)
            saveAndReopen(updated)
            field("inner_endpoint", updated.innerEndpoint)
            field("SNI", updated.sni)
        }
    }

    @Test
    fun existingClassicManualFieldsSurviveEndpointEdits() {
        val classic =
            legacy(Protocol.GOOL_CLASSIC)
                .copy(
                    noise = Noise.MANUAL,
                    manual = ManualSettings(i3 = "<r 6>"),
                )
        edit(classic) {
            compose.onNodeWithText(string(R.string.protocol)).assertDoesNotExist()
            show(hasText(string(R.string.warped_on)))
            show(hasText("<r 6>"))
            val updated = classic.copy(endpoint = "192.0.2.8:2408")
            replace("endpoint", updated.endpoint)
            saveAndReopen(updated)
            show(hasText("<r 6>"))
            field("inner_endpoint", classic.innerEndpoint)
        }
    }

    @Test
    fun hiddenNat64SettingSurvivesLegacyGoolEdits() {
        val profile = legacy(Protocol.GOOL)
        edit(profile) {
            compose.onNodeWithText(string(R.string.protocol)).assertDoesNotExist()
            replace("inner_endpoint", "[2001:db8::1]:2408")
            assertSaveError(R.string.warped_nat64_ipv6)
            val updated = profile.copy(innerEndpoint = "192.0.2.14:2408")
            replace("inner_endpoint", updated.innerEndpoint)
            saveAndReopen(updated)
            field("inner_endpoint", updated.innerEndpoint)
            field("SNI", profile.sni)
            compose.onNodeWithTag("NAT64").assertDoesNotExist()
        }
    }
}
