package org.openwarpkit.warped.ui

import org.junit.Assert.*
import org.junit.Test
import org.openwarpkit.warped.model.DnsCatalog
import org.openwarpkit.warped.model.DnsProvider
import org.openwarpkit.warped.model.ProfileError
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.WarpedState
import org.openwarpkit.warped.model.dohUrl

class DnsEditorTest {
    private val original = WarpProfile(name = "Test")
    private val encrypted = DnsCatalog.providers.first { it.encrypted }
    private val raw = DnsCatalog.providers.first { it.label == "8.8.8.8" }
    private val state = WarpedState(profiles = listOf(original))

    private fun ProfileDraft.choose(provider: DnsProvider?) {
        profile = profile.copy(dns = dnsEditor.select(provider, profile.dns))
    }

    @Test
    fun reselectingDefaultDoesNotMarkTheDraftAsEdited() {
        val draft = ProfileDraft(original, dnsOnly = true)
        assertFalse(draft.dnsEditor.custom)
        draft.choose(raw)
        assertTrue(draft.dirty)
        draft.choose(DnsCatalog.find(""))
        assertFalse(draft.dirty)
        assertEquals(original, draft.candidate())
    }

    @Test
    fun customDraftSurvivesPresetSwitchesInBothEditors() {
        for (dnsOnly in listOf(false, true)) {
            val draft = ProfileDraft(original, dnsOnly)
            draft.choose(null)
            assertTrue(draft.dnsEditor.custom)
            assertEquals(ProfileError.DNS, draft.error(state))
            val input = "https://example.org:8443/dns-query"
            draft.profile = draft.profile.copy(dns = input)
            draft.choose(raw)
            assertFalse(draft.dnsEditor.custom)
            assertEquals(raw.value, draft.profile.dns)
            draft.choose(encrypted)
            assertEquals(encrypted.value, draft.candidate().dohUrl())
            draft.choose(null)
            assertTrue(draft.dnsEditor.custom)
            assertEquals(input, draft.profile.dns)
            assertNull(draft.error(state))
            assertEquals(original.copy(dns = input), draft.candidate())
        }
    }

    @Test
    fun oldManualInputIsRecoverableEvenWithAnUnfinishedValue() {
        val profile = original.copy(dns = "192.0.2.10")
        val draft = ProfileDraft(profile, true)
        assertTrue(draft.dnsEditor.custom)
        draft.choose(encrypted)
        draft.choose(null)
        assertEquals(profile, draft.candidate())
        draft.profile = draft.profile.copy(dns = "192.0.2.10,")
        draft.choose(raw)
        draft.choose(null)
        assertEquals("192.0.2.10,", draft.profile.dns)
        assertEquals(ProfileError.DNS, draft.error(state))
    }
}
