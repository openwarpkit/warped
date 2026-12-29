package org.openwarpkit.warped

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.openwarpkit.warped.storage.WarpRepository
import org.openwarpkit.warped.ui.label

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

    private fun protocol(mode: Protocol) = choose(R.string.protocol, mode.label)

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
        show(hasText(expected.protocol.label))
    }

    private fun edit(profile: WarpProfile, block: () -> Unit) {
        val app = compose.activity.warped
        val repo = app.repository
        val saved = runBlocking { repo.read() }
        check(!saved.settings.autoConnect && !saved.settings.killSwitch && !app.serviceRunning)
        try {
            runBlocking { repo.change { it.save(profile) } }
            open(profile.name)
            block()
            assertFalse(app.serviceRunning)
            requireOfflineEmulator(app)
        } finally {
            runBlocking { repo.change { it.removeProfile(profile.id) } }
        }
    }

    private fun gool() =
        WarpProfile(
            name = "Gool ${UUID.randomUUID().toString().take(8)}",
            protocol = Protocol.GOOL,
            endpoint = "192.0.2.10:443",
            innerEndpoint = "192.0.2.11:2408",
            nat64 = "off",
            handshake = Handshake.PSIPHON,
            region = "DE",
            sni = "edge.example.org",
            verifyCertificate = true,
        )

    @Test
    fun psiphonCarrierSavesAnExplicitRegionAndCanReturnToAutomatic() {
        val profile = gool()
        edit(profile) {
            protocol(Protocol.MASQUE_H2)
            choose(R.string.warped_carrier, "Psiphon")
            field("region", "")
            replace("region", "gb")
            field("region", "GB")
            protocol(Protocol.MASQUE_H3)
            field("region", "DE")
            protocol(Protocol.MASQUE_H2)
            field("region", "GB")
            val h2 =
                WarpProfile(
                    id = profile.id,
                    name = profile.name,
                    protocol = Protocol.MASQUE_H2,
                    carrier = Carrier.PSIPHON,
                    region = "GB",
                )
            saveAndReopen(h2)
            field("region", "GB")
            replace("region", "")
            saveAndReopen(h2.copy(region = ""))
            field("region", "")
        }
    }

    @Test
    fun goolToMimPreservesHandoffAndShowsConflictBeforeSaving() {
        val profile = gool()
        edit(profile) {
            protocol(Protocol.MASQUE_H2)
            choose(R.string.warped_carrier, "Tor")
            protocol(Protocol.GOOL)
            field("region", "DE")
            field("inner_endpoint", profile.innerEndpoint)
            protocol(Protocol.MIM)
            field("endpoint", profile.endpoint)
            field("inner_endpoint", "")
            replace("inner_endpoint", "300.0.2.10:443")
            assertSaveError(R.string.config_error)
            replace("inner_endpoint", "192.0.2.10:8443")
            assertSaveError(R.string.warped_distinct_servers)
            replace("inner_endpoint", "192.0.2.12:443")
            val mim =
                profile.copy(protocol = Protocol.MIM, nat64 = "", innerEndpoint = "192.0.2.12:443")
            saveAndReopen(mim)
            field("region", "DE")
            field("inner_endpoint", mim.innerEndpoint)
            field("SNI", mim.sni)
        }
    }

    @Test
    fun classicManualAndHttp2CarrierSurviveTemporarySwitches() {
        val classic =
            WarpProfile(
                name = "Classic ${UUID.randomUUID().toString().take(8)}",
                protocol = Protocol.GOOL_CLASSIC,
                noise = Noise.MANUAL,
                manual = ManualSettings(i3 = "<r 6>"),
                endpoint = "192.0.2.6:2408",
                innerEndpoint = "192.0.2.7:2408",
            )
        edit(classic) {
            protocol(Protocol.MASQUE_H2)
            choose(R.string.warped_carrier, "Tor")
            choose(R.string.warped_obfuscation, "light")
            replace("endpoint", "192.0.2.11:8443")
            protocol(Protocol.GOOL_CLASSIC)
            show(hasText(string(R.string.warped_manual)))
            show(hasText("<r 6>"))
            field("inner_endpoint", classic.innerEndpoint)
            protocol(Protocol.MASQUE_H2)
            val h2 =
                classic.copy(
                    protocol = Protocol.MASQUE_H2,
                    noise = Noise.LIGHT,
                    manual = ManualSettings(),
                    endpoint = "192.0.2.11:8443",
                    innerEndpoint = "",
                    carrier = Carrier.TOR,
                )
            saveAndReopen(h2)
            show(hasText("Tor"))
            field("endpoint", h2.endpoint)
        }
    }

    @Test
    fun unknownNat64CountryExpandsAdvancedAndCanBeCorrected() {
        val profile = gool()
        edit(profile) {
            replace("NAT64", "ZZ")
            tap(hasText(string(R.string.advanced)))
            assertSaveError(R.string.warped_invalid_nat64)
            replace("NAT64", "GB")
            saveAndReopen(profile.copy(nat64 = "GB"))
            field("NAT64", "GB")
        }
    }

    @Test
    fun explicitNat64AndIpv6InnerPeerRequireAnExplicitCorrection() {
        val profile = gool().copy(nat64 = "GB")
        edit(profile) {
            val ipv6 = "[2001:db8::1]:2408"
            replace("inner_endpoint", ipv6)
            assertSaveError(R.string.warped_nat64_ipv6)
            replace("NAT64", "off")
            saveAndReopen(profile.copy(nat64 = "off", innerEndpoint = ipv6))
            field("NAT64", "off")
            field("inner_endpoint", ipv6)
        }
    }
}
