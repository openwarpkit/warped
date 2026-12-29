package org.openwarpkit.warped.ui

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openwarpkit.warped.model.Carrier
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.IpMode
import org.openwarpkit.warped.model.ManualSettings
import org.openwarpkit.warped.model.Noise
import org.openwarpkit.warped.model.ProfileError
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.WarpedState
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.subscription.Subscription
import org.openwarpkit.warped.subscription.SubscriptionServer

class ProfileModesTest {
    private val state = WarpedState(manualAvailable = true)
    private val original =
        WarpProfile(
            name = "WARP",
            protocol = Protocol.GOOL,
            endpoint = "192.0.2.5:443",
            innerEndpoint = "192.0.2.6:2408",
            nat64 = "off",
            sni = "edge.example.org",
            verifyCertificate = true,
            ech = true,
            handshake = Handshake.PSIPHON,
            region = "DE",
        )

    private fun reopen(draft: ProfileDraft): WarpProfile {
        assertNull(draft.error(state))
        val saved = WarpData().save(draft.candidate())
        val restored = Json.decodeFromString<WarpData>(Json.encodeToString(saved))
        val reopened = ProfileDraft(restored.profiles.single(), false)
        assertFalse(reopened.dirty)
        assertEquals(draft.candidate(), reopened.candidate())
        return reopened.candidate()
    }

    @Test
    fun http2CarrierAndHttp3HandshakeHaveIndependentRegionDrafts() {
        val draft = ProfileDraft(original, false)
        draft.selectProtocol(Protocol.MASQUE_H2)
        draft.profile = draft.profile.copy(carrier = Carrier.PSIPHON)
        assertEquals("", draft.profile.region)
        assertEquals("", reopen(draft).region)
        draft.profile = draft.profile.copy(region = "XYZ")
        assertEquals(ProfileError.REGION, draft.error(state))
        draft.profile = draft.profile.copy(region = "gb")
        assertEquals("GB", reopen(draft).region)
        draft.selectProtocol(Protocol.MASQUE_H3)
        assertEquals("DE", draft.profile.region)
        draft.selectHandshake(Handshake.DIRECT)
        assertEquals("", reopen(draft).region)
        draft.selectProtocol(Protocol.MASQUE_H2)
        assertEquals("GB", reopen(draft).region)
        for (carrier in listOf(Carrier.TOR, Carrier.DIRECT)) {
            draft.profile = draft.profile.copy(carrier = carrier)
            assertEquals("", reopen(draft).region)
        }
        draft.profile = draft.profile.copy(carrier = Carrier.PSIPHON, region = "")
        draft.selectProtocol(Protocol.GOOL)
        draft.selectHandshake(Handshake.PSIPHON)
        assertEquals("DE", reopen(draft).region)
        draft.profile = draft.profile.copy(region = "")
        assertEquals(ProfileError.REGION, draft.error(state))
        draft.selectProtocol(Protocol.MASQUE_H2)
        assertEquals("", reopen(draft).region)
    }

    @Test
    fun eachTransportKeepsItsOwnServerAndConnectionOptions() {
        val draft = ProfileDraft(original, false)
        draft.selectProtocol(Protocol.MASQUE_H2)
        assertEquals("", draft.profile.endpoint)
        draft.profile =
            draft.profile.copy(
                carrier = Carrier.TOR,
                ip = IpMode.IPV6,
                sni = "h2.example.org",
                endpoint = "[2001:db8::1]:8443",
                noise = Noise.LIGHT,
            )
        val h2 = reopen(draft)
        assertEquals(Carrier.TOR, h2.carrier)
        assertEquals(Handshake.DIRECT, h2.handshake)
        assertEquals("", h2.region)
        assertEquals("", h2.innerEndpoint)
        assertEquals("", h2.nat64)
        draft.selectProtocol(Protocol.WIREGUARD)
        assertEquals("", draft.profile.endpoint)
        draft.profile =
            draft.profile.copy(
                ip = IpMode.IPV4,
                endpoint = "192.0.2.7:2408",
                noise = Noise.MANUAL,
            )
        draft.usePreset("Custom", ManualSettings(i3 = "<r 6>"))
        val wg = reopen(draft)
        assertEquals(Carrier.DIRECT, wg.carrier)
        assertFalse(wg.ech)
        assertFalse(wg.verifyCertificate)
        assertEquals("", wg.sni)
        draft.selectProtocol(Protocol.GOOL)
        assertEquals(original, reopen(draft))
        draft.selectProtocol(Protocol.MASQUE_H2)
        assertEquals(h2, reopen(draft))
        draft.selectProtocol(Protocol.WIREGUARD)
        assertEquals(wg, reopen(draft))
    }

