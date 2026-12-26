package org.openwarpkit.warped.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileValidationTest {
    private val plain = WarpProfile(name = "test")

    @Test
    fun endpointAndDnsAreLiteralAddressesOnly() {
        listOf("1.1.1.1:443", "203.0.113.1:65535").forEach {
            assertNull(plain.copy(endpoint = it).validationError())
        }
        listOf(
                "0",
                "host.test:443",
                "1.2.3:80",
                "1.0.0.1:65536",
                "1.1.1.1:0",
                "1.1.1.1:-1",
                "192.0.2.01:80",
                "2001:db8::1:443",
                "[::1]:123",
            )
            .forEach {
                assertEquals(it, ProfileError.ENDPOINT, plain.copy(endpoint = it).validationError())
            }
        assertNull(plain.copy(endpoint = "[2001:db8::1]:443", ip = IpMode.DUAL).validationError())
        assertNull(plain.copy(dns = "1.1.1.1, 2606:4700:4700::1111").validationError())
        assertEquals(ProfileError.DNS, plain.copy(dns = "example.com").validationError())
        assertEquals(ProfileError.DNS, plain.copy(dns = "1.1.1.1,").validationError())
    }

    @Test
    fun handoffIsRestrictedToAnOuterIpv4H3Hop() {
        for (protocol in Protocol.entries) {
            for (ip in IpMode.entries) {
                val profile =
                    plain.copy(
                        protocol = protocol,
                        ip = ip,
                        handshake = Handshake.PSIPHON,
                        region = "DE",
                    )
                val supported =
                    protocol in listOf(Protocol.MASQUE_H3, Protocol.MIM, Protocol.GOOL) &&
                        ip == IpMode.IPV4
                assertEquals(
                    if (supported) null else ProfileError.HANDSHAKE,
                    profile.validationError(),
                )
            }
        }
    }

    @Test
    fun proxyCredentialsAreRedactedAndSchemesAreStrict() {
        val profile =
            plain.copy(
                handshake = Handshake.PROXY,
                proxyUrl = "socks5://user:pass@example.org:1234",
            )
        assertNull(profile.validationError())
        assertTrue("pass" !in profile.toString())
        for (url in
            listOf(
                "https://host.test:443",
                "vless://a@host.test:443",
                "http://host.test:80/subscription",
                "http://host.test:0",
                "http://foo%0A@host.test:80",
                "socks5://host.test",
                "http://host.test:80?foo",
            )) assertEquals(ProfileError.PROXY, profile.copy(proxyUrl = url).validationError())
    }

    @Test
    fun malformedIdCannotBecomeAFilePath() {
        assertEquals(ProfileError.NAME, plain.copy(id = "../identities").validationError())
        assertEquals(ProfileError.NAME, plain.copy(name = "test\nname").validationError())
    }

    @Test
    fun manualSettingsRespectBoundsAndOnlyApplyToWireguard() {
        val manual = plain.copy(noise = Noise.MANUAL)
        assertEquals(ProfileError.NOISE, manual.validationError())
        val wg = manual.copy(protocol = Protocol.WIREGUARD)
        assertNull(manual.copy(protocol = Protocol.GOOL_CLASSIC).validationError())
        assertEquals(
            ProfileError.SIZE,
            wg.copy(manual = ManualSettings(jmin = 300, jmax = 99)).validationError(),
        )
        assertEquals(
            ProfileError.NOISE,
            wg.copy(manual = ManualSettings(jc = 129)).validationError(),
        )
        assertNull(wg.copy(manual = ManualSettings(jc = 0, i5 = "<r 4>")).validationError())
    }

    @Test
    fun changingModesClearsUnusedCredentialsAndUnsupportedAdvancedFields() {
        val item =
            plain
                .copy(
                    protocol = Protocol.WIREGUARD,
                    carrier = Carrier.TOR,
                    ech = true,
                    sni = "host.test",
                    innerEndpoint = "203.0.113.5:443",
                    nat64 = "NL",
                    subscriptionId = "old",
                    serverId = "s",
                    proxyUrl = "http://user:password@host.test:80",
                    region = "NL",
                )
                .normalized()
        assertEquals(plain.copy(protocol = Protocol.WIREGUARD), item)
    }
}
