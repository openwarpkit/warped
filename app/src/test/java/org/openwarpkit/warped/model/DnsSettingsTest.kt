package org.openwarpkit.warped.model

import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class DnsSettingsTest {
    private val profile = WarpProfile(name = "Test")
    private val catalog = DnsCatalog.providers

    @Test
    fun unconfiguredProfilesKeepTheirTwoOriginalResolvers() {
        assertEquals(listOf("1.1.1.1", "1.0.0.1"), profile.dnsAddresses())
        assertNull(profile.dohUrl())
        assertEquals("1.1.1.1", DnsCatalog.find("")?.label)
        assertEquals("", profile.checkedProfile().dns)
    }

    @Test
    fun existingCustomListsAreNotConvertedToEncryptedResolvers() {
        val raw = profile.copy(dns = " 192.0.2.10, 2001:db8::123 , 192.0.2.11 ")
        val saved = raw.checkedProfile()
        assertEquals("192.0.2.10,2001:db8::123,192.0.2.11", saved.dns)
        assertEquals(listOf("192.0.2.10", "2001:db8::123", "192.0.2.11"), saved.dnsAddresses())
        assertNull(saved.dohUrl())
        assertNull(DnsCatalog.find(saved.dns))
        assertNull(DnsCatalog.find("1.1.1.1"))
    }

    @Test
    fun everyPresetRoundTripsWithItsOwnTransport() {
        assertEquals(catalog.size, catalog.map { it.value }.distinct().size)
        assertEquals(catalog.size, catalog.map { it.label to it.encrypted }.distinct().size)
        assertTrue(catalog.any { it.isCommunity && it.encrypted })
        assertTrue(catalog.any { !it.isCommunity && !it.encrypted })
        for (provider in catalog) {
            val saved = profile.copy(dns = provider.value).checkedProfile()
            assertSame(provider, DnsCatalog.find(saved.dns))
            if (provider.encrypted) {
                assertEquals(provider.value, saved.dohUrl())
                assertEquals("https", URI(saved.dns).scheme)
                assertEquals(listOf(DOH_VIRTUAL_DNS), saved.dnsAddresses())
            } else {
                assertNull(saved.dohUrl())
                assertEquals(provider.value.split(','), saved.dnsAddresses())
                assertTrue(saved.dnsAddresses().all { it.isIpLiteral() })
                assertFalse(DOH_VIRTUAL_DNS in saved.dnsAddresses())
            }
        }
    }

    @Test
    fun serverFamilyDoesNotRewriteDnsOrDropMixedAddresses() {
        val values = catalog.first { !it.encrypted && it.value.contains(':') }.value
        val addresses = values.split(',')
        for (family in IpMode.entries) {
            val saved = profile.copy(ip = family, dns = values).checkedProfile()
            assertEquals(addresses, saved.dnsAddresses())
        }
    }

    @Test
    fun customHttpsUsesTheVirtualDnsAndPreservesTheRequestPath() {
        for (target in
            listOf(
                "https://dns.example.org/dns-query",
                "https://dns.example.org:443/Api/v2/DoH",
                "https://192.0.2.11:8443/dns-query",
                "https://dns.example.org:65535/p1",
            )) {
            val checked = profile.copy(dns = target).checkedProfile()
            assertEquals(target, checked.dohUrl())
            assertEquals(listOf("192.0.2.53"), checked.dnsAddresses())
        }
        val normalized = profile.copy(dns = " HTTPS://dns.example.org/Case ").checkedProfile()
        assertEquals("https://dns.example.org/Case", normalized.dns)
        assertFalse(normalized.toString().contains("example.org"))
    }

    @Test
    fun dohRequiresCanonicalIpv4EvenWhenTheUrlParserAcceptsNumericAliases() {
        for (host in
            listOf(
                "010.0.0.1",
                "192.0.002.11",
                "192.0.2.11.",
                "192.523",
                "3221225995",
                "0xC000020B",
                "0xC0.0.2.11",
                "%31%39%32.0.2.11",
                "192.0.2.256",
            )) {
            val invalid = profile.copy(dns = "https://$host:8443/dns-query")
            assertEquals(host, ProfileError.DNS, invalid.validationError())
            assertNull(invalid.dohUrl())
        }
        for (host in listOf("192.0.2.11", "DNS10.Example.org", "010.example.org")) {
            val target = "https://$host:8443/dns-query"
            assertEquals(target, profile.copy(dns = target).checkedProfile().dohUrl())
        }
    }

    @Test
    fun dohRejectsDnsPortAndIpv6UrlLiteralsWithoutRejectingPlainIpv6() {
        for (url in
            listOf(
                "https://dns.example.org:53/dns-query",
                "https://192.0.2.11:53/dns-query",
                "https://[2001:db8::1]:8443/dns-query",
                "https://[::1]/dns-query",
            )) {
            val invalid = profile.copy(dns = url)
            assertEquals(ProfileError.DNS, invalid.validationError())
            assertNull(invalid.dohUrl())
        }
        val raw = profile.copy(dns = "2001:db8::1").checkedProfile()
        assertEquals(listOf("2001:db8::1"), raw.dnsAddresses())
        assertNull(raw.dohUrl())
    }

    @Test
    fun invalidServersCannotSilentlySelectAnUnrelatedResolver() {
        for (value in
            listOf(
                "http://dns.example.org/dns-query",
                "https://dns.example.org",
                "https:///dns-query",
                "https://dns.example.org:0/dns-query",
                "https://dns.example.org:65536/dns-query",
                "https://dns.example.org:/dns-query",
                "https://name:password@dns.example.org/resolve",
                "https://dns.example.org/path#fragment",
                "https://dns.example.org/path?dns=bad",
                "https://dns.example.org/not a path",
                "https://dns.example.org/\npath",
                "https://dns.example.org/" + "x".repeat(2048),
                "https://dns.example.org/dns-query,1.1.1.1",
                "1.1.1.1,https://dns.example.org/dns-query",
                "dns.example.org",
                "1.1.1.1:53",
                "1.1.1.1,",
                "192.0.2.8,192.0.2.9,192.0.2.10,192.0.2.11,192.0.2.12",
            )) {
            val bad = profile.copy(dns = value)
            assertNull(bad.dohUrl())
            assertEquals(ProfileError.DNS, bad.validationError())
            assertTrue(runCatching { bad.checkedProfile() }.isFailure)
        }
    }
}
