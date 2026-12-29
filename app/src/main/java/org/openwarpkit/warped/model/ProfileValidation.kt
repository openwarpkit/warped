package org.openwarpkit.warped.model

import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.util.UUID

enum class ProfileError {
    NAME,
    ENDPOINT,
    SAME_ENDPOINT,
    NAT64,
    NAT64_IPV6,
    DNS,
    HANDSHAKE,
    PROXY,
    REGION,
    SERVER,
    NOISE,
    SIZE,
    ADVANCED,
}

fun WarpProfile.validationError(): ProfileError? {
    if (
        name.isBlank() ||
            name.length > 128 ||
            group.length > 128 ||
            name.any(Char::isISOControl) ||
            group.any(Char::isISOControl) ||
            runCatching { UUID.fromString(id).toString() }.getOrNull() != id
    )
        return ProfileError.NAME

    if (endpoint.isNotBlank() && !validEndpoint(endpoint.trim(), ip)) return ProfileError.ENDPOINT
    if (
        innerEndpoint.isNotBlank() &&
            (protocol !in multiHop || !validEndpoint(innerEndpoint.trim(), IpMode.DUAL))
    )
        return ProfileError.ENDPOINT
    if (
        (protocol == Protocol.MIM || protocol == Protocol.GOOL_CLASSIC) &&
            endpoint.isNotBlank() &&
            innerEndpoint.isNotBlank() &&
            endpointAddress(endpoint) == endpointAddress(innerEndpoint)
    )
        return ProfileError.SAME_ENDPOINT
    if (carrier != Carrier.DIRECT && protocol != Protocol.MASQUE_H2) return ProfileError.ADVANCED
    if (
        team.isBlank() != accessToken.isBlank() ||
            team.isNotBlank() && !label.matches(team.trim()) ||
            accessToken.length > 8192 ||
            accessToken.any { it.isWhitespace() || it.isISOControl() }
    )
        return ProfileError.ADVANCED
    if (sni.isNotBlank() && (sni.length > 253 || !sni.split('.').all(label::matches))) {
        return ProfileError.ADVANCED
    }
    if (nat64.isNotBlank()) {
        val setting = nat64.trim()
        if (protocol != Protocol.GOOL) return ProfileError.ADVANCED
        if (!validNat64(setting)) return ProfileError.NAT64
        if (innerEndpoint.trim().startsWith('[') && setting.lowercase() !in nat64Modes) {
            return ProfileError.NAT64_IPV6
        }
    }
    if (dns.isNotBlank()) {
        val addresses = dns.split(',').map(String::trim)
        if (addresses.size > 4 || addresses.any { !it.isIpLiteral() }) return ProfileError.DNS
    }

    if (handshake != Handshake.DIRECT && (!protocol.supportsHandoff || ip != IpMode.IPV4)) {
        return ProfileError.HANDSHAKE
    }
    if (
        (handshake == Handshake.PSIPHON || carrier == Carrier.PSIPHON && region.isNotBlank()) &&
            !region.trim().matches(countryCode)
    )
        return ProfileError.REGION
    when (handshake) {
        Handshake.PROXY -> if (!validProxy(proxyUrl.trim())) return ProfileError.PROXY
        Handshake.SUBSCRIPTION ->
            if (subscriptionId.isNullOrBlank() || serverId.isNullOrBlank()) {
                return ProfileError.SERVER
            }
        Handshake.DIRECT,
        Handshake.PSIPHON -> Unit
    }
    if (noise == Noise.MANUAL) {
        if (!protocol.allowsManual) return ProfileError.NOISE
        if (manual.jmin > manual.jmax) return ProfileError.SIZE
        if (!manual.toNoise().isValid()) return ProfileError.NOISE
    }
    return null
}

internal fun WarpProfile.checkedProfile(): WarpProfile {
    require(validationError() == null)
    return normalized()
}

