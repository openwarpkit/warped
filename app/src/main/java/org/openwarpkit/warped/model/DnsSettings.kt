package org.openwarpkit.warped.model

import java.net.URI

internal const val DOH_VIRTUAL_DNS = "192.0.2.53"
private val numericDnsLabel = Regex("[0-9]+|0[xX][0-9a-fA-F]*")

internal fun String.normalizedDns(): String {
    val raw = trim()
    if (raw.startsWith("https://", ignoreCase = true)) return "https" + raw.substring(5)
    return raw.split(',').joinToString(",") { it.trim() }
}

private fun String.httpsResolver(): String? {
    val raw = trim()
    if (
        raw.length !in 10..2048 ||
            !raw.startsWith("https://", ignoreCase = true) ||
            raw.any { !it.isAsciiGraphic() || it == ',' }
    )
        return null
    val uri = runCatching { URI(raw).parseServerAuthority() }.getOrNull() ?: return null
    val host = uri.host ?: return null
    if (
        numericDnsLabel.matches(host.removeSuffix(".").substringAfterLast('.')) &&
            !host.isIpLiteral()
    )
        return null
    if (
        host.isBlank() ||
            ':' in host ||
            '%' in uri.rawAuthority ||
            uri.rawAuthority.endsWith(':') ||
            uri.rawUserInfo != null ||
            uri.rawFragment != null ||
            uri.rawQuery != null ||
            uri.rawPath.isNullOrEmpty() ||
            uri.port == 53 ||
            (uri.port != -1 && uri.port !in 1..65535)
    )
        return null
    return raw.normalizedDns()
}

private fun Char.isAsciiGraphic() = code in 33..126

internal fun WarpProfile.dohUrl(): String? = dns.httpsResolver()

internal fun String.validDns(): Boolean {
    if (isBlank()) return true
    if (trimStart().startsWith("https://", ignoreCase = true)) return httpsResolver() != null
    if (length > 2048) return false
    val addresses = split(',').map(String::trim)
    return addresses.size <= 4 && addresses.all { it.isIpLiteral() }
}

fun WarpProfile.dnsAddresses(): List<String> =
    when {
        dns.isBlank() && trafficIp == IpMode.IPV6 ->
            listOf("2606:4700:4700::1111", "2606:4700:4700::1001")
        dns.isBlank() -> listOf("1.1.1.1", "1.0.0.1")
        dohUrl() != null -> listOf(DOH_VIRTUAL_DNS)
        else ->
            dns.split(',').map(String::trim).filter {
                trafficIp == IpMode.DUAL || (trafficIp == IpMode.IPV6) == (':' in it)
            }
    }