    @Test
    fun changingOnlyTheInnerTransportDoesNotReplaceTheOuterOrBorrowItsEndpoint() {
        val draft = ProfileDraft(original, false)
        draft.selectProtocol(Protocol.MIM)
        assertEquals(original.endpoint, draft.profile.endpoint)
        assertEquals("", draft.profile.innerEndpoint)
        draft.profile = draft.profile.copy(innerEndpoint = "192.0.2.9:443", region = "GB")
        val mim = reopen(draft)
        assertEquals("", mim.nat64)
        draft.selectProtocol(Protocol.GOOL_CLASSIC)
        assertEquals(original.innerEndpoint, draft.profile.innerEndpoint)
        assertEquals("", draft.profile.endpoint)
        draft.profile = draft.profile.copy(endpoint = "192.0.2.8:2408")
        val classic = reopen(draft)
        assertEquals(Handshake.DIRECT, classic.handshake)
        assertEquals("", classic.region)
        draft.selectProtocol(Protocol.GOOL)
        assertEquals(original.copy(region = "GB"), reopen(draft))
        draft.selectProtocol(Protocol.MIM)
        assertEquals(mim, reopen(draft))
        draft.selectProtocol(Protocol.GOOL_CLASSIC)
        assertEquals(classic, reopen(draft))
    }

    @Test
    fun switchingBackRestoresTheProxyAndRespectsAnExplicitDirectSelection() {
        val draft = ProfileDraft(WarpProfile(name = "A", ip = IpMode.DUAL), false)
        draft.selectHandshake(Handshake.PROXY)
        draft.proxy.edit { replace(0, length, "socks5://127.0.0.1:1080") }
        val saved = reopen(draft)
        assertEquals(IpMode.IPV4, saved.ip)
        draft.selectProtocol(Protocol.MASQUE_H2)
        assertEquals("", reopen(draft).proxyUrl)
        draft.selectProtocol(Protocol.MASQUE_H3)
        assertEquals(saved, reopen(draft))
        draft.selectHandshake(Handshake.DIRECT)
        assertEquals(IpMode.DUAL, draft.profile.ip)
        draft.profile = draft.profile.copy(endpoint = "", noise = Noise.BALANCED)
        draft.selectProtocol(Protocol.WIREGUARD)
        draft.profile = draft.profile.copy(noise = Noise.MANUAL)
        draft.selectProtocol(Protocol.MASQUE_H3)
        assertEquals(Noise.BALANCED, draft.profile.noise)
        assertEquals(Handshake.DIRECT, draft.profile.handshake)
        assertEquals("", reopen(draft).proxyUrl)
    }

    @Test
    fun allProtocolRoundTripsKeepExplicitEditsWithoutPersistingHiddenOptions() {
        for (from in Protocol.entries) {
            for (via in Protocol.entries) {
                val initial =
                    WarpProfile(
                        name = "A",
                        protocol = from,
                        endpoint = "192.0.2.1:1000",
                        innerEndpoint = if (from.multihop) "192.0.2.2:2000" else "",
                        nat64 = if (from == Protocol.GOOL) "off" else "",
                        carrier =
                            if (from == Protocol.MASQUE_H2) Carrier.PSIPHON else Carrier.DIRECT,
                        noise = if (from.allowsManual) Noise.MANUAL else Noise.FIREWALL,
                        handshake =
                            if (from.supportsHandoff) Handshake.PSIPHON else Handshake.DIRECT,
                        region = if (from.supportsHandoff) "DE" else "",
                        manual =
                            if (from.allowsManual) ManualSettings(i1 = "<t>") else ManualSettings(),
                    )
                val draft = ProfileDraft(initial, false)
                draft.selectProtocol(via)
                val switched = reopen(draft)
                if (!via.supportsHandoff) assertEquals(Handshake.DIRECT, switched.handshake)
                if (!via.allowsManual) assertEquals(ManualSettings(), switched.manual)
                if (!via.multihop) assertEquals("", switched.innerEndpoint)
                if (via != Protocol.GOOL) assertEquals("", switched.nat64)
                draft.selectProtocol(from)
                assertEquals(initial, reopen(draft))
            }
        }
    }

