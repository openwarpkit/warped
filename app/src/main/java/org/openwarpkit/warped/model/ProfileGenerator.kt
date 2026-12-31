package org.openwarpkit.warped.model

import kotlin.random.Random

internal object ProfileGenerator {
    const val WARP_HOST = "engage.cloudflareclient.com"
    private val warpPrefixes =
        listOf(
            "162.159.192",
            "162.159.195",
            "8.6.112",
            "8.34.70",
            "8.34.146",
            "8.35.211",
            "8.39.125",
            "8.39.204",
            "8.39.214",
            "8.47.69",
            "188.114.96",
            "188.114.97",
            "188.114.98",
            "188.114.99",
        )
    private val masquePrefixes = listOf("162.159.198", "162.159.199")
    private val warpPorts =
        listOf(
            500,
            854,
            859,
            864,
            878,
            880,
            890,
            891,
            894,
            903,
            908,
            928,
            934,
            939,
            942,
            943,
            945,
            946,
            955,
            968,
            987,
            988,
            1002,
            1010,
            1014,
            1018,
            1070,
            1074,
            1180,
            1387,
            1701,
            1843,
            2371,
            2408,
            2506,
            3138,
            3476,
            3581,
            3854,
            4177,
            4198,
            4233,
            4500,
            5279,
            5956,
            7103,
            7152,
            7156,
            7281,
            7559,
            8319,
            8742,
            8854,
            8886,
        )
    private val masquePorts = listOf(443, 500, 1701, 4500, 4443, 8443, 8095)
    internal val domains = PresetList.domains()
    internal val signatures = PresetList.signatures()

    fun manual() = ManualSettings(jc = 7, jmin = 40, jmax = 70, i1 = signature())

    fun signature(previous: String = "") = signatures.choose(previous)

    fun domain(previous: String = "") = domains.choose(previous.trim().lowercase())

    fun endpoint(
        protocol: Protocol,
        previous: String = "",
        other: String = "",
        random: Random = Random.Default,
    ): String {
        val wireguard = protocol.allowsManual
        val prefixes = if (wireguard) warpPrefixes else masquePrefixes
        val ports = if (wireguard) warpPorts else masquePorts
        val excluded = setOf(previous.substringBeforeLast(':'), other.substringBeforeLast(':'))
        val count = prefixes.size * 256
        val offset = random.nextInt(count + if (wireguard) 1 else 0)
        val address =
            (offset..offset + 2).firstNotNullOf { index ->
                val n = index % (count + if (wireguard) 1 else 0)
                val candidate = if (n == count) WARP_HOST else "${prefixes[n / 256]}.${n % 256}"
                candidate.takeUnless { it in excluded }
            }
        val port =
            ports.filterNot { it.toString() == previous.substringAfterLast(':') }.random(random)
        return "$address:$port"
    }

    fun name(profiles: List<WarpProfile>): String {
        val used = profiles.mapTo(hashSetOf()) { it.name.trim().lowercase() }
        return generateSequence(1) { it + 1 }
            .map { if (it == 1) "WARP" else "WARP $it" }
            .first { it.lowercase() !in used }
    }

    fun create(name: String, protocol: Protocol, manualAvailable: Boolean): WarpProfile {
        val manual = protocol.allowsManual && manualAvailable
        return WarpProfile(
            name = name,
            protocol = protocol,
            noise =
                if (manual) Noise.MANUAL
                else if (protocol.allowsManual) Noise.OFF else Noise.FIREWALL,
            manual = if (manual) manual() else ManualSettings(),
            endpoint = endpoint(protocol),
            generatedEndpoint = true,
        )
    }
}
