package org.openwarpkit.warped

import android.content.res.Configuration
import android.os.Build
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.model.*
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.storage.WarpRepository
import org.openwarpkit.warped.subscription.ShareLink
import org.openwarpkit.warped.subscription.Subscription
import org.openwarpkit.warped.ui.renderFlag

@RunWith(AndroidJUnit4::class)
class OfflineRoutingUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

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

    private fun str(id: Int) = compose.activity.getString(id)

    private fun await(matcher: SemanticsMatcher) {
        compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun click(matcher: SemanticsMatcher) {
        await(matcher)
        compose.onNode(matcher).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun dialogClick(id: Int) = click(hasText(str(id)) and hasAnyAncestor(isDialog()))

    private fun verifyDraft(block: (WarpRepository) -> Unit) {
        val repo = compose.activity.warped.repository
        val old = runBlocking { repo.read() }
        check(!compose.activity.warped.serviceRunning && !old.settings.autoConnect)
        try {
            block(repo)
        } finally {
            runBlocking { repo.change { old } }
        }
    }

    @Test
    fun backValidatesSavesOrDiscardsAndShowsPinnedServer() = verifyDraft { repo ->
        val servers =
            listOf("First", "Second").mapIndexed { i, name ->
                checkNotNull(ShareLink.parse("trojan://demo@127.0.0.1:${i+1}#$name"))
            }
        val source = Subscription(null, servers, servers.first().id, 123L)
        val profile =
            WarpProfile(
                name = "WARP",
                handshake = Handshake.SUBSCRIPTION,
                subscriptionId = source.id,
                serverId = servers.last().id,
            )
        runBlocking { repo.change { WarpData().put(source).save(profile) } }
        val label = hasText(str(R.string.warped_handshake) + " · Second")
        await(label)
        click(label)
        val field = hasTestTag("tunnel_name")
        await(field)
        compose.onNode(field).performTextClearance()
        val back = hasContentDescription(str(R.string.back))
        click(back)
        await(hasText(str(R.string.warped_save_changes)))
        dialogClick(R.string.save)
        await(hasText(str(R.string.name_error_empty)))
        compose.onNode(field).performTextReplacement("WARP 2")
        click(back)
        dialogClick(R.string.save)
        await(label)
        assertEquals("WARP 2", runBlocking { repo.read() }.profiles.single().name)
        click(label)
        await(field)
        compose.onNode(field).performTextReplacement("WARP 3")
        click(back)
        dialogClick(R.string.warped_discard)
        await(label)
        assertEquals("WARP 2", runBlocking { repo.read() }.profiles.single().name)
        click(hasContentDescription(str(R.string.warped_subscriptions)))
        click(hasText("First"))
        await(hasTestTag("server-page"))
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithContentDescription(str(R.string.settings)).assertDoesNotExist()
        click(
            hasText(str(R.string.warped_test_servers)) or
                hasContentDescription(str(R.string.warped_test_servers)),
        )
        await(hasText(str(R.string.warped_no_response), substring = true))
        click(hasText("Second"))
        await(hasContentDescription(str(R.string.settings)))
        await(hasText("Second"))
        assertEquals(
            servers.last().id,
            runBlocking { repo.read() }.subscriptions.single().selectedId,
        )
    }

    @Test
    fun subscriptionSpeedButtonOpensAPageAndSystemBackDoesNotSelect() = verifyDraft { repo ->
        val nodes =
            List(12) { i ->
                checkNotNull(ShareLink.parse("trojan://demo@127.0.0.1:${i + 1}#Node$i"))
            }
        val source = Subscription("https://example.org", nodes, nodes[2].id, 10L)
        runBlocking { repo.change { WarpData().put(source) } }
        click(hasContentDescription(str(R.string.warped_subscriptions)))
        val speed = hasContentDescription(str(R.string.warped_test_servers))
        click(speed)
        await(hasTestTag("server-list"))
        compose.onNode(isDialog()).assertDoesNotExist()
        await(hasText(str(R.string.warped_no_response)))
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        await(hasContentDescription(str(R.string.settings)))
        compose.onNodeWithText("Node2").assertIsDisplayed()
        assertEquals(nodes[2].id, runBlocking { repo.read() }.subscriptions.single().selectedId)
    }

    @Test
    fun serverPageRestoresTheDraftAndKeepsSubscriptionSelectionSeparate() = verifyDraft { repo ->
        val servers =
            List(40) { i ->
                checkNotNull(ShareLink.parse("trojan://demo@127.0.0.1:${i + 1}#Node$i"))
            }
        val source = Subscription("https://example.org", servers, servers[1].id, 123L)
        val profile =
            WarpProfile(
                name = "WARP",
                handshake = Handshake.SUBSCRIPTION,
                subscriptionId = source.id,
                serverId = servers[25].id,
            )
        runBlocking { repo.change { WarpData().put(source).save(profile) } }
        click(hasText("WARP"))
        val name = hasTestTag("tunnel_name")
        await(name)
        compose.onNode(name).performTextReplacement("WARP 2")
        val server = hasText(str(R.string.warped_server))
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(1)
        compose.onNode(server).assertIsDisplayed()
        fun offset() =
            list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        val before = offset()
        assertTrue(before > 0f)
        click(server)
        await(hasTestTag("server-page"))
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText("Node25").assertIsSelected().assertIsDisplayed()
        compose.onNodeWithTag("server-search").performTextReplacement("Node38")
        compose.activityRule.scenario.recreate()
        await(hasTestTag("server-list"))
        val result = hasText("Node38") and hasAnyAncestor(hasTestTag("server-list"))
        compose.onNode(result).assertIsDisplayed()
        compose.onNodeWithText("Node25").assertDoesNotExist()
        click(hasContentDescription(str(R.string.back)))
        await(server)
        assertEquals(before, offset(), 0.01f)
        compose.onNodeWithText("Node25").assertIsDisplayed()
        click(server)
        await(hasTestTag("server-page"))
        compose.onNodeWithTag("server-search").performTextReplacement("Node38")
        click(result)
        await(server)
        assertEquals(before, offset(), 0.01f)
        compose.onNodeWithText("Node38").assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(name)
        assertEquals(
            "WARP 2",
            compose.onNode(name).fetchSemanticsNode().config[SemanticsProperties.EditableText].text,
        )
        assertEquals(servers[25].id, runBlocking { repo.read() }.profiles.single().serverId)
        click(hasText(str(R.string.save)))
        await(hasContentDescription(str(R.string.settings)))
        val saved = runBlocking { repo.read() }
        assertEquals(servers[38].id, saved.profiles.single().serverId)
        assertEquals(servers[1].id, saved.subscriptions.single().selectedId)
    }

    @Test
    fun adaptiveThemeUsesTheDevicePaletteAndSurvivesRecreation() = verifyDraft { repo ->
        runBlocking { repo.change { WarpData() } }
        click(hasContentDescription(str(R.string.settings)))
        click(hasText(str(R.string.display_theme)))
        for (id in listOf(R.string.automatic, R.string.light, R.string.dark)) {
            compose.onNode(hasText(str(id)) and hasAnyAncestor(isDialog())).assertExists()
        }
        if (Build.VERSION.SDK_INT < 31) {
            compose.onNodeWithText(str(R.string.warped_adaptive)).assertDoesNotExist()
            return@verifyDraft
        }
        dialogClick(R.string.warped_adaptive)
        await(hasText(str(R.string.warped_adaptive)) and hasAnyAncestor(isDialog()).not())
        compose.activityRule.scenario.recreate()
        await(hasText(str(R.string.warped_adaptive)))
        val context = compose.activity
        assertEquals(
            Appearance.ADAPTIVE,
            runBlocking { WarpRepository(context.noBackupFilesDir).read() }.settings.theme,
        )
        val dark =
            context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES
        val palette =
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        val screen = compose.onRoot().captureToImage().toPixelMap()
        assertEquals(palette.surface, screen[2, screen.height / 2])
        click(hasText(str(R.string.display_theme)))
        dialogClick(R.string.automatic)
        await(hasText(str(R.string.automatic)) and hasAnyAncestor(isDialog()).not())
        assertEquals(Appearance.SYSTEM, runBlocking { repo.read() }.settings.theme)
    }

    @Test
    fun appSelectionHasIconsAndSeparateLists() = verifyDraft { repo ->
        runBlocking { repo.change { WarpData() } }
        click(hasContentDescription(str(R.string.settings)))
        click(hasText(str(R.string.splt_tunneling)))
        val on = hasText(str(R.string.warped_split_on))
        await(on)
        compose.onNodeWithText(str(R.string.warped_split_off)).assertIsSelected()
        click(on)
        await(hasText(str(R.string.warped_choose_app)))
        compose.onNodeWithText(str(R.string.save)).assertIsNotEnabled()
        compose.waitUntil(15_000) {
            compose
                .onAllNodesWithTag("app-icon", useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        compose.onAllNodes(isToggleable()).onFirst().performClick()
        click(hasText(str(R.string.warped_split_bypass)))
        compose.onAllNodes(isToggleable()).onFirst().assertIsOff()
        click(on)
        compose.onAllNodes(isToggleable()).onFirst().assertIsOn()
        click(hasContentDescription(str(R.string.back)))
        dialogClick(R.string.save)
        await(hasContentDescription(str(R.string.settings)))
        val settings = runBlocking {
            WarpRepository(compose.activity.noBackupFilesDir).read().settings
        }
        assertEquals(SplitMode.INCLUDE, settings.splitMode)
        assertEquals(1, settings.includedApps.size)
        assertTrue(settings.excludedApps.isEmpty())
    }

    @Test
    fun packagedFlagsRenderWithoutNetworkAccess() {
        val assets = compose.activity.assets
        val flags = checkNotNull(assets.list("flags")).filter { it.endsWith(".svg") }
        assertTrue(flags.size >= 249)
        for (file in flags) {
            val bitmap = renderFlag(assets, file.substringBefore('.').uppercase(), 48)
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            assertTrue(file, pixels.any { (it ushr 24) > 0 })
            bitmap.recycle()
        }
    }
}
