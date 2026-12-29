package org.openwarpkit.warped.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.openwarpkit.warped.storage.WarpData

class AlternateModeValidationTest {
    private val mixed = WarpProfile(name = "WARP", protocol = Protocol.GOOL)
    private val distinctHops = listOf(Protocol.MIM, Protocol.GOOL_CLASSIC)

    @Test
    fun twoMasqueOrTwoWireGuardHopsCannotUseOneAddressEvenWithDifferentPorts() {
        for (protocol in distinctHops) {
            val v4 =
                mixed.copy(
                    protocol = protocol,
                    endpoint = "192.0.2.10:2408",
                    innerEndpoint = "192.0.2.10:443",
                )
            assertEquals(ProfileError.SAME_ENDPOINT, v4.validationError())
            val v6 =
                v4.copy(
                    ip = IpMode.IPV6,
                    endpoint = "[2001:db8::1]:443",
                    innerEndpoint = "[2001:0DB8:0000:0000::1]:2408",
                )
            assertEquals(ProfileError.SAME_ENDPOINT, v6.validationError())
            assertNull(v6.copy(innerEndpoint = "[2001:db8::2]:2408").validationError())
            assertNull(v4.copy(endpoint = "").validationError())
            assertNull(v4.copy(innerEndpoint = "").validationError())
            assertNull(v4.copy(innerEndpoint = "[2001:db8::1]:443").validationError())
        }
        assertNull(
            mixed
                .copy(endpoint = "192.0.2.1:443", innerEndpoint = "192.0.2.1:2408")
                .validationError(),
        )
    }

    @Test
    fun handoffChecksOnlyTheOuterIpFamily() {
        val via =
            mixed.copy(
                handshake = Handshake.PSIPHON,
                region = "US",
                endpoint = "192.0.2.1:443",
                innerEndpoint = "[2001:db8::2]:2408",
            )
        assertNull(via.validationError())
        assertNull(via.copy(protocol = Protocol.MIM).validationError())
        assertEquals(ProfileError.ENDPOINT, via.copy(endpoint = "not-an-ip:443").validationError())
        assertEquals(ProfileError.HANDSHAKE, via.copy(ip = IpMode.DUAL).validationError())
    }

    @Test
    fun nat64AcceptsOnlySupportedRegionsOrIpv6Prefixes() {
        for (value in
            listOf(
                "auto",
                "Off",
                "US,nl,GB,fi",
                "64:ff9b::/96",
                "[2001:db8::]/96, us",
                "64:ff9b::",
                " GB , [64:ff9b::] / 96 ",
            )) {
            assertNull(value, mixed.copy(nat64 = value).validationError())
        }
        for (value in
            listOf(
                "ZZ",
                "CN",
                "GB,",
                "NL,,US",
                "auto,FI",
                "off,GB",
                "fı",
                "2001:db8::/64",
                "2001:db8::/96/96",
                "192.0.2.1/96",
                "example.test",
            )) {
            assertEquals(value, ProfileError.NAT64, mixed.copy(nat64 = value).validationError())
        }
    }

    @Test
    fun explicitTranslationCannotBeSilentlyIgnoredOnAnIpv6InnerHop() {
        val v6 = mixed.copy(innerEndpoint = "[2001:db8::1]:443")
        for (choice in listOf("", "auto", "OFF")) assertNull(
            v6.copy(nat64 = choice).validationError(),
        )
        for (choice in listOf("GB", "64:ff9b::/96")) {
            assertEquals(ProfileError.NAT64_IPV6, v6.copy(nat64 = choice).validationError())
            assertNull(v6.copy(nat64 = choice, innerEndpoint = "192.0.2.1:2408").validationError())
        }
    }

    @Test
    fun aCarrierIsNeverSilentlyRemovedDuringStorage() {
        for (carrier in listOf(Carrier.PSIPHON, Carrier.TOR)) {
            val invalid = mixed.copy(carrier = carrier)
            assertThrows(IllegalArgumentException::class.java) { WarpData().save(invalid) }
            val valid = invalid.copy(protocol = Protocol.MASQUE_H2)
            assertEquals(valid, WarpData().save(valid).profiles.single())
        }
    }

    @Test
    fun psiphonRegionIsOptionalOnlyForTheHttp2Carrier() {
        val p = mixed.copy(protocol = Protocol.MASQUE_H2, carrier = Carrier.PSIPHON)
        assertEquals("", WarpData().save(p).profiles.single().region)
        assertEquals("GB", WarpData().save(p.copy(region = " gb ")).profiles.single().region)
        for (region in listOf("USA", "1Y", "ЮЯ", "Fı")) {
            assertEquals(ProfileError.REGION, p.copy(region = region).validationError())
        }
        assertEquals(
            ProfileError.REGION,
            mixed.copy(handshake = Handshake.PSIPHON).validationError(),
        )
        assertEquals("", p.copy(carrier = Carrier.TOR, region = "US").normalized().region)
    }

    @Test
    fun manualFieldsAreStoredOnlyForModesThatSupportThem() {
        val settings = ManualSettings(i1 = "<r 20>", i5 = "<t>")
        for (protocol in Protocol.entries) {
            val result =
                WarpData()
                    .save(mixed.copy(protocol = protocol, manual = settings))
                    .profiles
                    .single()
            assertEquals(if (protocol.allowsManual) settings else ManualSettings(), result.manual)
            assertEquals(result, result.normalized())
        }
    }
}
