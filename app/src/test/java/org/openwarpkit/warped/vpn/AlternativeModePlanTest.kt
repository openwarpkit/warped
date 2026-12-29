package org.openwarpkit.warped.vpn

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import org.openwarpkit.warped.engine.EngineRequest
import org.openwarpkit.warped.engine.cliBuilder
import org.openwarpkit.warped.engine.payload
import org.openwarpkit.warped.model.*

class AlternativeModePlanTest {
    private val home = File("private folder").absoluteFile
    private val profile = WarpProfile(name = "A")

    private fun request(p: WarpProfile, helper: String? = null): EngineRequest {
        val plan = p.plan(45000, home, home.absolutePath, helper, reconnect = true)
        val request = EngineRequest(plan.arguments, plan.manual)
        assertNull(request.validate())
        val json = Json.parseToJsonElement(request.payload().decodeToString()).jsonObject
        val nativeArgs = json.getValue("arguments").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(request.coreArguments(), nativeArgs)
        assertEquals("127.0.0.1:45000", request.bind)
        assertTrue("--no-quick-reconnect" in plan.arguments)
        assertFalse("--upstream" in plan.arguments)
        return request
    }

    @Test
    fun reverseRegionUsesOnlyThePsiphonCarrierOption() {
        val base = profile.copy(protocol = Protocol.MASQUE_H2, carrier = Carrier.PSIPHON)
        assertNull(request(base).option("--psiphon-region"))
        val selected = request(base.copy(region = "gb"))
        assertEquals("GB", selected.option("--psiphon-region"))
        assertFalse(selected.handoff)
        assertNull(
            request(base.copy(carrier = Carrier.TOR, region = "GB")).option("--psiphon-region"),
        )
        assertThrows(IllegalArgumentException::class.java) {
            request(profile.copy(carrier = Carrier.PSIPHON))
        }
    }

    @Test
    fun reverseCarriersUseDedicatedEphemeralListenersOnBothBackends() {
        for ((carrier, kind) in listOf(Carrier.PSIPHON to "psiphon", Carrier.TOR to "tor")) {
            val p =
                profile.copy(
                    protocol = Protocol.MASQUE_H2,
                    carrier = carrier,
                    endpoint = "192.0.2.8:1701",
                )
            val req = request(p)
            val cli = req.cliBuilder().command()
            for (args in listOf(req.arguments, cli)) {
                assertEquals(listOf("--$kind-reverse"), args.filter { it.endsWith("-reverse") })
                assertEquals(1, args.count { it == "--$kind-bind" })
                assertEquals("127.0.0.1:0", args[args.indexOf("--$kind-bind") + 1])
                assertTrue("--h2" in args)
                assertFalse("--h3" in args)
                assertFalse("--handshake-via" in args)
                assertFalse("--$kind-only" in args)
                assertEquals(p.endpoint, args[args.indexOf("--h2-peer") + 1])
            }
        }
    }

    @Test
    fun outerQuicHandshakeDoesNotTurnAHelperIntoACarrier() {
        val proxy = "socks5://127.0.0.1:38000"
        for (protocol in listOf(Protocol.MASQUE_H3, Protocol.GOOL, Protocol.MIM)) {
            val p = profile.copy(protocol = protocol)
            val byRegion = request(p.copy(handshake = Handshake.PSIPHON, region = "nl"))
            val byProxy = request(p.copy(handshake = Handshake.PROXY, proxyUrl = proxy))
            val bySubscription =
                request(
                    p.copy(
                        handshake = Handshake.SUBSCRIPTION,
                        subscriptionId = "s",
                        serverId = "a",
                    ),
                    proxy,
                )
            for ((req, value) in
                listOf(byRegion to "NL", byProxy to proxy, bySubscription to proxy)) {
                assertEquals(value, req.option("--handshake-via"))
                assertTrue("--h3" in req.arguments)
                assertTrue("-4" in req.arguments)
                assertFalse(
                    req.arguments.any {
                        it.endsWith("-reverse") || it.endsWith("-bind") && it != "--bind"
                    },
                )
                val cli = req.cliBuilder()
                assertEquals(value, cli.environment()["AETHER_HANDSHAKE_VIA"])
                assertFalse(value in cli.command())
            }
        }
    }

    @Test
    fun pinnedInnerIpv6IsIndependentOfTheOuterIpMode() {
        for ((protocol, option) in
            listOf(
                Protocol.GOOL to "--gool-peer",
                Protocol.MIM to "--mim-inner",
                Protocol.GOOL_CLASSIC to "--wiw-inner",
            )) {
            val p =
                profile.copy(
                    protocol = protocol,
                    endpoint = "192.0.2.7:443",
                    innerEndpoint = "[2001:db8::9]:2408",
                )
            val req = request(p)
            assertEquals(p.innerEndpoint, req.option(option))
            assertTrue("-4" in req.arguments)
            assertEquals(protocol != Protocol.GOOL_CLASSIC, "--h3" in req.arguments)
        }
    }

    @Test
    fun classicGoolKeepsManualNoiseSeparateFromCliPresets() {
        val p = profile.copy(protocol = Protocol.GOOL_CLASSIC, noise = Noise.MANUAL)
        val req = request(p)
        assertEquals(p.manual.toNoise(), req.manual)
        assertTrue("--gool-classic" in req.arguments)
        assertFalse("--noize" in req.arguments)
        assertFalse("--gool" in req.arguments)
        assertFalse("--nat64" in req.arguments)
    }
}
