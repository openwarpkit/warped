package org.openwarpkit.warped

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.vpn.WarpVpnService

@RunWith(AndroidJUnit4::class)
class OfflineVpnServiceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    companion object {
        @BeforeClass
        @JvmStatic
        fun isolatedTestOnly() {
            assumeTrue(
                InstrumentationRegistry.getArguments().getString("warpedOfflineService") == "true",
            )
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName == "org.openwarpkit.warped.debug")
            requireOfflineEmulator(context)
        }
    }

    @Test
    fun offlineConsentWaitsForUplinkWithoutRegisteringAndCanDisconnect() {
        val context = compose.activity
        val application = context.warped
        val service = ComponentName(context, WarpVpnService::class.java)
        val info = context.packageManager.getServiceInfo(service, 0)
        assertEquals(android.Manifest.permission.BIND_VPN_SERVICE, info.permission)
        val profile =
            WarpProfile(
                name = "TUN ${UUID.randomUUID().toString().take(6)}",
                endpoint = "127.0.0.1:9",
            )
        val data = runBlocking { application.repository.read() }
        check(!data.settings.autoConnect && !data.settings.killSwitch)
        check(application.status.value.phase == Phase.IDLE)
        runBlocking { application.repository.change { it.save(profile) } }
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val initialFlags = automation.serviceInfo.flags
        try {
            automation.serviceInfo =
                automation.serviceInfo.apply {
                    flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                }
            compose.waitUntil(timeoutMillis = 15_000) {
                compose
                    .onAllNodes(hasContentDescription(profile.name))
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            val consent = VpnService.prepare(context)
            requireOfflineEmulator(context)
            compose.onNodeWithContentDescription(profile.name).assertIsOff().performClick()
            if (consent != null) {
                val consentApp = requireNotNull(consent.component).packageName
                check(consentApp == "com.android.vpndialogs")
                await {
                    val root = automation.rootInActiveWindow
                    root?.packageName == consentApp &&
                        root
                            .findAccessibilityNodeInfosByViewId("android:id/button1")
                            .firstOrNull { it.isEnabled && it.isClickable }
                            ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
                }
            }
            var dismissed = false
            await {
                if (!dismissed) dismissed = automation.denyFixturePermission()
                application.status.value.phase in setOf(Phase.RECONNECTING, Phase.FAILED) &&
                    automation.rootInActiveWindow?.packageName == context.packageName
            }
            assertNull(VpnService.prepare(context))
            assertEquals(VpnStatus(profile.id, Phase.RECONNECTING), application.status.value)
            assertFalse(File(context.noBackupFilesDir, "identities/${profile.id}").exists())
            if (InstrumentationRegistry.getArguments().getString("warpedNotification") == "true") {
                stopFromNotification(application, profile)
            }
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { flags = initialFlags }
            if (application.serviceRunning && VpnService.prepare(context) == null)
                WarpVpnService.disconnect(context)
            await { application.status.value.phase in setOf(Phase.IDLE, Phase.FAILED) }
            runBlocking { application.repository.change { it.removeProfile(profile.id) } }
        }
        assertEquals(VpnStatus(), application.status.value)
    }

    private fun stopFromNotification(application: WarpedApplication, profile: WarpProfile) {
        WifiOnlyEmulator.requireOffline()
        val manager = application.getSystemService(NotificationManager::class.java)
        check(manager.areNotificationsEnabled())
        fun current() =
            manager.activeNotifications
                .map { it.notification }
                .singleOrNull { it.extras.getString(Notification.EXTRA_TITLE) == profile.name }
        await { current()?.actions?.size == 1 }
        val notification = checkNotNull(current())
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        val action = notification.actions.single()
        assertEquals(application.getString(R.string.stop), action.title.toString())
        val stop = checkNotNull(action.actionIntent)
        assertEquals(application.packageName, stop.creatorPackage)
        if (Build.VERSION.SDK_INT >= 31) check(stop.isImmutable)
        stop.send()
        await {
            !application.serviceRunning &&
                application.status.value == VpnStatus() &&
                current() == null
        }
        WifiOnlyEmulator.requireOffline()
        InstrumentationRegistry.getInstrumentation()
            .addResults(Bundle().apply { putInt("notificationStop", 1) })
    }

    private fun await(test: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (!test()) {
            check(SystemClock.elapsedRealtime() < deadline)
            SystemClock.sleep(100)
        }
    }
}
