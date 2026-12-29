package org.openwarpkit.warped

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.openwarpkit.warped.control.WarpWidget
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.ui.WarpedNavigation
import org.openwarpkit.warped.vpn.WarpVpnService

internal fun UiAutomation.denyFixturePermission(): Boolean {
    val root = rootInActiveWindow ?: return false
    val controller = root.packageName?.toString() ?: return false
    if (
        controller != "com.android.permissioncontroller" &&
            controller != "com.google.android.permissioncontroller"
    ) {
        return false
    }
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    check(context.packageName == "org.openwarpkit.warped.debug")
    val label = context.applicationInfo.loadLabel(context.packageManager).toString()
    val resources = "com.android.permissioncontroller:id"
    if (
        label.isBlank() ||
            root.findAccessibilityNodeInfosByViewId("$resources/permission_message").none {
                it.packageName == controller &&
                    it.isVisibleToUser &&
                    it.text?.contains(label) == true
            }
    )
        return false
    val deny =
        sequenceOf("permission_deny_button", "permission_deny_and_dont_ask_again_button")
            .flatMap { root.findAccessibilityNodeInfosByViewId("$resources/$it").asSequence() }
            .firstOrNull {
                it.packageName == controller && it.isVisibleToUser && it.isEnabled && it.isClickable
            }
    return deny?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
}

