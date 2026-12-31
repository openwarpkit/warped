package org.openwarpkit.warped.ui

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.openwarpkit.warped.model.*
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.subscription.*
import org.openwarpkit.warped.vpn.*

class ProfileActionsTest {
    private val a = WarpProfile(name = "A")
    private val b = WarpProfile(name = "B")
    private val c = WarpProfile(name = "C")
    private val original = WarpData().save(a).save(b).save(c)
    private val servers =
        (0..5).map { SubscriptionServer(it.toString(), "node$it", "trojan", "link$it") }
    private val source =
        Subscription("https://raw.githubusercontent.com/owner/project/main/list", servers, null, 1L)

    @Test
    fun legacyPresetsBecomeEditableOnlyInTheFullEditor() {
        val old = a.copy(protocol = Protocol.WIREGUARD, noise = Noise.FIREWALL)
        assertEquals(old, ProfileDraft(old, true).candidate())
        assertEquals(old, ProfileDraft(old, false, manualAvailable = false).candidate())
        val draft = ProfileDraft(old, false)
        assertFalse(draft.dirty)
        assertEquals(Noise.MANUAL, draft.profile.noise)
        assertEquals(7, draft.profile.manual.jc)
        assertTrue(draft.profile.manual.i1.isNotBlank())
        val custom = old.copy(manual = ManualSettings(i3 = "<r 6>"))
        assertEquals(custom.manual, ProfileDraft(custom, false).profile.manual)
        val disabled = old.copy(noise = Noise.OFF)
        assertEquals(disabled, ProfileDraft(disabled, false).candidate())
    }

    @Test
    fun renamingALegacyProfileDoesNotApplyGeneratedNoiseSettings() {
        val saved = a.copy(protocol = Protocol.WIREGUARD, noise = Noise.FIREWALL)
        val draft = ProfileDraft(saved, false)
        draft.profile = draft.profile.copy(name = "Office", group = "Work")
        draft.populateEndpoints()
        assertEquals(saved.copy(name = "Office", group = "Work"), draft.candidate())
        draft.count = "9"
        assertEquals(Noise.MANUAL, draft.candidate().noise)
        assertEquals(9, draft.candidate().manual.jc)
    }

    @Test
    fun newEndpointChangesOnlyWhenRequestedAndCannotPersistBlank() {
        val draft = ProfileDraft(null, false, existing = listOf(WarpProfile(name = "WARP")))
        assertEquals("WARP 2", draft.profile.name)
        val old = draft.candidate()
        assertEquals(old, draft.candidate())
        draft.setEndpoint("203.0.113.10:443", false)
        draft.populateEndpoints()
        assertFalse(draft.profile.generatedEndpoint)
        assertEquals("203.0.113.10:443", draft.profile.endpoint)
        draft.setEndpoint("", false)
        draft.populateEndpoints()
        assertTrue(draft.profile.generatedEndpoint)
        assertTrue(draft.profile.endpoint.isNotEmpty())
        val new = draft.candidate()
        val reopened = ProfileDraft(new, false)
        assertEquals(new, reopened.candidate())
        reopened.changeEndpoint()
        assertNotEquals(new.endpoint, reopened.candidate().endpoint)
    }

    @Test
    fun selectingSubscriptionKeepsDirectPeerAndHonorsManualAndRotatedAddresses() {
        val draft = ProfileDraft(null, false)
        val direct = draft.profile.endpoint
        check(draft.selectServer(source, servers.first()))
        assertEquals(MASQUE_HANDOFF_PEER, draft.profile.preferredEndpoint)
        draft.selectHandshake(Handshake.DIRECT)
        assertEquals(direct, draft.profile.preferredEndpoint)
        check(draft.selectServer(source, servers.first()))
        draft.changeEndpoint()
        assertFalse(draft.profile.generatedEndpoint)
        assertEquals(draft.profile.endpoint, draft.profile.preferredEndpoint)
        assertNotEquals(MASQUE_HANDOFF_PEER, draft.profile.preferredEndpoint)
        draft.setEndpoint("192.0.2.1:443", false)
        assertEquals("192.0.2.1:443", draft.profile.preferredEndpoint)
    }

