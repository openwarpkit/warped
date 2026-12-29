package org.openwarpkit.warped.ui

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openwarpkit.warped.model.Carrier
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.ImportedSource
import org.openwarpkit.warped.model.IpMode
import org.openwarpkit.warped.model.ManualSettings
import org.openwarpkit.warped.model.Noise
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.ProfileError
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.WarpedState
import org.openwarpkit.warped.subscription.Subscription
import org.openwarpkit.warped.subscription.SubscriptionServer

class ProfileDraftTest {
    private val profile = WarpProfile(name = "WARP")
    private val state = WarpedState(manualAvailable = true)
    private val source =
        Subscription(
            url = "https://example.org/hidden?token=example#fragment",
            servers = listOf(SubscriptionServer("selected", "First", "vless", "hidden")),
            selectedId = "selected",
            updatedAt = 1L,
        )

    @Test
    fun initialProfileHasAnEditableDefaultOnlyOnFirstCreation() {
        val first = ProfileDraft(null, false, firstProfile = true)
        assertEquals("WARP", first.candidate().name)
        assertFalse(first.dirty)
        assertNull(first.error(state))
        first.profile = first.profile.copy(name = "")
        assertTrue(first.dirty)
        assertEquals(ProfileError.NAME, first.error(state))
        assertEquals("", ProfileDraft(null, false).profile.name)
    }

    @Test
    fun newDraftRequiresUniqueNameWhileExistingMayKeepItsName() {
        val draft = ProfileDraft(null, false)
        assertFalse(draft.dirty)
        assertEquals(ProfileError.NAME, draft.error(state))
        draft.profile = draft.profile.copy(name = "  wArP ", group = "  Home  ")
        assertTrue(draft.dirty)
        val populated = state.copy(profiles = listOf(profile))
        assertEquals(ProfileError.NAME, draft.error(populated))
        assertEquals("Home", draft.candidate().group)
        assertNull(ProfileDraft(profile, true).error(populated))
    }

    @Test
    fun temporaryHandoffForcesIpv4AndRestoresPreviousAddressFamily() {
        for (protocol in listOf(Protocol.MASQUE_H3, Protocol.MIM, Protocol.GOOL)) {
            val draft = ProfileDraft(profile.copy(protocol = protocol, ip = IpMode.DUAL), false)
            draft.selectHandshake(Handshake.PROXY)
            assertEquals(IpMode.IPV4, draft.profile.ip)
            assertEquals(ProfileError.PROXY, draft.error(state))
            draft.proxy.setTextAndPlaceCursorAtEnd("socks5://127.0.0.1:1080")
            assertNull(draft.error(state))
            draft.selectHandshake(Handshake.PSIPHON)
            draft.profile = draft.profile.copy(region = "de")
            assertEquals("DE", draft.candidate().region)
            assertEquals("", draft.candidate().proxyUrl)
            draft.selectHandshake(Handshake.DIRECT)
            assertEquals(IpMode.DUAL, draft.profile.ip)
            assertEquals("", draft.candidate().region)
            assertFalse(draft.dirty)
            draft.selectHandshake(Handshake.PROXY)
            assertTrue(draft.dirty)
            assertEquals("socks5://127.0.0.1:1080", draft.candidate().proxyUrl)
        }
    }

    @Test
    fun returningToDirectPreservesActualEditsAndValidation() {
        val initial = profile.copy(ip = IpMode.DUAL)
        val draft = ProfileDraft(initial, false)
        draft.selectHandshake(Handshake.PSIPHON)
        draft.profile = draft.profile.copy(region = "DE", name = "")
        draft.selectHandshake(Handshake.DIRECT)
        assertTrue(draft.dirty)
        assertEquals(ProfileError.NAME, draft.error(state))
        draft.profile = draft.profile.copy(name = initial.name)
        assertFalse(draft.dirty)
        assertNull(draft.error(state))
        draft.profile = draft.profile.copy(endpoint = "invalid")
        assertTrue(draft.dirty)
        assertEquals(ProfileError.ENDPOINT, draft.error(state))
        draft.profile = draft.profile.copy(endpoint = "", dns = "1.1.1.1")
        assertTrue(draft.dirty)
        assertNull(draft.error(state))
    }

