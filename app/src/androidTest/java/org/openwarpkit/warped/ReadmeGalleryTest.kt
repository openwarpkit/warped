package org.openwarpkit.warped

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.WindowManager
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.control.ConnectionCode
import org.openwarpkit.warped.model.*
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.subscription.ShareLink
import org.openwarpkit.warped.subscription.Subscription
import org.openwarpkit.warped.ui.ServerResults
import org.openwarpkit.warped.ui.SplitDraft
import org.openwarpkit.warped.ui.WarpedNavigation

@RunWith(AndroidJUnit4::class)
class ReadmeGalleryTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    companion object {
        private const val GALLERY_PACKAGE = "org.openwarpkit.warped.gallery"

        private fun requireIsolatedGallery(context: Context) {
            check(context.packageName == GALLERY_PACKAGE)
            for (permission in
                listOf(Manifest.permission.INTERNET, Manifest.permission.QUERY_ALL_PACKAGES)) {
                check(context.checkSelfPermission(permission) == PackageManager.PERMISSION_DENIED)
            }
            check(!context.getSystemService(KeyguardManager::class.java).isDeviceLocked)
        }

        @JvmStatic
        @BeforeClass
        fun requireLab() {
            assumeTrue(
                InstrumentationRegistry.getArguments().getString("gallery") in
                    setOf("dark", "light"),
            )
            val target = InstrumentationRegistry.getInstrumentation().targetContext
            if (InstrumentationRegistry.getArguments().getString("warpedGalleryApp") == "true") {
                requireIsolatedGallery(target)
                return
            }
            check(target.packageName == "org.openwarpkit.warped.debug")
            WifiOnlyEmulator.requireOffline()
            requireOfflineEmulator(target)
        }
    }

    private fun label(key: Int) = compose.activity.getString(key)

    private fun waitFor(matcher: SemanticsMatcher) {
        compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun select(matcher: SemanticsMatcher) {
        waitFor(matcher)
        compose.onNode(matcher).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun capture(name: String, dialog: Boolean = false) {
        compose.waitForIdle()
        SystemClock.sleep(480)
        val activity = compose.activity
        check(!activity.warped.serviceRunning)
        if (activity.packageName == GALLERY_PACKAGE) requireIsolatedGallery(activity)
        val content =
            if (dialog) compose.onNode(isDialog())
            else {
                compose.onNode(isDialog()).assertDoesNotExist()
                check(compose.runOnIdle { activity.hasWindowFocus() })
                compose.onRoot()
            }
        val bitmap = content.captureToImage().asAndroidBitmap()
        File(compose.activity.cacheDir, "gallery-$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    private fun gallery(theme: Appearance): WarpData {
        val names =
            listOf(
                "Stockholm",
                "Riga",
                "Istanbul",
                "Helsinki",
                "Oslo",
                "London",
                "Amsterdam",
                "Frankfurt",
                "Paris",
                "Zürich",
            )
        val servers = names.mapIndexed { index, name ->
            val link =
                "vless://11111111-2222-4333-a444-555555555555@edge.example.org:${4400+index}?security=tls&type=tcp#$name"
            checkNotNull(ShareLink.parse(link))
        }
        val now = System.currentTimeMillis()
        val primary = Subscription("https://example.org", servers, servers.first().id, now)
        val first =
            WarpProfile(
                name = "WARP",
                handshake = Handshake.SUBSCRIPTION,
                subscriptionId = primary.id,
                serverId = servers.first().id,
            )
        val amnezia =
            WarpProfile(
                name = "WARP · " + label(R.string.warped_amneziawg),
                protocol = Protocol.WIREGUARD,
                noise = Noise.MANUAL,
                manual =
                    ManualSettings(
                        jc = 6,
                        jmin = 48,
                        jmax = 190,
                        i1 = "<r 16>",
                        i2 = "<r 24>",
                        i3 = "<r 32>",
                        i4 = "<r 48>",
                        i5 = "<r 64>",
                    ),
            )
        check(amnezia.manual.toNoise().isValid())
        return WarpData(settings = WarpSettings(theme = theme, psiphonRegions = setOf("DE")))
            .put(primary)
            .put(Subscription("https://example.net", servers.drop(4), servers[6].id, now))
            .put(Subscription("https://example.com", servers.take(4), servers[2].id, now))
            .save(first)
            .save(amnezia)
            .save(
                WarpProfile(name = "WARP · Psiphon", handshake = Handshake.PSIPHON, region = "DE"),
            )
            .save(WarpProfile(name = "WARP · " + label(R.string.warped_direct)))
            .save(
                WarpProfile(
                    name = "WARP · Tor",
                    protocol = Protocol.MASQUE_H2,
                    carrier = Carrier.TOR,
                ),
            )
            .save(
                WarpProfile(
                    name = "WARP · WireGuard",
                    protocol = Protocol.WIREGUARD,
                    noise = Noise.OFF,
                ),
            )
    }

    private fun captureType() {
        select(hasContentDescription(label(R.string.add_tunnel)))
        val dialog = hasAnyAncestor(isDialog())
        waitFor(hasText(label(R.string.warped_masque)) and dialog)
        compose.onNode(hasText(label(R.string.warped_amneziawg)) and dialog).assertIsDisplayed()
        capture("type", dialog = true)
        select(hasText(label(R.string.warped_masque)) and dialog)
        waitFor(hasTestTag("tunnel_name"))
        select(hasContentDescription(label(R.string.back)))
        waitFor(hasContentDescription(label(R.string.add_tunnel)))
    }

    private fun captureProviders(source: Subscription) {
        val activity = compose.activity
        val back = hasContentDescription(label(R.string.back))
        select(hasTestTag("handshake-choice"))
        select(hasText(label(R.string.warped_choose_server)) and hasAnyAncestor(isDialog()))
        waitFor(hasTestTag("provider-page"))
        val item = hasTestTag("provider-${source.id}")
        waitFor(item)
        compose.onNodeWithTag("psiphon-DE").assertIsDisplayed()
        capture("providers")
        compose.runOnIdle {
            val results = ViewModelProvider(activity)[ServerResults::class.java].forSource(source)
            source.servers.forEachIndexed { i, server ->
                results[server.id] = listOf(58, 65, 112, null, 90, 138, 77, 82, null, 112)[i]
            }
        }
        select(item)
        waitFor(hasTestTag("server-page"))
        capture("servers")
        select(back)
        waitFor(hasTestTag("provider-page"))
        select(back)
        waitFor(hasTestTag("handshake-choice"))
        select(back)
        waitFor(hasContentDescription(label(R.string.tunnels)))
    }

    private fun captureLog(profile: WarpProfile) {
        val app = compose.activity.warped
        check(app.log.events.value.isEmpty())
        app.report(VpnStatus(profile.id, Phase.STARTING))
        app.log.add(app.status.value.phase.name, profile.protocol)
        if (app.packageName != GALLERY_PACKAGE) {
            requireOfflineEmulator(app)
            app.log.add(ConnectionCode.NETWORK_MISSING.name, profile.protocol)
        }
        app.report(VpnStatus())
        app.log.add(ConnectionCode.STOPPED.name, profile.protocol)
        val log = hasTestTag("connection-log")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(log)
        select(log)
        waitFor(hasContentDescription(label(R.string.warped_log_copy)))
        waitFor(hasText(ConnectionCode.STARTING.name))
        compose.onNodeWithText(ConnectionCode.CONNECTED.name).assertDoesNotExist()
        capture("log")
        select(hasContentDescription(label(R.string.back)))
        waitFor(hasText(label(R.string.splt_tunneling)))
    }

    private fun captureSplit(settings: WarpSettings) {
        val activity = compose.activity
        if (activity.packageName == GALLERY_PACKAGE) {
            requireIsolatedGallery(activity)
            compose.runOnIdle {
                val models = ViewModelProvider(activity)
                check(models[WarpedViewModel::class.java].state.value.apps.isEmpty())
                models[WarpedNavigation::class.java].split = SplitDraft(settings)
            }
            waitFor(hasText(label(R.string.warped_split_off)))
            compose.onNodeWithText(label(R.string.warped_split_off)).assertIsSelected()
            compose.onAllNodesWithTag("app-icon", useUnmergedTree = true).assertCountEquals(0)
        } else {
            select(hasText(label(R.string.splt_tunneling)))
            select(hasText(label(R.string.warped_split_on)))
            compose.waitUntil(15_000) {
                compose
                    .onAllNodesWithTag("app-icon", useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .size >= 5
            }
            compose.onAllNodes(isToggleable()).onFirst().performClick()
        }
        capture("split")
    }

    @Test
    fun captureScreens() {
        val args = InstrumentationRegistry.getArguments()
        val theme = if (args.getString("gallery") == "dark") Appearance.DARK else Appearance.LIGHT
        val activity = compose.activity
        check(activity.resources.configuration.locales[0].language == args.getString("language"))
        val app = activity.warped
        val repo = app.repository
        val saved = runBlocking { repo.read() }
        check(saved.profiles.isEmpty() && saved.subscriptions.isEmpty() && saved.presets.isEmpty())
        check(!saved.settings.autoConnect && !saved.settings.onBoot && !saved.settings.killSwitch)
        check(
            !app.serviceRunning &&
                app.status.value == VpnStatus() &&
                app.log.events.value.isEmpty(),
        )
        val fixture = gallery(theme)
        val first = fixture.profiles.first()
        val primary = fixture.subscriptions.first()
        val awake = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        val wasAwake = compose.runOnIdle { activity.window.attributes.flags and awake != 0 }
        try {
            if (!wasAwake) compose.runOnIdle { activity.window.addFlags(awake) }
            runBlocking { repo.change { fixture } }
            val active = hasText("Stockholm", substring = true)
            waitFor(active)
            app.report(
                VpnStatus(
                    first.id,
                    Phase.CONNECTED,
                    81037,
                    7854231,
                    ExitLocation.Known("203.0.113.24", "SE", "ARN"),
                    connectedSeconds = 283,
                ),
            )
            compose.waitUntil(12_000) {
                listOf("exit-flag", "handshake-flag").all {
                    compose
                        .onAllNodesWithTag(it, useUnmergedTree = true)
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
            }
            capture("tunnels")
            app.report(VpnStatus())
            captureType()
            select(active)
            waitFor(hasTestTag("tunnel_name"))
            capture("editor")
            captureProviders(primary)
            select(hasContentDescription(label(R.string.warped_subscriptions)))
            waitFor(hasTestTag("provider-${primary.id}"))
            capture("subscriptions")
            select(hasContentDescription(label(R.string.settings)))
            waitFor(hasText(label(R.string.splt_tunneling)))
            capture("settings")
            captureLog(first)
            captureSplit(fixture.settings)
        } finally {
            app.report(VpnStatus())
            app.log.clear()
            try {
                runBlocking { repo.change { saved } }
            } finally {
                if (!wasAwake) compose.runOnIdle { activity.window.clearFlags(awake) }
            }
        }
    }
}
