package org.openwarpkit.warped.model

internal class DnsProvider(
    val label: String,
    val value: String,
    val isCommunity: Boolean = false,
) {
    val encrypted: Boolean = value.startsWith("https://")
}

internal object DnsCatalog {
    private val primary =
        DnsProvider(
            "1.1.1.1",
            "1.1.1.1,1.0.0.1,2606:4700:4700::1111,2606:4700:4700::1001",
        )

    private fun doh(url: String, community: Boolean = false) =
        DnsProvider(
            label = url.removePrefix("https://").removeSuffix("/dns-query"),
            value = url,
            isCommunity = community,
        )

    val providers =
        listOf(
            primary,
            DnsProvider(
                "8.8.8.8",
                "8.8.8.8,8.8.4.4,2001:4860:4860::8888,2001:4860:4860::8844",
            ),
            DnsProvider("dns.quad9.net", "9.9.9.9,149.112.112.112,2620:fe::fe,2620:fe::9"),
            DnsProvider(
                "dns.malw.link",
                "179.254.166.171,164.5.224.81,2a12:bec4:1bb0:27dd::2,2a13:82c0:0:d::3",
                isCommunity = true,
            ),
            DnsProvider("geohide.ru", "37.221.93.141,37.221.93.128", isCommunity = true),
            DnsProvider("bezmezhau.com", "143.20.64.55,31.58.216.201", isCommunity = true),
            DnsProvider("dns.geodema.love", "2.27.169.10,2.27.169.11", isCommunity = true),
            doh("https://dns.google/dns-query"),
            doh("https://cloudflare-dns.com/dns-query"),
            doh("https://security.cloudflare-dns.com/dns-query"),
            doh("https://family.cloudflare-dns.com/dns-query"),
            doh("https://dns10.quad9.net/dns-query"),
            doh("https://dns.quad9.net/dns-query"),
            doh("https://freedns.controld.com/p0"),
            doh("https://freedns.controld.com/p1"),
            doh("https://freedns.controld.com/family"),
            doh("https://unfiltered.joindns4.eu/dns-query"),
            doh("https://protective.joindns4.eu/dns-query"),
            doh("https://child.joindns4.eu/dns-query"),
            doh("https://common.dot.dns.yandex.net/dns-query"),
            doh("https://safe.dot.dns.yandex.net/dns-query"),
            doh("https://family.dot.dns.yandex.net/dns-query"),
            doh("https://api.magicinfo.art/dns-query", community = true),
            doh("https://d.webshiftvpn.ru/dns-query", community = true),
            doh("https://dns.comss.one/dns-query", community = true),
            doh("https://dns.dagami.ru/dns-query", community = true),
            doh("https://dns.dns-ai.ru/dns-query", community = true),
            doh("https://dns.geodema.love/dns-query", community = true),
            doh("https://dns.magicdns.ru/dns-query", community = true),
            doh("https://dns.malw.link/dns-query", community = true),
            doh("https://dns.wlrus.cfd/dns-query", community = true),
            doh("https://dns.zombiez.ru/dns-query", community = true),
            doh("https://eu.geohide.ru/dns-query", community = true),
            doh("https://pereval.portbuddy.tech/dns-query", community = true),
            doh("https://sync.bezmezhau.com/dns-query", community = true),
            doh("https://tamaev-gifts.xyz/dns-query", community = true),
            doh("https://us.geohide.ru/dns-query", community = true),
            doh("https://xbox-dns.ru/dns-query", community = true),
        )

    private val index = providers.associateBy(DnsProvider::value)

    fun find(dns: String): DnsProvider? = if (dns.isBlank()) primary else index[dns.normalizedDns()]
}
