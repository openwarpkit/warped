package org.openwarpkit.warped.vpn

import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.openwarpkit.warped.engine.EngineSnapshot
import org.openwarpkit.warped.engine.EngineState
import org.openwarpkit.warped.model.*

class LaunchPlanTest {
    private val home = File("private folder").absoluteFile
    private val profile = WarpProfile(name = "A")

    private fun compile(p: WarpProfile, helper: String? = null) =
        p.plan(45000, home, home.absolutePath, helper)

    @Test
    fun trafficFamilyIsIndependentOfHandshakeAndAppliesToBothRoutesAndDns() {
        for (family in IpMode.entries) {
            val p =
                profile.copy(
                    endpoint = "162.159.198.1:443",
                    trafficIp = family,
                    handshake = Handshake.PSIPHON,
                    region = "DE",
                )
            val route = Route(p, null, Uplink(3, Transport.WIFI), emptySet(), false, false)
            val plan = TunPlan(p.name, p.dnsAddresses(), route)
            val args = compile(p).arguments
            assertTrue("-4" in args)
            assertTrue(p.endpoint in args)
            val blocks = args[args.indexOf("--route-block") + 1].split(',')
            assertEquals(family == IpMode.IPV4, "::/0" in blocks)
            assertEquals(family == IpMode.IPV6, "0.0.0.0/0" in blocks)
            assertEquals(family != IpMode.IPV6, plan.ipv4)
            assertEquals(family != IpMode.IPV4, plan.ipv6)
            assertTrue(plan.dns(true).all { (':' in it) == (family == IpMode.IPV6) })
        }
        val v6 = profile.copy(trafficIp = IpMode.IPV6, dns = "1.1.1.1,2606:4700:4700::1111")
        assertEquals(listOf("2606:4700:4700::1111"), v6.dnsAddresses())
        assertEquals(ProfileError.DNS, v6.copy(dns = "1.1.1.1").validationError())
        val doh = v6.copy(dns = "https://example.org/dns-query")
        assertTrue("--warped-doh" in compile(doh).arguments)
        assertTrue(compile(doh).arguments.any { it.endsWith(",0.0.0.0/0") })
    }

    @Test
    fun psiphonUsesItsTemporaryHelperWithoutReplacingThePermanentRoute() {
        val p = profile.copy(handshake = Handshake.PSIPHON, region = "DE")
        val helper = "socks5://127.0.0.1:35001"
        val args = p.plan(45000, home, home.absolutePath, helper, upstreamPort = 36002).arguments
        assertEquals(helper, args[args.indexOf("--handshake-via") + 1])
        assertEquals("socks5://127.0.0.1:36002", args[args.indexOf("--upstream") + 1])
        assertThrows(IllegalArgumentException::class.java) {
            compile(p, "socks5://example.org:35001")
        }
    }

    @Test
    fun localBindingAndIdentityHaveDeterministicPaths() {
        val args = compile(profile).arguments
        assertEquals("127.0.0.1:45000", args[args.indexOf("--bind") + 1])
        assertEquals(home.resolve("identity.toml").path, args[args.indexOf("--config") + 1])
        assertTrue("--h3" in args)
        assertFalse("--handshake-via" in args)
        assertFalse("--upstream" in args)
    }

    @Test
    fun pendingDnsIsBlockedSeparatelyFromTheProfileServers() {
        for (mode in Protocol.entries) {
            val current = profile.copy(protocol = mode, dns = "192.0.2.1, 192.0.2.3")
            val args = compile(current).arguments
            assertEquals("192.0.2.1,192.0.2.3", args[args.indexOf("--dns") + 1])
            assertEquals("192.0.2.4/32", args[args.indexOf("--route-block") + 1])
            assertFalse("--route-direct" in args)
        }
    }

    @Test
    fun reconnectRechecksOnlyAutomaticEndpoints() {
        val base = profile.plan(45000, home, home.absolutePath, reconnect = true)
        assertTrue("--quick-reconnect" in base.arguments)
        val pinned =
            profile
                .copy(endpoint = "192.0.2.2:443")
                .plan(45000, home, home.absolutePath, reconnect = true)
        assertTrue("--no-quick-reconnect" in pinned.arguments)
        assertTrue("--no-quick-reconnect" in compile(profile).arguments)
    }

    @Test
    fun xrayOnlyProvidesTheEphemeralLoopbackHandshake() {
        val p =
            profile.copy(
                handshake = Handshake.SUBSCRIPTION,
                subscriptionId = "source",
                serverId = "one",
            )
        assertThrows(IllegalArgumentException::class.java) { compile(p) }
        assertThrows(IllegalArgumentException::class.java) {
            compile(p, "socks5://outside.test:42")
        }
        val helper = "socks5://a:b@127.0.0.1:10000"
        val args = compile(p, helper).arguments
        assertEquals(helper, args[args.indexOf("--handshake-via") + 1])
        assertFalse("--upstream" in args)
        assertThrows(IllegalArgumentException::class.java) { compile(profile, helper) }
    }

    @Test
    fun manualParametersRemainSeparateFromCommandLine() {
        val p =
            profile.copy(
                protocol = Protocol.WIREGUARD,
                noise = Noise.MANUAL,
                manual = ManualSettings(i1 = "<t>"),
            )
        val plan = compile(p)
        assertEquals("<t>", plan.manual!!.i1)
        assertTrue("--no-profile-retry" in plan.arguments)
        assertTrue("--wg" in plan.arguments)
        assertFalse("--noize" in plan.arguments)
        assertFalse("<t>" in plan.arguments)
    }

    @Test
    fun nestedModesKeepSeparateEndpoints() {
        val outer = "192.0.2.4:443"
        val inner = "192.0.2.5:2408"
        for ((mode, flag1, flag2) in
            listOf(
                Triple(Protocol.GOOL, "--peer", "--gool-peer"),
                Triple(Protocol.GOOL_CLASSIC, "--wiw-outer", "--wiw-inner"),
                Triple(Protocol.MIM, "--mim-outer", "--mim-inner"),
            )) {
            val args =
                compile(profile.copy(protocol = mode, endpoint = outer, innerEndpoint = inner))
                    .arguments
            assertEquals(outer, args[args.indexOf(flag1) + 1])
            assertEquals(inner, args[args.indexOf(flag2) + 1])
        }
    }

    @Test
    fun carrierAndHandshakeAreDifferentFeatures() {
        val args =
            compile(profile.copy(protocol = Protocol.MASQUE_H2, carrier = Carrier.PSIPHON))
                .arguments
        assertTrue("--psiphon-reverse" in args && "--h2" in args)
        assertFalse("--handshake-via" in args)
        val via = compile(profile.copy(handshake = Handshake.PSIPHON, region = "de")).arguments
        assertEquals("DE", via[via.indexOf("--handshake-via") + 1])
        assertFalse("--psiphon-reverse" in via)
    }

    @Test
    fun handoffRequiresConfirmationAndReconnectRestartsTheHelper() {
        val ready = EngineSnapshot(EngineState.READY)
        assertEquals(Transition.WAIT, ready.transition(true, false))
        assertEquals(Transition.FORWARD, ready.copy(handoffComplete = true).transition(true, false))
        assertEquals(Transition.FORWARD, ready.transition(false, false))
        assertEquals(
            Transition.RESTART,
            EngineSnapshot(EngineState.RECONNECTING).transition(true, true),
        )
        assertEquals(Transition.FAIL, EngineSnapshot(EngineState.FAILED).transition(true, false))
    }
}