    @Test
    fun changingASavedHandshakeOrHttp2RegionRemainsDirty() {
        val assisted =
            ProfileDraft(profile.copy(handshake = Handshake.PSIPHON, region = "DE"), false)
        assisted.selectHandshake(Handshake.DIRECT)
        assertTrue(assisted.dirty)
        val carrier =
            ProfileDraft(
                profile.copy(
                    protocol = Protocol.MASQUE_H2,
                    carrier = Carrier.PSIPHON,
                    region = "DE",
                ),
                false,
            )
        carrier.profile = carrier.profile.copy(region = "GB")
        assertTrue(carrier.dirty)
        assertEquals("GB", carrier.candidate().region)
    }

    @Test
    fun changingTransportClearsIncompatibleFieldsButPreservesEditableManualDraft() {
        val draft = ProfileDraft(profile.copy(protocol = Protocol.WIREGUARD), false)
        draft.profile = draft.profile.copy(noise = Noise.MANUAL)
        val preset = ManualSettings(jc = 12, jmin = 25, jmax = 50, i2 = "<r 16>")
        draft.usePreset("custom", preset)
        assertEquals(ProfileError.NOISE, draft.error(state.copy(manualAvailable = false)))
        draft.selectProtocol(Protocol.GOOL)
        draft.profile =
            draft.profile.copy(
                innerEndpoint = "192.0.2.1:1234",
                nat64 = "off",
                sni = "example.org",
                ech = true,
                verifyCertificate = true,
            )
        assertTrue(draft.selectServer(source, source.servers.single()))
        assertEquals(Noise.OFF, draft.candidate().noise)
        draft.selectProtocol(Protocol.MASQUE_H2)
        draft.profile = draft.profile.copy(carrier = Carrier.TOR)
        assertEquals(Handshake.DIRECT, draft.candidate().handshake)
        assertNull(draft.candidate().subscriptionId)
        assertNull(draft.candidate().serverId)
        assertEquals("", draft.candidate().innerEndpoint)
        assertEquals("", draft.candidate().nat64)
        draft.selectProtocol(Protocol.WIREGUARD)
        val restored = draft.candidate()
        assertEquals(Noise.MANUAL, restored.noise)
        assertEquals(preset, restored.manual)
        assertEquals(Carrier.DIRECT, restored.carrier)
        assertEquals("", restored.sni)
        assertFalse(restored.ech)
        assertFalse(restored.verifyCertificate)
        assertNull(draft.error(state))
        draft.selectProtocol(Protocol.GOOL_CLASSIC)
        assertEquals(Noise.MANUAL, draft.candidate().noise)
        assertEquals(preset, draft.candidate().manual)
        assertNull(draft.error(state))
        draft.selectProtocol(Protocol.MIM)
        assertEquals(Noise.OFF, draft.candidate().noise)
    }

    @Test
    fun staleSubscriptionCannotBindAnotherNodeOrFallBackToDirect() {
        val draft = ProfileDraft(profile, false)
        assertTrue(draft.selectServer(source, source.servers.single()))
        assertEquals("example.org", source.publicName())
        assertEquals("selected", draft.candidate().serverId)
        assertNull(draft.error(state.copy(subscriptions = listOf(source))))
        val missing = source.copy(servers = emptyList(), selectedId = null)
        assertEquals(ProfileError.SERVER, draft.error(state.copy(subscriptions = listOf(missing))))
        assertEquals(ProfileError.SERVER, draft.error(state))
        assertEquals(Handshake.SUBSCRIPTION, draft.candidate().handshake)
        assertEquals("First", source.copy(url = null).publicName())
    }

    @Test
    fun invalidManualFieldsAreNotReplacedByDefaults() {
        val draft =
            ProfileDraft(profile.copy(protocol = Protocol.WIREGUARD, noise = Noise.MANUAL), false)
        draft.count = ""
        assertEquals(ProfileError.NOISE, draft.error(state))
        draft.count = "4"
        draft.minimum = "200"
        draft.maximum = "100"
        assertEquals(ProfileError.SIZE, draft.error(state))
        draft.maximum = "2049"
        assertEquals(ProfileError.NOISE, draft.error(state))
        draft.maximum = "250"
        draft.profile = draft.profile.copy(manual = draft.profile.manual.copy(i5 = "not-cps"))
        assertEquals(ProfileError.NOISE, draft.error(state))
        draft.usePreset(null, ManualSettings())
        assertNull(draft.error(state))
        assertFalse(draft.dirty)
    }

