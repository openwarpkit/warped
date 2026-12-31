package org.openwarpkit.warped

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.model.PingTarget

@RunWith(AndroidJUnit4::class)
class OfflineTestUrlTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun presetsAndCustomHttpsUrlsCanBeSavedOrCancelled() {
        assumeTrue(
            InstrumentationRegistry.getArguments().getString("warpedOfflineEntries") == "true",
        )
        val app = compose.activity.warped
        check(app.packageName == "org.openwarpkit.warped.debug")
        requireOfflineEmulator(app)
        val original = runBlocking { app.repository.read() }
        fun tap(label: Int) =
            compose.onNodeWithText(compose.activity.getString(label)).performClick()
        fun assertSaved(url: String) {
            compose.waitUntil(10000) { app.repository.data.value?.settings?.testUrl == url }
            compose.onNodeWithText(url).assertExists()
        }
        val custom = "https://test.example:8443/ping/health?a=1"
        try {
            compose
                .onNodeWithContentDescription(compose.activity.getString(R.string.settings))
                .performClick()
            for ((label, url) in
                listOf(
                    R.string.warped_test_google to PingTarget.GOOGLE,
                    R.string.warped_test_cloudflare to PingTarget.CLOUDFLARE,
                )) {
                tap(R.string.warped_test_url)
                compose.onNodeWithText("Google").assertIsDisplayed()
                compose.onNodeWithText("Cloudflare").assertIsDisplayed()
                tap(label)
                compose.onNodeWithTag("test-url").assertTextContains(url)
                tap(R.string.save)
                assertSaved(url)
            }
            tap(R.string.warped_test_url)
            compose.onNodeWithTag("test-url").performTextReplacement("http://example.org")
            compose.onNodeWithText(compose.activity.getString(R.string.save)).assertIsNotEnabled()
            compose
                .onNodeWithText(compose.activity.getString(R.string.warped_test_url_invalid))
                .assertExists()
            compose.onNodeWithTag("test-url").performTextReplacement(custom)
            tap(R.string.save)
            assertSaved(custom)
            tap(R.string.warped_test_url)
            tap(R.string.warped_test_google)
            tap(R.string.cancel)
            assertSaved(custom)
            assertEquals(
                original.settings.copy(testUrl = custom),
                app.repository.data.value?.settings,
            )
        } finally {
            runBlocking { app.repository.change { original } }
        }
    }
}
