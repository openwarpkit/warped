package org.openwarpkit.warped.vpn

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.openwarpkit.warped.model.*

class GatewayHistoryTest {
    @get:Rule val temporary = TemporaryFolder()
    private val base = WarpProfile(name = "one", protocol = Protocol.MASQUE_H2)

    @Test
    fun onlyAReadySessionEnablesOneRevalidation() {
        val folder = temporary.newFolder()
        val first = GatewayHistory(folder, base)
        assertFalse(first.begin())
        first.connected()
        assertTrue(GatewayHistory(folder, base.copy(name = "two", group = "a")).begin())
        assertFalse(GatewayHistory(folder, base).begin())
    }

    @Test
    fun newNetworkOptionsAlwaysStartFresh() {
        for (profile in
            listOf(
                base.copy(protocol = Protocol.MASQUE_H3),
                base.copy(ip = IpMode.IPV6),
                base.copy(noise = Noise.OFF),
                base.copy(dns = "192.0.2.1"),
                base.copy(scan = Scan.VERIFIED),
                base.copy(sni = "example.test"),
            )) {
            val directory = temporary.newFolder()
            GatewayHistory(directory, base).connected()
            assertFalse(GatewayHistory(directory, profile).begin())
        }
    }

    @Test
    fun helperAndFixedEndpointSettingsNeverReadOrEnableShortcuts() {
        for (profile in
            listOf(
                base.copy(endpoint = "192.0.2.1:443"),
                base.copy(carrier = Carrier.PSIPHON),
                base.copy(team = "test", accessToken = "fixture"),
                base.copy(
                    protocol = Protocol.MASQUE_H3,
                    handshake = Handshake.PROXY,
                    proxyUrl = "http://example.test:443",
                ),
                base.copy(
                    protocol = Protocol.MASQUE_H3,
                    handshake = Handshake.SUBSCRIPTION,
                    subscriptionId = "a",
                    serverId = "b",
                ),
                base.copy(
                    protocol = Protocol.MASQUE_H3,
                    handshake = Handshake.PSIPHON,
                    region = "DE",
                ),
            )) {
            val directory = temporary.newFolder()
            GatewayHistory(directory, base).connected()
            val test = GatewayHistory(directory, profile)
            assertFalse(test.begin())
            test.connected()
            assertFalse(test.begin())
            assertTrue(directory.listFiles().isNullOrEmpty())
        }
    }

    @Test
    fun manualWireguardEditInvalidatesThePreviousGateway() {
        val directory = temporary.newFolder()
        val original = base.copy(protocol = Protocol.WIREGUARD, noise = Noise.MANUAL)
        GatewayHistory(directory, original).connected()
        assertTrue(GatewayHistory(directory, original).begin())
        GatewayHistory(directory, original).connected()
        assertFalse(
            GatewayHistory(directory, original.copy(manual = ManualSettings(i3 = "<r 6>"))).begin(),
        )
    }
}