    @Test
    fun hiddenSettingsSurviveEditsAndCredentialsAreStillValidated() {
        val existing =
            profile.copy(
                team = "example",
                accessToken = "before",
                ech = true,
                verifyCertificate = true,
            )
        val draft = ProfileDraft(existing, false)
        assertFalse(draft.dirty)
        draft.profile = draft.profile.copy(sni = "gateway.example.org")
        assertTrue(draft.dirty)
        assertEquals(existing.copy(sni = "gateway.example.org"), draft.candidate())
        draft.selectProtocol(Protocol.MASQUE_H2)
        assertEquals(
            existing.copy(sni = "gateway.example.org", protocol = Protocol.MASQUE_H2),
            draft.candidate(),
        )
        draft.profile = draft.profile.copy(accessToken = "updated")
        assertEquals("updated", draft.candidate().accessToken)
        assertFalse(draft.candidate().toString().contains("updated"))
        draft.profile = draft.profile.copy(accessToken = "")
        assertEquals(ProfileError.ADVANCED, draft.error(state))
    }

    @Test
    fun creationStartsInTheSelectedFamilyAndOffersOnlyMasqueHttpVersions() {
        val masque =
            ProfileDraft(null, false, firstProfile = true, initialProtocol = Protocol.MASQUE_H3)
        val wg =
            ProfileDraft(null, false, firstProfile = true, initialProtocol = Protocol.WIREGUARD)
        assertEquals(listOf(Protocol.MASQUE_H3, Protocol.MASQUE_H2), httpProtocols)
        assertEquals(Protocol.MASQUE_H3, masque.candidate().protocol)
        assertEquals(Protocol.WIREGUARD, wg.candidate().protocol)
        assertFalse(wg.candidate().noise == Noise.OFF)
        for (draft in listOf(masque, wg)) {
            assertTrue(draft.isNew)
            assertFalse(draft.dirty)
            assertNull(draft.error(state))
        }
        val original = profile.copy(protocol = Protocol.MIM, innerEndpoint = "192.0.2.6:2408")
        assertEquals(
            original,
            ProfileDraft(original, false, initialProtocol = Protocol.WIREGUARD).candidate(),
        )
    }

    @Test
    fun wireGuardLabelDependsOnTheActiveObfuscationSetting() {
        val wg = profile.copy(protocol = Protocol.WIREGUARD)
        for (noise in Noise.entries) {
            val expected = if (noise == Noise.OFF) "WireGuard" else "AmneziaWG"
            assertEquals(expected, wg.copy(noise = noise).protocolLabel("AmneziaWG"))
        }
        assertEquals("MASQUE HTTP/3", profile.protocolLabel("AmneziaWG"))
    }

    @Test
    fun flagsAreLimitedToTheSelectedPsiphonRoute() {
        val direct = profile.copy(region = "DE")
        val helper = direct.copy(handshake = Handshake.PSIPHON)
        val carrier = direct.copy(protocol = Protocol.MASQUE_H2, carrier = Carrier.PSIPHON)
        assertNull(direct.psiphonCountry)
        assertNull(direct.copy(handshake = Handshake.PROXY).psiphonCountry)
        assertEquals("DE", helper.psiphonCountry)
        assertEquals("DE", carrier.psiphonCountry)
        assertNull(carrier.copy(carrier = Carrier.TOR).psiphonCountry)
        assertNull(carrier.copy(region = "").psiphonCountry)
    }

    @Test
    fun serverLabelsUseOnlyThePublicHostAndPinnedServer() {
        val pinned =
            profile.copy(
                handshake = Handshake.SUBSCRIPTION,
                subscriptionId = source.id,
                serverId = source.selectedId,
            )
        val selected = state.copy(subscriptions = listOf(source))
        assertEquals("example.org • First", pinned.handshakeServerLabel(selected))
        val single = state.copy(subscriptions = listOf(source.copy(url = null)))
        assertEquals("First", pinned.handshakeServerLabel(single))
        assertNull(pinned.copy(serverId = "missing").handshakeServerLabel(selected))
        assertNull(pinned.handshakeServerLabel(state))
    }

