package org.openwarpkit.warped.vpn

import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.UnknownHostException
import org.openwarpkit.warped.engine.ManualNoise
import org.openwarpkit.warped.model.Carrier
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.IpMode
import org.openwarpkit.warped.model.Noise
import org.openwarpkit.warped.model.ProfileGenerator
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.checkedProfile
import org.openwarpkit.warped.model.dnsAddresses
import org.openwarpkit.warped.model.dohUrl
import org.openwarpkit.warped.model.validProxy

private fun String.numericGateway(): String {
    if (substringBeforeLast(':') != ProfileGenerator.WARP_HOST) return this
    val port = substringAfterLast(':')
    return InetAddress.getAllByName(ProfileGenerator.WARP_HOST)
        .filterIsInstance<Inet4Address>()
        .map { "${it.hostAddress}:$port" }
        .firstOrNull { it.publicEndpoint() }
        ?: throw UnknownHostException(ProfileGenerator.WARP_HOST)
}

internal class LaunchPlan(val arguments: List<String>, val manual: ManualNoise?)

internal fun WarpProfile.plan(
    port: Int,
    directory: File,
    libraries: String,
    helper: String? = null,
    reconnect: Boolean = false,
    upstreamPort: Int? = null,
): LaunchPlan =
    with(
        checkedProfile().let {
            it.copy(
                    endpoint = it.endpoint.numericGateway(),
                    innerEndpoint = it.innerEndpoint.numericGateway(),
                )
                .checkedProfile()
        },
    ) {
        require(port in 1..65535 && directory.isAbsolute && File(libraries).isAbsolute)
        require(entryProfileId == null || upstreamPort != null)
        require(
            (helper != null) ==
                (handshake == Handshake.SUBSCRIPTION ||
                    handshake == Handshake.PSIPHON && helper != null ||
                    handshake == Handshake.PROXY && upstreamPort != null),
        )
        if (upstreamPort != null) require(upstreamPort in 1..65535 && upstreamPort != port)
        if (helper != null) {
            require(validProxy(helper) && java.net.URI(helper).host == "127.0.0.1")
        }
        val args = buildList {
            fun option(key: String, value: String) {
                add(key)
                add(value)
            }

            option("--bind", "127.0.0.1:$port")
            if (upstreamPort != null) option("--upstream", "socks5://127.0.0.1:$upstreamPort")
            option("--config", directory.resolve("identity.toml").absolutePath)
            option("--native-lib-dir", libraries)
            when (protocol) {
                Protocol.MASQUE_H3 -> addAll(listOf("--masque", "--h3"))
                Protocol.MASQUE_H2 -> addAll(listOf("--masque", "--h2"))
                Protocol.WIREGUARD -> add("--wg")
                Protocol.GOOL -> addAll(listOf("--gool", "--h3"))
                Protocol.GOOL_CLASSIC -> add("--gool-classic")
                Protocol.MIM -> addAll(listOf("--mim", "--h3"))
            }
            option("--scan", scan.name.lowercase())
            add(
                when (ip) {
                    IpMode.IPV4 -> "-4"
                    IpMode.IPV6 -> "-6"
                    IpMode.DUAL -> "--dual"
                },
            )
            val resolvers = dnsAddresses()
            val doh = dohUrl()
            if (doh == null) option("--dns", resolvers.joinToString(","))
            else option("--warped-doh", doh)
            val blocked = buildList {
                add("${TunBridge.pendingDns(resolvers)}/32")
                when (trafficIp) {
                    IpMode.IPV4 -> add("::/0")
                    IpMode.IPV6 -> add("0.0.0.0/0")
                    IpMode.DUAL -> Unit
                }
            }
            option("--route-block", blocked.joinToString(","))
            if (noise != Noise.MANUAL) option("--noize", noise.name.lowercase())
            add("--no-profile-retry")
            add(
                if (reconnect && mayReuseGateway) "--quick-reconnect" else "--no-quick-reconnect",
            )
            if (endpoint.isNotEmpty()) {
                val key =
                    when (protocol) {
                        Protocol.GOOL_CLASSIC -> "--wiw-outer"
                        Protocol.MIM -> "--mim-outer"
                        else -> "--peer"
                    }
                option(key, endpoint)
                if (protocol == Protocol.MASQUE_H2) option("--h2-peer", endpoint)
            }
            if (innerEndpoint.isNotEmpty()) {
                val key =
                    when (protocol) {
                        Protocol.GOOL -> "--gool-peer"
                        Protocol.GOOL_CLASSIC -> "--wiw-inner"
                        Protocol.MIM -> "--mim-inner"
                        else -> error("INNER_ENDPOINT")
                    }
                option(key, innerEndpoint)
            }
            if (nat64.isNotEmpty()) option("--nat64", nat64)
            if (sni.isNotEmpty()) option("--masque-sni", sni)
            if (ech) option("--ech", "auto")
            if (verifyCertificate) add("--tls-verify")
            if (team.isNotEmpty()) {
                option("--team", team)
                option("--access-token", accessToken)
            }
            when (carrier) {
                Carrier.DIRECT -> Unit
                Carrier.PSIPHON -> {
                    add("--psiphon-reverse")
                    option("--psiphon-bind", "127.0.0.1:0")
                    if (region.isNotEmpty()) option("--psiphon-region", region)
                }
                Carrier.TOR -> {
                    add("--tor-reverse")
                    option("--tor-bind", "127.0.0.1:0")
                }
            }
            when (handshake) {
                Handshake.DIRECT -> Unit
                Handshake.PSIPHON -> option("--handshake-via", helper ?: region)
                Handshake.PROXY -> option("--handshake-via", helper ?: proxyUrl)
                Handshake.SUBSCRIPTION -> option("--handshake-via", requireNotNull(helper))
            }
        }
        LaunchPlan(args, if (noise == Noise.MANUAL) manual.toNoise() else null)
    }
