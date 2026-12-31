package org.openwarpkit.warped

import androidx.compose.ui.semantics.SemanticsActions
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
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.subscription.ShareLink
import org.openwarpkit.warped.subscription.Subscription

@RunWith(AndroidJUnit4::class)
class OfflineEntrySettingsTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun isolatedOnly() {
            assumeTrue(
                InstrumentationRegistry.getArguments().getString("warpedOfflineEntries") == "true",
            )
            val target = InstrumentationRegistry.getInstrumentation().targetContext
            check(target.packageName == "org.openwarpkit.warped.debug")
            requireOfflineEmulator(target)
        }
    }

    private fun str(id: Int) = compose.activity.getString(id)

    private fun await(m: SemanticsMatcher) {
        compose.waitUntil(12_000) { compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun click(m: SemanticsMatcher) {
        await(m)
        compose.onNode(m).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun row(tag: String) {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag(tag))
        click(hasTestTag(tag))
    }

    @Test
    fun entryChoiceRejectsRecursionAndSavesBothScopesSeparately() {
        val repo = compose.activity.warped.repository
        val initial = runBlocking { repo.read() }
        check(!initial.settings.autoConnect && !compose.activity.warped.serviceRunning)
        val server = checkNotNull(ShareLink.parse("trojan://example@127.0.0.1:1#Demo"))
        val source = Subscription(null, listOf(server), server.id, 0)
        val main =
            WarpProfile(
                name = "Primary",
                handshake = Handshake.SUBSCRIPTION,
                subscriptionId = source.id,
                serverId = server.id,
            )
        val permanent = WarpProfile(name = "Permanent")
        val temporary = WarpProfile(name = "Temporary")
        val current = WarpData().put(source).save(main).save(permanent).save(temporary)
        try {
            runBlocking { repo.change { current } }
            click(hasText(main.name))
            await(hasTestTag("tunnel_name"))
            row("profile-entry")
            compose.onNode(hasText(main.name) and hasAnyAncestor(isDialog())).assertDoesNotExist()
            click(hasText(permanent.name) and hasAnyAncestor(isDialog()))
            await(hasText(str(R.string.warped_entry_hint)))
            click(hasText(str(R.string.save)) and isEnabled())
            compose.waitUntil(10_000) {
                repo.data.value?.defaultProfile?.entryProfileId == permanent.id
            }
            click(hasContentDescription(str(R.string.warped_subscriptions)))
            val sourceTag = "subscription-entry-" + source.id
            await(hasTestTag(sourceTag))
            row(sourceTag)
            click(hasText(main.name) and hasAnyAncestor(isDialog()))
            await(hasText(str(R.string.warped_entry_cycle)))
            assertNull(repo.data.value?.subscriptions?.single()?.entryProfileId)
            row(sourceTag)
            click(hasText(temporary.name) and hasAnyAncestor(isDialog()))
            await(hasText(str(R.string.warped_subscription_entry_hint)))
            val after = runBlocking { repo.read() }
            assertEquals(permanent.id, after.defaultProfile?.entryProfileId)
            assertEquals(temporary.id, after.subscriptions.single().entryProfileId)
            click(hasContentDescription(str(R.string.tunnels)))
            click(hasText(main.name))
            await(hasTestTag("tunnel_name"))
            row("handshake-choice")
            click(hasText(str(R.string.warped_choose_server)) and hasAnyAncestor(isDialog()))
            await(hasTestTag("provider-page"))
            await(hasTestTag(sourceTag) and hasText(temporary.name))
            row(sourceTag)
            click(hasText(str(R.string.warped_no_entry)) and hasAnyAncestor(isDialog()))
            compose.waitUntil(10_000) {
                repo.data.value?.subscriptions?.single()?.entryProfileId == null
            }
            assertEquals(permanent.id, repo.data.value?.defaultProfile?.entryProfileId)
        } finally {
            runBlocking { repo.change { initial } }
        }
    }

    @Test
    fun diagnosticsRemainReadableAndCanBeCleared() {
        val log = compose.activity.warped.log
        log.clear()
        try {
            click(hasContentDescription(str(R.string.settings)))
            await(hasText(str(R.string.warped_log)))
            click(hasText(str(R.string.warped_log)))
            await(hasText(str(R.string.warped_log_empty)))
            compose.onNodeWithContentDescription(str(R.string.warped_log_copy)).assertIsNotEnabled()
            log.add("CORE_NO_ENDPOINT")
            await(hasText(str(R.string.warped_no_endpoint)))
            compose.onNodeWithText("CORE_NO_ENDPOINT").assertIsDisplayed()
            compose.onNodeWithContentDescription(str(R.string.warped_log_copy)).assertIsEnabled()
            click(hasContentDescription(str(R.string.clear)))
            await(hasText(str(R.string.warped_log_empty)))
            assertTrue(log.export().isEmpty())
            click(hasContentDescription(str(R.string.back)))
            await(hasText(str(R.string.splt_tunneling)))
        } finally {
            log.clear()
        }
    }
}
