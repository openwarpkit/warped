package org.openwarpkit.warped

import android.graphics.Bitmap
import android.os.SystemClock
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
import org.openwarpkit.warped.model.*
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.subscription.ShareLink
import org.openwarpkit.warped.subscription.Subscription
import org.openwarpkit.warped.ui.ServerResults

@RunWith(AndroidJUnit4::class)
class ReadmeGalleryTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun requireLab() {
            assumeTrue(
                InstrumentationRegistry.getArguments().getString("gallery") in
                    setOf("dark", "light"),
            )
            val target = InstrumentationRegistry.getInstrumentation().targetContext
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

    private fun capture(name: String) {
        compose.waitForIdle()
        SystemClock.sleep(480)
        compose.onNode(isDialog()).assertDoesNotExist()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(compose.activity.cacheDir, "gallery-$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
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
        check(saved.profiles.isEmpty() && saved.subscriptions.isEmpty() && !app.serviceRunning)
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
        val fixture =
            WarpData(settings = WarpSettings(theme = theme))
                .put(primary)
                .put(Subscription("https://example.net", servers.drop(4), servers[6].id, now))
                .put(Subscription("https://example.com", servers.take(4), servers[2].id, now))
                .save(first)
                .save(
                    WarpProfile(
                        name = "WARP · WireGuard",
                        protocol = Protocol.WIREGUARD,
                        noise = Noise.MANUAL,
                    ),
                )
                .save(
                    WarpProfile(
                        name = "WARP · Psiphon",
                        handshake = Handshake.PSIPHON,
                        region = "FI",
                    ),
                )
                .save(
                    WarpProfile(
                        name = "WARP · Tor",
                        protocol = Protocol.MASQUE_H2,
                        carrier = Carrier.TOR,
                    ),
                )
                .save(WarpProfile(name = "WARP · Gool", protocol = Protocol.GOOL))
        try {
            runBlocking { repo.change { fixture } }
            val active = hasText("Stockholm", substring = true)
            waitFor(active)
            app.report(
                VpnStatus(
                    first.id,
                    Phase.CONNECTED,
                    81037,
                    7854231,
                    ExitLocation.Known("203.0.113.24", "SE"),
                ),
            )
            compose.waitUntil(12_000) {
                compose
                    .onAllNodesWithTag("exit-flag", useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            capture("tunnels")
            app.report(VpnStatus())
            select(active)
            waitFor(hasTestTag("tunnel_name"))
            capture("editor")
            select(hasContentDescription(label(R.string.back)))
            select(hasContentDescription(label(R.string.warped_subscriptions)))
            waitFor(hasText("Stockholm"))
            compose.runOnIdle {
                val results =
                    ViewModelProvider(activity)[ServerResults::class.java].forSource(primary)
                servers.forEachIndexed { i, server ->
                    results[server.id] = listOf(58, 65, 112, null, 90, 138, 77, 82, null, 112)[i]
                }
            }
            capture("subscriptions")
            select(hasText("Stockholm"))
            waitFor(hasTestTag("server-page"))
            capture("servers")
            select(hasContentDescription(label(R.string.back)))
            select(hasContentDescription(label(R.string.settings)))
            waitFor(hasText(label(R.string.splt_tunneling)))
            capture("settings")
            select(hasText(label(R.string.splt_tunneling)))
            select(hasText(label(R.string.warped_split_on)))
            compose.waitUntil(15_000) {
                compose
                    .onAllNodesWithTag("app-icon", useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .size >= 5
            }
            compose.onAllNodes(isToggleable()).onFirst().performClick()
            capture("split")
        } finally {
            app.report(VpnStatus())
            runBlocking { repo.change { saved } }
        }
    }
}