    @Test
    fun openingAProviderDoesNotChangeThePinnedServerOrRepairMissingServerSilently() {
        val a = SubscriptionServer("a", "first", "vless", "fixture-a")
        val b = SubscriptionServer("b", "second", "vless", "fixture-b")
        val source = Subscription(null, listOf(a, b), a.id, 1)
        val another = Subscription(null, listOf(a), a.id, 1)
        val navigation = WarpedNavigation()
        navigation.edit(WarpProfile(name = "A"))
        val draft = checkNotNull(navigation.editor)
        navigation.openProviders()
        navigation.selectServer(source, b)
        assertFalse(navigation.choosingServer)
        assertEquals(source.id, draft.profile.subscriptionId)
        assertEquals(b.id, draft.profile.serverId)
        navigation.openProviders()
        navigation.selectServer(another, b)
        assertTrue(navigation.choosingServer)
        assertEquals(source.id, draft.profile.subscriptionId)
        navigation.closeProviders()
        draft.selectProtocol(Protocol.MASQUE_H2)
        assertNull(draft.candidate().serverId)
        draft.selectProtocol(Protocol.MASQUE_H3)
        navigation.openProviders()
        navigation.selectServer(source.copy(servers = listOf(a)), b)
        assertEquals(b.id, draft.profile.serverId)
        assertEquals(
            ProfileError.SERVER,
            draft.error(state.copy(subscriptions = listOf(source.copy(servers = listOf(a))))),
        )
        assertNull(draft.error(state.copy(subscriptions = listOf(source))))
        assertTrue(draft.dirty)
    }

    @Test
    fun providerChoiceRequiresALiveHttp3DraftAndAnExplicitSelection() {
        val navigation = WarpedNavigation()
        val primary = WarpProfile(name = "A", ip = IpMode.DUAL)
        navigation.openProviders()
        assertFalse(navigation.choosingServer)
        navigation.edit(primary, dns = true)
        navigation.openProviders()
        assertFalse(navigation.choosingServer)
        for (mode in listOf(Protocol.MASQUE_H2, Protocol.WIREGUARD)) {
            navigation.edit(initialProtocol = mode)
            navigation.openProviders()
            assertFalse(navigation.choosingServer)
        }
        navigation.edit(primary)
        navigation.openProviders()
        assertTrue(navigation.choosingServer)
        navigation.selectPsiphon("ZZ")
        assertEquals(primary, navigation.editor?.profile)
        navigation.closeProviders()
        navigation.selectPsiphon("DE")
        assertEquals(primary, navigation.editor?.profile)
        navigation.openProviders()
        navigation.selectPsiphon("DE")
        assertFalse(navigation.choosingServer)
        val current = checkNotNull(navigation.editor)
        assertEquals(Handshake.PSIPHON, current.profile.handshake)
        assertEquals(IpMode.IPV4, current.profile.ip)
        assertEquals("DE", current.profile.region)
        current.selectHandshake(Handshake.DIRECT)
        assertEquals(primary, current.candidate())
    }

    @Test
    fun psiphonChoicesIncludeAnUnsavedLegacyRegionWithoutDuplicatingIt() {
        val saved = setOf("US", "FI")
        assertEquals(listOf("DE", "FI", "US"), psiphonChoices(saved, "DE"))
        assertEquals(listOf("FI", "US"), psiphonChoices(saved, "US"))
        assertEquals(listOf("FI", "US"), psiphonChoices(saved, null))
        assertTrue(psiphonChoices(emptySet(), "").isEmpty())
        assertEquals(setOf("US", "FI"), saved)
    }
}