@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class OfflineControlsTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    companion object {
        @BeforeClass
        @JvmStatic
        fun isolatedTestOnly() {
            assumeTrue(
                InstrumentationRegistry.getArguments().getString("warpedOfflineControls") == "true",
            )
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName == "org.openwarpkit.warped.debug")
            requireOfflineEmulator(context)
        }
    }

    private val automation
        get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    private fun string(id: Int) = compose.activity.getString(id)

    private fun await(step: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { step }
            SystemClock.sleep(80)
        }
    }

    private fun awaitEnabled(label: String) {
        val matcher = (hasText(label) or hasContentDescription(label)) and isEnabled()
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun clickText(id: Int) {
        compose
            .onNodeWithText(string(id))
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun confirmVpn(approve: Boolean) {
        val dialog = "com.android.vpndialogs"
        val button = if (approve) "android:id/button1" else "android:id/button2"
        await("vpn-dialog") {
            val root = automation.rootInActiveWindow
            root?.packageName == dialog &&
                root
                    .findAccessibilityNodeInfosByViewId(button)
                    .firstOrNull { it.isEnabled && it.isClickable }
                    ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
    }

    private fun denyAndWait(application: WarpedApplication) {
        confirmVpn(false)
        await("vpn-denied") {
            automation.rootInActiveWindow?.packageName == application.packageName &&
                application.error.value == R.string.vpn_permission_required
        }
        assertNotNull(VpnService.prepare(application))
        assertFalse(application.serviceRunning)
        assertEquals(VpnStatus(), application.status.value)
    }

    private fun dismissPermission(step: String, completed: () -> Boolean) {
        var sent = false
        await(step) {
            if (completed()) return@await true
            if (!sent) sent = automation.denyFixturePermission()
            false
        }
    }

    private fun revokeFixture(application: WarpedApplication) {
        requireOfflineEmulator(application)
        val appName = application.getString(R.string.app_name)
        val settings = "com.android.settings"
        compose.activityRule.scenario.onActivity {
            it.startActivity(Intent(Settings.ACTION_VPN_SETTINGS).setPackage(settings))
        }
        await("vpn-settings") {
            val root = automation.rootInActiveWindow ?: return@await false
            if (root.packageName != settings) return@await false
            val row =
                root.findAccessibilityNodeInfosByViewId("android:id/title").singleOrNull {
                    it.text == appName
                } ?: return@await false
            val button =
                root
                    .findAccessibilityNodeInfosByViewId("$settings:id/settings_button")
                    .singleOrNull() ?: return@await false
            row.isVisibleToUser && button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        await("fixture-settings") {
            val root = automation.rootInActiveWindow ?: return@await false
            if (
                root.packageName != settings ||
                    root
                        .findAccessibilityNodeInfosByViewId("$settings:id/collapsing_toolbar")
                        .none { it.contentDescription == appName }
            )
                return@await false
            var node =
                root.findAccessibilityNodeInfosByViewId("android:id/title").singleOrNull {
                    it.text == "Forget VPN"
                } ?: return@await false
            while (!node.isClickable) node = node.parent ?: return@await false
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        await("forget-fixture") {
            val root = automation.rootInActiveWindow ?: return@await false
            if (
                root.packageName != settings ||
                    root.findAccessibilityNodeInfosByViewId("$settings:id/alertTitle").none {
                        it.text == appName
                    }
            )
                return@await false
            root
                .findAccessibilityNodeInfosByViewId("android:id/button2")
                .singleOrNull {
                    it.isEnabled && it.text?.toString().equals("Forget", ignoreCase = true)
                }
                ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
        await("revoked-service-stopped") {
            !application.serviceRunning &&
                application.status.value == VpnStatus() &&
                application.error.value == R.string.vpn_permission_required
        }
        assertNotNull(VpnService.prepare(application))
        application.startActivity(
            Intent(application, MainActivity::class.java)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                ),
        )
        await("return-after-revoke") {
            automation.rootInActiveWindow?.packageName == application.packageName
        }
    }

    @Test
    fun consentDialogRecreationConsumesDeniedSettingsOnce() {
        val activity = compose.activity
        val application = activity.warped
        val saved = runBlocking { application.repository.read().settings }
        check(!saved.autoConnect && !saved.killSwitch && !saved.onBoot)
        check(!application.serviceRunning)
        val consent = VpnService.prepare(activity)
        assumeTrue(consent != null)
        check(consent?.component?.packageName == "com.android.vpndialogs")
        val original = compose.runOnIdle {
            ViewModelProvider(activity)[WarpedViewModel::class.java]
        }
        val originalFlags = automation.serviceInfo.flags
        try {
            automation.serviceInfo =
                automation.serviceInfo.apply {
                    flags = originalFlags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                }
            compose.onNodeWithContentDescription(string(R.string.settings)).performClick()
            awaitEnabled(string(R.string.lockdown))
            clickText(R.string.lockdown)
            clickText(R.string.yes)
            await("settings-consent-pending") {
                automation.rootInActiveWindow?.packageName == "com.android.vpndialogs"
            }
            InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.recreate() }
            await("recreate-behind-consent") {
                activity.isDestroyed &&
                    automation.rootInActiveWindow?.packageName == "com.android.vpndialogs"
            }
            denyAndWait(application)
            val replacement = compose.activity
            assertTrue(replacement !== activity)
            val current = compose.runOnIdle {
                ViewModelProvider(replacement)[WarpedViewModel::class.java]
            }
            assertSame(original, current)
            compose.runOnIdle { assertFalse(current.approved()) }
            assertEquals(saved, runBlocking { application.repository.read().settings })
            assertFalse(application.serviceRunning)
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { flags = originalFlags }
        }
    }

    @Test
    fun denySettingsAndConnectThenRetryAndDisconnectFromWidget() {
        val context = compose.activity
        val application = context.warped
        val repo = application.repository
        val saved = runBlocking { repo.read() }
        check(!saved.settings.autoConnect && !saved.settings.onBoot && !saved.settings.killSwitch)
        check(!application.serviceRunning)
        val consent = VpnService.prepare(context)
        assumeTrue(consent != null)
        check(consent?.component?.packageName == "com.android.vpndialogs")
        val profile = WarpProfile(name = "Control ${UUID.randomUUID()}", endpoint = "127.0.0.1:9")
        val originalFlags = automation.serviceInfo.flags
        try {
            automation.serviceInfo =
                automation.serviceInfo.apply {
                    flags = originalFlags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                }
            val fixture = runBlocking { repo.change { it.save(profile) } }
            awaitEnabled(profile.name)
            compose.onNodeWithContentDescription(string(R.string.auto_tunnel)).performClick()
            for (button in listOf(R.string.auto_tunnel_title, R.string.restart_at_boot)) {
                clickText(button)
                denyAndWait(application)
                assertEquals(fixture.settings, runBlocking { repo.read().settings })
            }
            compose.onNodeWithContentDescription(string(R.string.settings)).performClick()
            clickText(R.string.lockdown)
            clickText(R.string.yes)
            denyAndWait(application)
            assertEquals(fixture.settings, runBlocking { repo.read().settings })

            compose.onNodeWithContentDescription(string(R.string.tunnels)).performClick()
            compose.onNodeWithContentDescription(profile.name).assertIsOff().performClick()
            denyAndWait(application)
            compose.activityRule.scenario.recreate()
            awaitEnabled(profile.name)
            requireOfflineEmulator(application)
            compose.onNodeWithContentDescription(profile.name).assertIsOff().performClick()
            confirmVpn(true)
            dismissPermission("service-ready") {
                application.status.value.phase in setOf(Phase.RECONNECTING, Phase.FAILED) &&
                    automation.rootInActiveWindow?.packageName == application.packageName
            }
            assertNull(VpnService.prepare(application))
            assertEquals(VpnStatus(profile.id, Phase.RECONNECTING), application.status.value)
            val toggle =
                Intent(application, WarpWidget::class.java)
                    .setAction("org.openwarpkit.warped.WIDGET_TOGGLE")
            application.sendBroadcast(toggle)
            await("widget-stop") {
                application.status.value == VpnStatus() && !application.serviceRunning
            }
            val revoke =
                InstrumentationRegistry.getArguments().getString("warpedOfflineRevoke") == "true"
            if (revoke) {
                check(saved.profiles.isEmpty())
                application.sendBroadcast(toggle)
                await("widget-start") {
                    application.status.value == VpnStatus(profile.id, Phase.RECONNECTING)
                }
                revokeFixture(application)
                awaitEnabled(profile.name)
                compose.onNodeWithContentDescription(profile.name).assertIsOff().assertIsEnabled()
            }
            assertFalse(File(application.noBackupFilesDir, "identities/${profile.id}").exists())
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { flags = originalFlags }
            if (application.serviceRunning && VpnService.prepare(application) == null) {
                WarpVpnService.disconnect(application)
            }
            runBlocking { repo.change { it.removeProfile(profile.id) } }
        }
    }

    @Test
    fun importDraftSurvivesRecreationAndCameraDenialDoesNotImport() {
        val context = compose.activity
        val application = context.warped
        assumeTrue(
            application.checkSelfPermission(Manifest.permission.CAMERA) !=
                PackageManager.PERMISSION_GRANTED,
        )
        val stored = runBlocking { application.repository.read() }
        val add = string(R.string.warped_add_subscription)
        val source =
            hasSetTextAction() and (hasTestTag("warped_source") or hasAnyAncestor(isDialog()))
        val token = UUID.randomUUID().toString()
        val data = "trojan://$token@proxy.example.org:443#fixture"
        compose.onNodeWithContentDescription(string(R.string.warped_subscriptions)).performClick()
        val addSource = hasTestTag("source-add") and isEnabled()
        compose.waitUntil(10_000) { compose.onAllNodes(addSource).fetchSemanticsNodes().size == 1 }
        compose.onNode(addSource).performClick()
        val inDialog = hasAnyAncestor(isDialog())
        compose.onNode(hasText(string(R.string.warped_add_psiphon)) and inDialog).assertIsEnabled()
        compose.onNode(hasText(add) and inDialog).assertIsEnabled().performClick()
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodes(source, useUnmergedTree = true).fetchSemanticsNodes().size == 1
        }
        compose.onNode(source, useUnmergedTree = true).performTextInput(data)
        val first = compose.runOnIdle { ViewModelProvider(context)[WarpedNavigation::class.java] }
        val draft = requireNotNull(first.importing)
        compose.activityRule.scenario.recreate()
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodes(source, useUnmergedTree = true).fetchSemanticsNodes().size == 1
        }
        val recreated = compose.activity
        val current = compose.runOnIdle {
            ViewModelProvider(recreated)[WarpedNavigation::class.java]
        }
        assertSame(draft, current.importing)
        assertTrue(draft.input.text.toString() == data)
        val originalFlags = automation.serviceInfo.flags
        try {
            automation.serviceInfo =
                automation.serviceInfo.apply {
                    flags = originalFlags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                }
            compose
                .onNodeWithText(string(R.string.add_from_qr))
                .performScrollTo()
                .performSemanticsAction(SemanticsActions.OnClick)
            dismissPermission("camera-denied") {
                application.error.value == R.string.camera_permission_required
            }
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { flags = originalFlags }
        }
        assertFalse(current.acceptsScan())
        assertFalse(
            application.checkSelfPermission(Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
        assertTrue(draft.input.text.toString() == data)
        clickText(R.string.cancel)
        compose.waitUntil(timeoutMillis = 10_000) { current.importing == null }
        assertEquals(
            stored.subscriptions,
            runBlocking { application.repository.read().subscriptions },
        )
        assertFalse(application.serviceRunning)
    }
}
