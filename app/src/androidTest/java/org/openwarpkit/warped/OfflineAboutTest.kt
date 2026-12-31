package org.openwarpkit.warped

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.model.Appearance
import org.openwarpkit.warped.ui.AboutScreen
import org.openwarpkit.warped.ui.WarpedTheme

@RunWith(AndroidJUnit4::class)
class OfflineAboutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun isolatedOnly() {
            assumeTrue(
                InstrumentationRegistry.getArguments().getString("warpedRoutingLab") == "true",
            )
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName == "org.openwarpkit.warped.debug")
            requireOfflineEmulator(context)
        }
    }

    @Test
    fun everyRowOpensItsOwnDestinationAndMissingHandlersShowAnError() {
        val opened = mutableListOf<String>()
        val handler =
            object : UriHandler {
                override fun openUri(uri: String) {
                    opened.add(uri)
                    if (uri == ProjectLinks.ISSUES) throw IllegalArgumentException()
                }
            }
        compose.setContent {
            WarpedTheme(Appearance.SYSTEM) {
                CompositionLocalProvider(LocalUriHandler provides handler) {
                    val snackbar = remember { SnackbarHostState() }
                    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
                        Column(Modifier.padding(padding)) { AboutScreen(snackbar) }
                    }
                }
            }
        }
        val contents =
            listOf(
                R.string.warped_author to ProjectLinks.AUTHOR,
                R.string.warped_support_project to ProjectLinks.SUPPORT,
                R.string.warped_source_code to ProjectLinks.SOURCE,
                R.string.warped_licenses to ProjectLinks.LICENSES,
                R.string.warped_check_updates to ProjectLinks.RELEASES,
                R.string.warped_author_channel to ProjectLinks.CHANNEL,
                R.string.warped_warp_channel to ProjectLinks.WARP_CHANNEL,
                R.string.warped_telegram_chat to ProjectLinks.CHAT,
                R.string.warped_forum to ProjectLinks.FORUM,
                R.string.warped_report_issue to ProjectLinks.ISSUES,
            )
        for ((label, destination) in contents) {
            compose
                .onNodeWithText(compose.activity.getString(label))
                .performScrollTo()
                .assertIsDisplayed()
                .performClick()
            compose.runOnIdle { assertEquals(destination, opened.last()) }
        }
        assertEquals(contents.map { it.second }, opened)
        compose
            .onNodeWithText(compose.activity.getString(R.string.warped_open_link_failed))
            .assertIsDisplayed()
    }
}