fun WarpProfile.normalized(): WarpProfile =
    copy(
        name = name.trim(),
        group = group.trim(),
        endpoint = endpoint.trim(),
        dns = dns.split(',').joinToString(",") { it.trim() },
        region =
            if (
                handshake == Handshake.PSIPHON ||
                    (protocol == Protocol.MASQUE_H2 && carrier == Carrier.PSIPHON)
            )
                region.trim().uppercase()
            else "",
        proxyUrl = if (handshake == Handshake.PROXY) proxyUrl.trim() else "",
        subscriptionId = subscriptionId.takeIf { handshake == Handshake.SUBSCRIPTION },
        serverId = serverId.takeIf { handshake == Handshake.SUBSCRIPTION },
        team = team.trim(),
        accessToken = accessToken.trim(),
        innerEndpoint = if (protocol in multiHop) innerEndpoint.trim() else "",
        nat64 = if (protocol == Protocol.GOOL) nat64.trim() else "",
        sni = if (protocol in masque) sni.trim() else "",
        ech = protocol in masque && ech,
        verifyCertificate = protocol in masque && verifyCertificate,
        carrier = if (protocol == Protocol.MASQUE_H2) carrier else Carrier.DIRECT,
        manual = if (protocol.allowsManual) manual else ManualSettings(),
    )

private val multiHop = setOf(Protocol.MIM, Protocol.GOOL, Protocol.GOOL_CLASSIC)
private val masque = setOf(Protocol.MIM, Protocol.GOOL, Protocol.MASQUE_H2, Protocol.MASQUE_H3)
private val label = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")
private val nat64Modes = setOf("auto", "off")
private val nat64Countries = setOf("NL", "GB", "FI", "US")
private val countryCode = Regex("[a-zA-Z]{2}")

private fun endpointAddress(endpoint: String): InetAddress =
    InetAddress.getByName(endpoint.trim().substringBeforeLast(':').removeSurrounding("[", "]"))

private fun validNat64(value: String): Boolean {
    if (value.lowercase() in nat64Modes) return true
    if (value.length > 256) return false
    return value.split(',').all {
        val part = it.trim()
        if (part.matches(countryCode)) {
            return@all part.uppercase() in nat64Countries
        }
        if (part.substringAfter('/', "96").trim() != "96") return@all false
        val address = part.substringBefore('/').trim().removeSurrounding("[", "]")
        ':' in address && address.isIpLiteral()
    }
}

fun WarpProfile.dnsAddresses(): List<String> =
    if (dns.isBlank()) listOf("1.1.1.1", "1.0.0.1") else dns.split(',').map(String::trim)

internal fun validProxy(url: String): Boolean {
    if (url.length !in 1..4096 || url.any { it.isWhitespace() || it.isISOControl() }) return false
    return runCatching {
            val uri = URI(url)
            uri.scheme in setOf("socks5", "http") &&
                !uri.host.isNullOrEmpty() &&
                uri.port in 1..65535 &&
                uri.path in listOf("", "/") &&
                uri.query == null &&
                uri.fragment == null &&
                uri.userInfo?.any(Char::isISOControl) != true &&
                uri.userInfo?.substringBefore(':')?.isEmpty() != true
        }
        .getOrDefault(false)
}

private fun validEndpoint(value: String, ip: IpMode): Boolean {
    if (value.length !in 1..53) return false
    val port = value.substringAfterLast(':', "")
    if (port.length !in 1..5 || port.any { it !in '0'..'9' } || port.toInt() !in 1..65535)
        return false
    val host = value.substringBeforeLast(':')
    return if (host.startsWith('[') && host.endsWith(']')) {
        val bare = host.drop(1).dropLast(1)
        ip != IpMode.IPV4 && ':' in bare && bare.isIpLiteral()
    } else {
        ip != IpMode.IPV6 && ':' !in host && host.isIpLiteral()
    }
}

internal fun String.isIpLiteral(): Boolean {
    if (length !in 2..45) return false
    if (':' in this) {
        if (!all { it in "0123456789abcdefABCDEF:." }) return false
        return runCatching { InetAddress.getByName(this) is Inet6Address }.getOrDefault(false)
    }
    val octets = split('.')
    return octets.size == 4 &&
        octets.all { part ->
            part.length in 1..3 &&
                part.all { it in '0'..'9' } &&
                (part.length == 1 || part.first() != '0') &&
                part.toInt() in 0..255
        }
}