    @Test
    fun onlyAnExplicitValidServerSelectionChangesTheHandshakeAndPinsIpv4() {
        val initial = profile.copy(ip = IpMode.DUAL)
        val draft = ProfileDraft(initial, false)
        val other = source.servers.first().copy(id = "other", name = "Another")
        assertFalse(draft.selectServer(source, other))
        assertFalse(draft.dirty)
        assertEquals(initial, draft.candidate())
        val provider = source.copy(servers = source.servers + other)
        assertTrue(draft.selectServer(provider, other))
        val selected = draft.candidate()
        assertEquals(Handshake.SUBSCRIPTION, selected.handshake)
        assertEquals(provider.id, selected.subscriptionId)
        assertEquals(other.id, selected.serverId)
        assertEquals(IpMode.IPV4, selected.ip)
        assertFalse(draft.selectServer(source, other))
        assertEquals(selected, draft.candidate())
        draft.selectHandshake(Handshake.DIRECT)
        assertEquals(initial, draft.candidate())
        assertFalse(draft.dirty)
        val wg = ProfileDraft(initial.copy(protocol = Protocol.WIREGUARD), false)
        assertFalse(wg.selectServer(provider, other))
        assertFalse(wg.dirty)
    }

    @Test
    fun importResultsAreScopedToNewSuccessfulImports() {
        val first = ImportedSource(source.id, 1)
        val before = state.copy(subscriptions = listOf(source), lastImported = first)
        val draft = SubscriptionDraft()
        assertNull(draft.result(before))
        draft.begin(first)
        val refreshed = before.copy(subscriptions = listOf(source.copy(updatedAt = 2)))
        assertNull(draft.result(refreshed))
        val incoming = source.copy(id = "next", updatedAt = 3)
        val completed = refreshed.copy(lastImported = ImportedSource(incoming.id, 2))
        assertNull(draft.result(completed))
        assertEquals(
            incoming,
            draft.result(completed.copy(subscriptions = refreshed.subscriptions + incoming)),
        )
        assertNull(SubscriptionDraft().result(completed))
    }

    @Test
    fun unsafeServerLabelDoesNotRevealSourceData() {
        val server =
            SubscriptionServer(
                id = "redacted",
                name = "https://private.example.org/link?token=secret",
                protocol = "trojan",
                link = "trojan://secret@proxy.example.org:443#alias",
            )
        assertEquals("proxy.example.org", server.publicName())
        assertEquals("Work", server.copy(name = "Work").publicName())
    }

    @Test
    fun permissionRefusalAndFailedSessionAllowImmediateRetry() {
        val afterDenial = state.copy(errorRes = 1)
        val failed = afterDenial.copy(activeId = profile.id, phase = Phase.FAILED)
        for (status in listOf(afterDenial, failed)) {
            val control = profile.control(status)
            assertFalse(control.checked)
            assertTrue(control.enabled)
            assertNull(control.issue)
        }
    }

    @Test
    fun staleSourcePreventsConnectionButNeverDisconnection() {
        val stale =
            profile.copy(
                handshake = Handshake.SUBSCRIPTION,
                subscriptionId = source.id,
                serverId = source.selectedId,
            )
        assertEquals(TunnelIssue.MISSING_SERVER, stale.control(state).issue)
        assertFalse(stale.control(state).enabled)
        assertTrue(stale.control(state.copy(subscriptions = listOf(source))).enabled)
        for (phase in listOf(Phase.STARTING, Phase.CONNECTED, Phase.RECONNECTING)) {
            val running = state.copy(activeId = stale.id, phase = phase, busy = true)
            assertTrue(stale.control(running).checked)
            assertTrue(stale.control(running).enabled)
            assertFalse(stale.copy(id = "other").control(running).checked)
            assertFalse(stale.copy(id = "other").control(running).enabled)
        }
    }
}
