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
import androidx.lifecycle.ViewModelProvider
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
import org.openwarpkit.warped.storage.NoticeDismissals
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.storage.WarpRepository
import org.openwarpkit.warped.subscription.ShareLink
import org.openwarpkit.warped.subscription.Subscription
import org.openwarpkit.warped.ui.WarpedNavigation
import org.openwarpkit.warped.ui.common.banner.InfoTopic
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

    private fun draftProfile(): WarpProfile {
        val activity = compose.activity
        return compose.runOnIdle {
            checkNotNull(ViewModelProvider(activity)[WarpedNavigation::class.java].editor).profile
        }
    }

    private fun chooseProvider() {
        val field = hasTestTag("handshake-choice")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(field)
        click(field)
        val choice = hasAnyAncestor(isDialog())
        await(hasText(str(R.string.warped_choose_server)) and choice)
        compose.onNode(hasText(str(R.string.warped_direct)) and choice).assertIsDisplayed()
        compose.onNode(hasText(str(R.string.proxy)) and choice).assertIsDisplayed()
        compose.onNode(hasText(str(R.string.warped_subscriptions)) and choice).assertDoesNotExist()
        compose.onNode(hasText("Psiphon") and choice).assertDoesNotExist()
        dialogClick(R.string.warped_choose_server)
        await(hasTestTag("provider-page"))
        compose.onNode(isDialog()).assertDoesNotExist()
    }

    private fun chooseSource(source: Subscription) {
        click(hasTestTag("provider-${source.id}"))
        await(hasTestTag("server-page"))
        compose.onNode(isDialog()).assertDoesNotExist()
    }

    private fun systemBack() {
        val activity = compose.activity
        compose.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
    }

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
    fun selectingGroupingAndDeletingOnHome() = verifyDraft { repo ->
        val a = WarpProfile(name = "Alpha")
        val b = WarpProfile(name = "Beta")
        val c = WarpProfile(name = "Gamma")
        runBlocking { repo.change { WarpData().save(a).save(b).save(c) } }
        await(hasText(a.name))
        compose.onNodeWithText(a.name).performTouchInput { longClick() }
        await(hasContentDescription(str(R.string.warped_move)))
        click(hasText(b.name))
        compose.onNodeWithContentDescription(str(R.string.warped_move)).assertDoesNotExist()
        click(hasContentDescription(str(R.string.move_to_group)))
        val group = hasSetTextAction() and hasAnyAncestor(isDialog())
        await(group)
        compose.onNode(group).performTextReplacement("Office")
        dialogClick(R.string.warped_move)
        compose.waitUntil(5000) { repo.data.value?.profiles?.count { it.group == "Office" } == 2 }
        await(hasText(a.name))
        compose.onNodeWithText(a.name).performTouchInput { longClick() }
        await(hasContentDescription(str(R.string.warped_move)))
        click(hasText(b.name))
        click(hasContentDescription(str(R.string.delete)))
        dialogClick(R.string.delete)
        compose.waitUntil(5000) { repo.data.value?.profiles == listOf(c) }
        assertEquals(c.id, repo.data.value?.defaultProfile?.id)
    }

    @Test
    fun connectionShowsColoAndElapsedTimeAndSurvivesMissingMetadata() = verifyDraft { repo ->
        val profile = WarpProfile(name = "Display")
        runBlocking { repo.change { WarpData().save(profile) } }
        await(hasText(profile.name))
        val app = compose.activity.warped
        try {
            val connected =
                VpnStatus(
                    profile.id,
                    Phase.CONNECTED,
                    1024,
                    2048,
                    ExitLocation.Known("203.0.113.24", "SE", "ARN"),
                    3661,
                )
            app.report(connected)
            await(hasText("ARN"))
            await(hasText("01:01:01", substring = true))
            compose.onNode(hasText("203.0.113.24", substring = true)).assertDoesNotExist()
            app.report(
                connected.copy(
                    exit = ExitLocation.Unavailable,
                    connectedSeconds = 3662,
                    uploaded = 2048,
                    downloaded = 4096,
                ),
            )
            await(hasText("01:01:02", substring = true))
            compose.onNodeWithText("ARN").assertDoesNotExist()
            compose.onNodeWithText(str(R.string.tunnel_state_connected)).assertExists()
            compose.onNodeWithText(profile.name).performTouchInput { longClick() }
            click(hasContentDescription(str(R.string.delete)))
            await(hasText(str(R.string.delete_active_message)))
            assertEquals(profile, runBlocking { repo.read().profiles.single() })
        } finally {
            app.report(VpnStatus())
        }
    }

    @Test
    fun dragOneSelectedRow() = verifyDraft { repo ->
        val rows = listOf("Alpha", "Beta", "Gamma").map { WarpProfile(name = it) }
        runBlocking { repo.change { WarpData(profiles = rows) } }
        await(hasText("Alpha"))
        compose.onNodeWithText("Alpha").performTouchInput { longClick() }
        await(hasContentDescription(str(R.string.warped_move)))
        val node = compose.onNodeWithText("Alpha")
        val distance =
            compose.onNodeWithText("Gamma").fetchSemanticsNode().boundsInRoot.center.y -
                node.fetchSemanticsNode().boundsInRoot.center.y
        node.performTouchInput {
            down(center)
            advanceEventTime(900)
            repeat(12) { moveBy(androidx.compose.ui.geometry.Offset(0f, distance / 12f), 32L) }
            up()
        }
        compose.waitUntil(5000) { repo.data.value?.profiles?.last() == rows.first() }
        assertEquals(listOf(rows[1], rows[2], rows[0]), repo.data.value?.profiles)
    }

    @Test
    fun backValidatesSavesOrDiscardsAndShowsPinnedServer() = verifyDraft { repo ->
        val servers =
            listOf("First", "Second").mapIndexed { i, name ->
                checkNotNull(ShareLink.parse("trojan://demo@127.0.0.1:${i+1}#$name"))
            }
        val source = Subscription("https://example.org", servers, servers.first().id, 123L)
        val profile =
            WarpProfile(
                name = "WARP",
                handshake = Handshake.SUBSCRIPTION,
                subscriptionId = source.id,
                serverId = servers.last().id,
            )
        runBlocking { repo.change { WarpData().put(source).save(profile) } }
        val label = hasText(str(R.string.warped_handshake_prefix) + " Second")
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
        click(hasTestTag("provider-${source.id}"))
        await(hasTestTag("server-page"))
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithContentDescription(str(R.string.settings)).assertDoesNotExist()
        click(
            hasText(str(R.string.warped_test_servers)) or
                hasContentDescription(str(R.string.warped_test_servers)),
        )
        await(hasText(str(R.string.warped_no_response), substring = true))
        val starLabel = str(R.string.warped_favorite)
        compose.onNodeWithText(starLabel).assertDoesNotExist()
        compose.onAllNodesWithContentDescription(starLabel)[1].performTouchInput { longClick() }
        await(hasText(starLabel))
        assertTrue(runBlocking { repo.read() }.subscriptions.single().favorites.isEmpty())
        compose.waitUntil(5000) {
            compose.onAllNodesWithText(starLabel).fetchSemanticsNodes().isEmpty()
        }
        compose.onAllNodesWithContentDescription(starLabel)[1].performClick()
        await(hasContentDescription(str(R.string.warped_unfavorite)))
        val updated = runBlocking { repo.read() }.subscriptions.single()
        assertEquals(setOf(servers.last().id), updated.favorites)
        assertEquals(servers.first().id, updated.selectedId)
        systemBack()
        await(hasContentDescription(str(R.string.settings)))
        click(hasContentDescription(str(R.string.tunnels)))
        click(label)
        chooseProvider()
        chooseSource(updated)
        await(hasContentDescription(str(R.string.warped_unfavorite)))
        assertTrue(
            compose.onNodeWithText("Second").fetchSemanticsNode().boundsInRoot.top <
                compose.onNodeWithText("First").fetchSemanticsNode().boundsInRoot.top,
        )
        click(hasContentDescription(str(R.string.warped_unfavorite)))
        compose.waitUntil(5000) {
            repo.data.value?.subscriptions?.single()?.favorites?.isEmpty() == true
        }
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
        systemBack()
        await(hasContentDescription(str(R.string.settings)))
        compose.onNodeWithText("Node2").assertDoesNotExist()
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
        val server = hasTestTag("handshake-choice")
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(1)
        compose.onNode(server).assertIsDisplayed()
        fun offset() =
            list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        val before = offset()
        assertTrue(before > 0f)
        val unsaved = draftProfile()
        chooseProvider()
        assertEquals(unsaved, draftProfile())
        chooseSource(source)
        assertEquals(unsaved, draftProfile())
        compose.onNodeWithText("Node25").assertIsSelected().assertIsDisplayed()
        compose.onNodeWithTag("server-search").performTextReplacement("Node38")
        compose.activityRule.scenario.recreate()
        await(hasTestTag("server-list"))
        val result = hasText("Node38") and hasAnyAncestor(hasTestTag("server-list"))
        compose.onNode(result).assertIsDisplayed()
        compose.onNodeWithText("Node25").assertDoesNotExist()
        click(hasContentDescription(str(R.string.back)))
        await(hasTestTag("provider-page"))
        assertEquals(unsaved, draftProfile())
        systemBack()
        await(server)
        assertEquals(before, offset(), 0.01f)
        assertEquals(unsaved, draftProfile())
        compose.onNodeWithText("Node25").assertIsDisplayed()
        chooseProvider()
        chooseSource(source)
        compose.onNodeWithTag("server-search").performTextReplacement("Node38")
        click(result)
        await(server)
        assertEquals(before, offset(), 0.01f)
        compose.onNodeWithText("Node38").assertIsDisplayed()
        compose.onNodeWithText(str(R.string.warped_server)).assertDoesNotExist()
        compose.onNodeWithText(str(R.string.warped_subscriptions)).assertDoesNotExist()
        assertEquals(unsaved.copy(serverId = servers[38].id), draftProfile())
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
    fun providerAndServerBackLeaveDirectHandshakeAndIpUntouched() = verifyDraft { repo ->
        val servers =
            listOf("One", "Two").mapIndexed { i, name ->
                checkNotNull(ShareLink.parse("trojan://demo@127.0.0.1:${i+1}#$name"))
            }
        val source = Subscription("https://example.org", servers, servers.first().id, 1L)
        val profile = WarpProfile(name = "Direct test", ip = IpMode.DUAL)
        runBlocking { repo.change { WarpData().put(source).save(profile) } }
        click(hasText(profile.name))
        await(hasTestTag("tunnel_name"))
        chooseProvider()
        assertEquals(profile, draftProfile())
        systemBack()
        await(hasTestTag("handshake-choice"))
        assertEquals(profile, draftProfile())
        chooseProvider()
        chooseSource(source)
        assertEquals(profile, draftProfile())
        systemBack()
        await(hasTestTag("provider-page"))
        assertEquals(profile, draftProfile())
        chooseSource(source)
        click(hasText("Two") and hasAnyAncestor(hasTestTag("server-list")))
        await(hasTestTag("handshake-choice"))
        val selected = draftProfile()
        assertEquals(Handshake.SUBSCRIPTION, selected.handshake)
        assertEquals(source.id, selected.subscriptionId)
        assertEquals(servers.last().id, selected.serverId)
        assertEquals(IpMode.IPV4, selected.ip)
        assertEquals(profile, runBlocking { repo.read().profiles.single() })
        click(hasContentDescription(str(R.string.back)))
        dialogClick(R.string.warped_discard)
        await(hasContentDescription(str(R.string.settings)))
        assertEquals(profile, runBlocking { repo.read().profiles.single() })
        assertEquals(
            servers.first().id,
            runBlocking { repo.read().subscriptions.single().selectedId },
        )
    }

    @Test
    fun psiphonSourceUsesAnInlineFlagAndKeepsOnlyItsRegion() = verifyDraft { repo ->
        val profile = WarpProfile(name = "Tunnel", ip = IpMode.DUAL)
        val direct = WarpProfile(name = "Plain")
        runBlocking { repo.change { WarpData().save(profile).save(direct) } }
        await(hasContentDescription(profile.name))
        click(hasContentDescription(str(R.string.warped_subscriptions)))
        click(hasTestTag("source-add"))
        dialogClick(R.string.warped_add_psiphon)
        compose.onNodeWithTag("psiphon-commit").assertIsNotEnabled()
        dialogClick(R.string.warped_country)
        val name =
            java.util.Locale.GERMANY.getDisplayCountry(
                compose.activity.resources.configuration.locales[0],
            )
        val input = hasSetTextAction() and hasAnyAncestor(isDialog())
        await(input)
        compose.onNode(input).performTextReplacement(name)
        click(hasText(name) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
        click(hasTestTag("psiphon-commit"))
        await(hasTestTag("psiphon-DE"))
        click(hasTestTag("psiphon-entry-DE"))
        click(hasText("Plain") and hasAnyAncestor(isDialog()))
        compose.waitUntil(5000) {
            repo.data.value?.settings?.psiphonEntries?.get("DE") == direct.id
        }
        assertTrue(runBlocking { repo.read().settings.psiphonRegions.contains("DE") })
        click(hasContentDescription(str(R.string.tunnels)))
        click(hasText(profile.name))
        await(hasTestTag("tunnel_name"))
        chooseProvider()
        assertEquals(profile, draftProfile())
        await(hasTestTag("psiphon-entry-DE") and hasText(direct.name))
        click(hasTestTag("psiphon-DE"))
        await(hasTestTag("handshake-choice"))
        val selected = draftProfile()
        assertEquals(Handshake.PSIPHON, selected.handshake)
        assertEquals(IpMode.IPV4, selected.ip)
        assertEquals("DE", selected.region)
        assertNull(selected.subscriptionId)
        assertNull(selected.serverId)
        click(hasText(str(R.string.save)))
        await(hasContentDescription(profile.name))
        val label = str(R.string.warped_handshake_prefix) + " Psiphon"
        await(hasText(label))
        compose.waitUntil(10_000) {
            compose
                .onAllNodesWithTag("handshake-flag", useUnmergedTree = true)
                .fetchSemanticsNodes()
                .size == 1
        }
        val text =
            compose
                .onNodeWithText(label, useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val flag =
            compose
                .onNodeWithTag("handshake-flag", useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue(flag.left >= text.right && flag.height <= text.height)
        assertTrue(kotlin.math.abs(flag.center.y - text.center.y) <= 2f)
        compose.onNodeWithText("DE", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(str(R.string.warped_direct)).assertDoesNotExist()
        val data = runBlocking { repo.read() }
        assertEquals(selected, data.profiles.first())
        assertEquals(direct, data.profiles.last())

        click(hasContentDescription(str(R.string.warped_subscriptions)))
        click(hasContentDescription(str(R.string.warped_delete_psiphon)))
        dialogClick(R.string.delete)
        await(hasText(str(R.string.warped_no_servers)))
        assertTrue(runBlocking { repo.read().settings.psiphonRegions.isEmpty() })
        click(hasContentDescription(str(R.string.tunnels)))
        click(hasText(profile.name))
        await(hasTestTag("tunnel_name"))
        chooseProvider()
        compose.onNodeWithTag("psiphon-DE").assertIsDisplayed()
        systemBack()
        await(hasTestTag("handshake-choice"))
        assertEquals(selected, draftProfile())
    }

    @Test
    fun aboutTabRestoresAfterRecreationAndBackReturnsHome() {
        val about = hasContentDescription(str(R.string.warped_about))
        click(about)
        val version =
            compose.activity.getString(
                R.string.warped_about_version,
                BuildConfig.VERSION_NAME,
                BuildConfig.VERSION_CODE,
            )
        await(hasText(version))
        compose.onNode(about).assertIsSelected()
        compose.onNodeWithText(str(R.string.warped_author_name)).assertIsDisplayed()
        compose.onNodeWithText(str(R.string.warped_author_channel)).performScrollTo()
        val first = compose.onNodeWithText(str(R.string.warped_author_channel))
        val second = compose.onNodeWithText(str(R.string.warped_warp_channel))
        second.performScrollTo()
        assertTrue(
            first.fetchSemanticsNode().boundsInRoot.top <
                second.fetchSemanticsNode().boundsInRoot.top,
        )
        compose.activityRule.scenario.recreate()
        await(hasText(version))
        compose.onNode(about).assertIsSelected()
        systemBack()
        await(hasText(str(R.string.tunnels)))
    }

    @Test
    fun closedTopicsSurviveReloadAndNewTopicsStartVisible() {
        val app = compose.activity.warped
        val file = "test-notices-${java.util.UUID.randomUUID()}"
        try {
            val preferences = app.getSharedPreferences(file, android.content.Context.MODE_PRIVATE)
            val old = NoticeDismissals(preferences)
            assertEquals(InfoTopic.entries.size, InfoTopic.entries.map { it.key }.toSet().size)
            val handshake = InfoTopic.HANDSHAKE.key
            val entry = InfoTopic.PROFILE_ENTRY.key
            val subscription = InfoTopic.SUBSCRIPTION_ENTRY.key
            assertFalse(handshake in old)
            old.dismiss(handshake)
            old.dismiss(handshake)
            val afterUpdate = NoticeDismissals(preferences)
            assertTrue(handshake in afterUpdate)
            assertFalse(entry in afterUpdate)
            assertFalse(subscription in afterUpdate)
            afterUpdate.dismiss(entry)
            val restarted = NoticeDismissals(preferences)
            assertTrue(handshake in restarted)
            assertTrue(entry in restarted)
            assertFalse(subscription in restarted)
            assertFalse("new_feature" in restarted)
        } finally {
            app.deleteSharedPreferences(file)
        }
    }

    @Test
    fun readableSubscriptionLinkPresetsAndDismissibleNotice() = verifyDraft { repo ->
        val server = checkNotNull(ShareLink.parse("trojan://demo@127.0.0.1:1#Test"))
        val source =
            Subscription(
                "https://raw.githubusercontent.com/example/demo/main/list",
                listOf(server),
                null,
                1L,
            )
        val tunnel =
            WarpProfile(
                name = "WARP",
                handshake = Handshake.SUBSCRIPTION,
                subscriptionId = source.id,
                serverId = server.id,
            )
        runBlocking { repo.change { WarpData().put(source).save(tunnel) } }
        click(hasContentDescription(str(R.string.warped_subscriptions)))
        await(hasText("example/demo", substring = true))
        val hint = str(R.string.warped_handshake_only)
        if (InfoTopic.HANDSHAKE.key !in compose.activity.warped.dismissedNotices) {
            click(hasContentDescription(str(R.string.warped_close)))
        }
        compose.onNodeWithText(hint).assertDoesNotExist()
        compose.activityRule.scenario.recreate()
        await(hasText("example/demo", substring = true))
        compose.onNodeWithText(hint).assertDoesNotExist()
        click(hasTestTag("source-add"))
        dialogClick(R.string.warped_preset_sources)
        await(hasText("roosterkid/openproxylist"))
        dialogClick(R.string.cancel)
        click(hasTestTag("source-add"))
        dialogClick(R.string.warped_add_subscription)
        val link = "https://example.org/subscription"
        val field = hasTestTag("warped_source")
        await(field)
        compose.onNodeWithText(hint).assertDoesNotExist()
        compose.onNode(field).performTextReplacement(link)
        compose.onNode(field).assert(hasText(link))
        compose.onNode(field).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Password))
        dialogClick(R.string.cancel)
        click(hasContentDescription(str(R.string.tunnels)))
        click(hasText(tunnel.name))
        await(hasTestTag("handshake-choice"))
        compose.onNodeWithText(hint).assertDoesNotExist()
        chooseProvider()
        await(hasTestTag("provider-${source.id}"))
        compose.onNodeWithText(hint).assertDoesNotExist()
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
