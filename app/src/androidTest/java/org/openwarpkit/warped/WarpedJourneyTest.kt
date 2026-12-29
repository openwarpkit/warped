package org.openwarpkit.warped

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.storage.WarpRepository
import org.openwarpkit.warped.ui.WarpedNavigation

@RunWith(AndroidJUnit4::class)
class WarpedJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    companion object {
        @BeforeClass
        @JvmStatic
        fun emulatorOnly() {
            assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        }
    }

    private fun string(id: Int) = compose.activity.getString(id)

    private fun awaitNode(matcher: SemanticsMatcher) {
        compose.waitUntil(timeoutMillis = 20_000) {
            compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun clickInList(matcher: SemanticsMatcher) {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(matcher)
        compose
            .onNode(matcher)
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun dialogChoice(id: Int) {
        val choice = hasText(string(id)) and hasAnyAncestor(isDialog())
        awaitNode(choice)
        compose.onNode(choice).assertIsEnabled().performClick()
    }

    private fun draftProfile(): WarpProfile {
        val activity = compose.activity
        return compose.runOnIdle {
            checkNotNull(ViewModelProvider(activity)[WarpedNavigation::class.java].editor).profile
        }
    }

    private fun tab(id: Int) {
        compose.onNodeWithContentDescription(string(id)).performClick()
        compose.onNodeWithText(string(id)).assertIsDisplayed()
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("warpedEvidence") != "true") return
        compose.waitForIdle()
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        File(compose.activity.cacheDir, "warped-$name.png").outputStream().use { output ->
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
    }

    @Test
    fun importServerAndSaveMasqueProfileWithoutConnecting() {
        val vault = compose.activity.noBackupFilesDir
        val fresh = runBlocking { WarpRepository(vault).read().profiles.isEmpty() }
        val suffix = UUID.randomUUID().toString().take(6)
        val profileName = "WARP $suffix"
        val groupName = "MASQUE $suffix"
        val serverName = "Node-$suffix"
        val key = "11111111-2222-4333-a444-555555555555"
        val link = "vless://$key@edge.example.org:443?security=tls&type=tcp#$serverName"
        val add = string(R.string.add_tunnel)
        val addAction = hasText(add) or hasContentDescription(add)
        awaitNode(addAction and isEnabled())
        if (fresh) {
            compose.onNodeWithText(string(R.string.no_tunnels_yet)).assertIsDisplayed()
            capture("empty")
        }
        compose.onNode(addAction).assertIsEnabled().performClick()
        dialogChoice(R.string.warped_masque)
        awaitNode(hasTestTag("tunnel_name"))
        compose.onNodeWithTag("tunnel_name").assertIsDisplayed()
        capture("editor")
        compose.onNodeWithTag("tunnel_name").performTextClearance()
        compose.onNodeWithText(string(R.string.save)).performClick()
        compose.onNodeWithText(string(R.string.name_error_empty)).assertIsDisplayed()

        compose.onNodeWithTag("tunnel_name").performTextInput(profileName)
        compose.onNodeWithTag("group_name").performTextInput(groupName)
        val initial = draftProfile()
        assertEquals(Handshake.DIRECT, initial.handshake)
        clickInList(hasTestTag("handshake-choice"))
        dialogChoice(R.string.warped_choose_server)
        awaitNode(hasTestTag("provider-page"))
        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals(initial, draftProfile())
        val addSource = hasTestTag("source-add")
        awaitNode(addSource)
        compose.onNode(addSource).assertIsEnabled().performClick()
        dialogChoice(R.string.warped_add_subscription)
        val source =
            hasSetTextAction() and (hasTestTag("warped_source") or hasAnyAncestor(isDialog()))
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodes(source, useUnmergedTree = true).fetchSemanticsNodes().size == 1
        }
        compose.onNode(source, useUnmergedTree = true).performTextInput(link)
        dialogChoice(R.string.add)
        awaitNode(hasTestTag("server-page"))
        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals(initial, draftProfile())
        val row = hasText(serverName) and hasAnyAncestor(hasTestTag("server-list"))
        awaitNode(row and isEnabled())
        compose.onNode(row).assertIsEnabled().performClick()
        val selectedNode = hasText(serverName, substring = true)
        awaitNode(hasTestTag("handshake-choice"))
        val chosen = draftProfile()
        assertEquals(Handshake.SUBSCRIPTION, chosen.handshake)
        assertEquals(profileName, chosen.name)
        assertEquals(groupName, chosen.group)
        assertEquals(serverName, runBlocking { WarpRepository(vault).read().server(chosen)?.name })
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(selectedNode)
        compose.onNode(selectedNode).assertIsDisplayed()
        compose.onNodeWithText(string(R.string.warped_server)).assertDoesNotExist()
        compose.onNodeWithText(string(R.string.save)).assertIsEnabled().performClick()
        awaitNode(hasContentDescription(profileName))
        compose.onNodeWithContentDescription(profileName).assertIsOff()
        compose.onNodeWithText(groupName).assertIsDisplayed()
        capture("profiles")

        val saved = runBlocking { WarpRepository(vault).read() }
        val profile = saved.profiles.single { it.name == profileName }
        assertEquals(groupName, profile.group)
        assertEquals(Protocol.MASQUE_H3, profile.protocol)
        assertEquals(Handshake.SUBSCRIPTION, profile.handshake)
        assertEquals(serverName, saved.server(profile)?.name)
        val bytes = File(vault, "profiles.bin").readBytes()
        assertFalse(bytes.decodeToString().contains(key))
        assertFalse(bytes.decodeToString().contains(profileName))

        compose.activityRule.scenario.recreate()
        awaitNode(hasContentDescription(profileName))
        compose.onNodeWithContentDescription(profileName).assertIsOff()
        tab(R.string.warped_subscriptions)
        compose.onNodeWithText(serverName).assertIsDisplayed()
        compose.onNodeWithText(key, substring = true).assertDoesNotExist()
        capture("subscriptions")
        tab(R.string.auto_tunnel)
        capture("automation")
        tab(R.string.settings)
        capture("settings")
    }
}
