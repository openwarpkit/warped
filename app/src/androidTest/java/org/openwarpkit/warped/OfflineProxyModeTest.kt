package org.openwarpkit.warped

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.vpn.WarpProxyService
import org.openwarpkit.warped.vpn.WarpVpnService

@RunWith(AndroidJUnit4::class)
class OfflineProxyModeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun configureProxyAndToggleFromTheTunnelListWithoutVpnConsent() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("warpedOfflineProxy") == "true")
        val context = compose.activity
        val app = context.warped
        check(app.packageName == "org.openwarpkit.warped.debug")
        requireOfflineEmulator(app)
        assumeTrue(VpnService.prepare(context) != null)
        val info =
            context.packageManager.getServiceInfo(
                ComponentName(context, WarpProxyService::class.java),
                0,
            )
        assertFalse(info.exported)
        if (Build.VERSION.SDK_INT >= 34)
            assertTrue(
                info.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE != 0,
            )
        val source = runBlocking { app.repository.read() }
        check(!app.serviceRunning && !source.settings.killSwitch && !source.settings.autoConnect)
        val profile = WarpProfile(name = "Proxy " + UUID.randomUUID().toString().take(5))
        fun str(id: Int) = context.getString(id)
        fun tab(id: Int) = compose.onNodeWithContentDescription(str(id)).performClick()
        fun await(condition: () -> Boolean) = compose.waitUntil(15000, condition)
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val flags = automation.serviceInfo.flags
        try {
            automation.serviceInfo =
                automation.serviceInfo.apply {
                    this.flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                }
            runBlocking { app.repository.change { it.save(profile) } }
            await {
                compose
                    .onAllNodesWithContentDescription(profile.name)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            tab(R.string.settings)
            compose.onNodeWithText(str(R.string.warped_connection_mode)).performClick()
            compose.onNodeWithText(str(R.string.warped_socks_mode)).performClick()
            await { app.repository.data.value?.settings?.proxyMode == true }
            compose.onNodeWithTag("proxy-settings").performClick()
            compose.onNodeWithTag("proxy-port").assertTextContains("1080")
            compose.onNodeWithTag("proxy-http-port").assertTextContains("8080")
            compose.onNodeWithTag("proxy-port").performTextReplacement("8080")
            compose.onNodeWithText(str(R.string.warped_proxy_distinct_ports)).assertExists()
            compose.onNodeWithText(str(R.string.save)).assertIsNotEnabled()
            compose.onNodeWithTag("proxy-port").performTextReplacement("65536")
            compose.onNodeWithText(str(R.string.save)).assertIsNotEnabled()
            compose.onNodeWithTag("proxy-port").performTextReplacement("10808")
            compose.onNodeWithText(str(R.string.warped_socks4)).performScrollTo().performClick()
            compose.onNodeWithText(str(R.string.warped_socks4)).assertIsOn()
            compose
                .onNodeWithText(str(R.string.warped_require_login))
                .performScrollTo()
                .performClick()
            compose.onNodeWithText(str(R.string.warped_socks4)).assertIsNotEnabled().assertIsOff()
            compose.onNodeWithText(str(R.string.save)).assertIsNotEnabled()
            compose.onNodeWithTag("proxy-username").performScrollTo().performTextReplacement("test")
            compose
                .onNodeWithTag("proxy-password")
                .performScrollTo()
                .performTextInput(UUID.randomUUID().toString())
            compose.onNodeWithText(str(R.string.save)).assertIsEnabled()
            compose.onNodeWithText(str(R.string.save)).performClick()
            await { app.repository.data.value?.settings?.proxyPort == 10808 }
            compose.onNodeWithTag("proxy-settings").performClick()
            compose.onNodeWithTag("proxy-port").assertTextContains("10808")
            compose.onNodeWithTag("proxy-username").assertTextContains("test")
            compose.onNodeWithText(str(R.string.warped_require_login)).assertIsOn()
            compose.onNodeWithText(str(R.string.warped_socks4)).assertIsNotEnabled()
            compose.onNodeWithContentDescription(str(R.string.back)).performClick()
            compose.onNodeWithText(str(R.string.lockdown)).assertDoesNotExist()
            tab(R.string.tunnels)
            compose.onNodeWithContentDescription(profile.name).performClick()
            var dismissed = false
            await {
                if (!dismissed) dismissed = automation.denyFixturePermission()
                app.status.value.phase == Phase.RECONNECTING &&
                    automation.rootInActiveWindow?.packageName == app.packageName
            }
            assertNotNull(VpnService.prepare(context))
            assertEquals(profile.id, app.status.value.id)
            tab(R.string.settings)
            compose.onNodeWithText(str(R.string.warped_connection_mode)).assertIsNotEnabled()
            compose.onNodeWithTag("proxy-settings").performClick()
            compose.onNodeWithTag("proxy-port").assertIsNotEnabled()
            compose.onNodeWithText(str(R.string.save)).assertIsNotEnabled()
            compose.onNodeWithContentDescription(str(R.string.back)).performClick()
            tab(R.string.tunnels)
            compose.onNodeWithContentDescription(profile.name).performClick()
            await { !app.serviceRunning && app.status.value.phase == Phase.IDLE }
            assertNotNull(VpnService.prepare(context))
            tab(R.string.settings)
            compose.onNodeWithText(str(R.string.warped_connection_mode)).performClick()
            compose.onNodeWithText(str(R.string.warped_vpn_mode)).performClick()
            await { app.repository.data.value?.settings?.proxyMode == false }
            compose.onNodeWithTag("proxy-settings").assertDoesNotExist()
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { this.flags = flags }
            if (app.serviceRunning) WarpVpnService.disconnect(context)
            runBlocking { app.repository.change { source } }
        }
    }
}