    @Test
    fun bulkActionsKeepReferencesAndDefaultConsistent() {
        val moved = original.moveProfile(a.id, c.id)
        assertEquals(listOf(b, c, a), moved.profiles)
        val selected = setOf(a.id, c.id)
        val grouped = moved.groupProfiles(selected, " Work ")
        assertEquals(listOf("", "Work", "Work"), grouped.profiles.map { it.group })
        val remaining = grouped.removeProfiles(selected)
        assertEquals(listOf(b), remaining.profiles)
        assertEquals(b.id, remaining.settings.defaultId)
        assertNull(remaining.removeProfiles(setOf(b.id)).settings.defaultId)
        assertThrows(IllegalArgumentException::class.java) {
            original.put(source.copy(entryProfileId = a.id)).removeProfiles(selected)
        }
    }

    @Test
    fun favoritesSortIndependentlyOfPingAndPersistAcrossReopen() {
        val saved = source.toggleFavorite("1").toggleFavorite("3")
        val loaded = Json.decodeFromString<Subscription>(Json.encodeToString(saved))
        val delays = mutableMapOf<String, Int?>("0" to null, "2" to 14, "1" to 50)
        assertEquals(
            listOf("1", "3", "2", "4", "5", "0"),
            servers.ranked(loaded.favorites, delays).map { it.id },
        )
        delays["3"] = 20
        delays["5"] = 3
        assertEquals(
            listOf("3", "1", "5", "2", "4", "0"),
            servers.ranked(loaded.favorites, delays).map { it.id },
        )
        assertEquals(setOf("3"), loaded.toggleFavorite("1").favorites)
        assertNull(loaded.selectedId)
    }

    @Test
    fun presetLimitAppliesOnRefreshAndDoesNotLimitManualImports() = runBlocking {
        val links = (1..215).map { "trojan://demo@server.example.org:$it#node$it" }
        var body = (listOf("bad") + links.first() + links).joinToString("\n")
        val importer = SubscriptionImporter { body }
        val preset = importer.importSource(presetUrls.single(), preset = true)
        assertEquals(200, preset.servers.size)
        assertEquals(215, importer.importSource(presetUrls.single()).servers.size)
        val first = preset.servers.first().id
        val second = preset.servers[1].id
        body = links.drop(1).joinToString("\n")
        val refreshed = importer.refresh(preset.toggleFavorite(first).toggleFavorite(second))
        assertEquals(200, refreshed.servers.size)
        assertEquals(setOf(second), refreshed.favorites)
    }

    @Test
    fun sourceNamesDoNotExposeSubscriptionQueryOrFile() {
        val other = source.copy(id = "other", url = source.url + "-secret?token=secret")
        val sources = listOf(source, other)
        assertEquals("owner/project", source.displayName(sources))
        assertEquals("owner/project (2)", other.displayName(sources))
        assertEquals("example.org", publicSourceName("https://example.org/hidden?token=secret"))
    }

    @Test
    fun psiphonAndSubscriptionEntryAreTemporaryAndPreservePermanentEntry() {
        val profile = c.copy(handshake = Handshake.PSIPHON, region = "DE", entryProfileId = a.id)
        val data = original.save(profile).withPsiphonEntry("DE", b.id)
        val plan = data.entryPlan(profile)
        assertEquals(a.id, plan.permanentId)
        assertEquals(b.id, plan.temporaryId)
        assertThrows(EntryException::class.java) { data.withPsiphonEntry("DE", c.id) }
        assertThrows(IllegalArgumentException::class.java) { data.removeProfile(b.id) }
        val provider = original.put(source).withSubscriptionEntry(source.id, b.id)
        val subscription =
            c.copy(
                handshake = Handshake.SUBSCRIPTION,
                subscriptionId = source.id,
                serverId = "2",
                entryProfileId = a.id,
            )
        assertEquals(b.id, provider.entryPlan(subscription).temporaryId)
        assertEquals(a.id, provider.entryPlan(subscription).permanentId)
    }
}
