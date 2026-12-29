package org.openwarpkit.warped.control

import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.openwarpkit.warped.model.Noise
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.vpn.EntryError

class ConnectionLogTest {
    private val moment = Instant.parse("2026-01-02T03:04:05Z")

    @Test
    fun allEventsUseTheProfileObfuscationSettingOnlyForWireGuard() {
        for (protocol in Protocol.entries) {
            for (noise in Noise.entries) {
                val log = ConnectionLog { moment }
                val profile =
                    WarpProfile(name = "private-profile", protocol = protocol, noise = noise)
                val obfuscated = protocol == Protocol.WIREGUARD && noise != Noise.OFF
                val label = if (obfuscated) "AmneziaWG" else protocol.name
                for (code in ConnectionCode.entries) {
                    log.addForProfile(code.name, profile)
                    val event = log.events.value.last()
                    assertEquals(protocol, event.protocol)
                    assertEquals(obfuscated, event.obfuscated)
                    assertEquals(code, event.code)
                }
                assertEquals(
                    ConnectionCode.entries.takeLast(100).map { "$moment $label ${it.name}" },
                    log.export().lines(),
                )
            }
        }
    }

    @Test
    fun profileSecretsAndUnknownSignalsCannotEnterEventsOrClipboard() {
        val log = ConnectionLog { moment }
        val profile =
            WarpProfile(
                name = "profile-secret",
                protocol = Protocol.WIREGUARD,
                noise = Noise.MANUAL,
                team = "team-secret",
                accessToken = "credential-secret",
                proxyUrl = "socks5://user:secret@localhost:1234",
                dns = "https://dns.example/account-secret",
            )
        log.addForProfile("NETWORK_MISSING", profile)
        log.addForProfile("ENTRY_MISSING", profile)
        log.addForProfile("BLOCKED", profile)
        log.addForProfile("CORE_IO\nSECRET", profile)
        log.addForProfile("SECRET", null)
        assertEquals(
            listOf(
                "$moment AmneziaWG NETWORK_MISSING",
                "$moment AmneziaWG ENTRY_MISSING",
                "$moment AmneziaWG BLOCKED",
                "$moment AmneziaWG FAILED",
                "$moment FAILED",
            ),
            log.export().lines(),
        )
        val history = log.events.value.toString()
        for (privateDetail in
            listOf(
                profile.name,
                profile.id,
                profile.team,
                profile.accessToken,
                profile.proxyUrl,
                profile.dns,
                "SECRET",
            )) {
            assertFalse(history.contains(privateDetail))
        }
        assertNull(log.events.value.last().protocol)
        assertFalse(log.events.value.last().obfuscated)
    }

    @Test
    fun userControlledDetailsNeverReachHistoryOrClipboard() {
        val log = ConnectionLog { moment }
        val unsafe =
            listOf(
                "https://provider.example/device?token=private",
                "socks5://alice:secret@127.0.0.1:4123",
                "CORE_IO 192.0.2.24",
                "CORE_CONFIG\nSTARTING",
                "CONNECTED\u0000example.org",
                "https://dns.example/dns-query",
                "actual-profile",
                "a".repeat(65_536),
            )
        unsafe.forEach { log.add(it) }
        val lines = log.export().lines()
        assertEquals(unsafe.size, lines.size)
        assertTrue(lines.all { it == "$moment FAILED" })
        assertTrue(log.events.value.all { it.code == ConnectionCode.FAILED && it.protocol == null })
        unsafe.forEach { assertFalse(log.events.value.toString().contains(it)) }
    }

    @Test
    fun duplicateTimesKeepInsertionOrderAndTheMostRecentHundredEvents() {
        val log = ConnectionLog { moment }
        repeat(168) { log.add(if (it % 2 == 0) "STARTING" else "CONNECTED", Protocol.MASQUE_H3) }
        val events = log.events.value
        assertEquals((69L..168L).toList(), events.map { it.sequence })
        assertEquals("$moment MASQUE_H3 STARTING", log.export().lines().first())
        assertEquals("$moment MASQUE_H3 CONNECTED", log.export().lines().last())
    }

    @Test
    fun clearingAffectsTheExportAndDoesNotPersistAcrossInstances() {
        val log = ConnectionLog { moment }
        log.add("CORE_WIREGUARD", Protocol.WIREGUARD)
        assertEquals("$moment WIREGUARD CORE_WIREGUARD", log.export())
        assertTrue(ConnectionLog().events.value.isEmpty())
        log.clear()
        assertTrue(log.events.value.isEmpty())
        assertEquals("", log.export())
        log.add("CORE_NO_ENDPOINT")
        assertEquals(ConnectionCode.CORE_NO_ENDPOINT, log.events.value.single().code)
        assertEquals(2L, log.events.value.single().sequence)
    }

    @Test
    fun knownEngineAndEntryReasonsRoundTripWithoutArbitraryStringAcceptance() {
        for (code in ConnectionCode.entries) assertEquals(code, ConnectionCode.from(code.name))
        for (entry in EntryError.entries) assertEquals(
            "ENTRY_${entry.name}",
            ConnectionCode.from("ENTRY_${entry.name}").name,
        )
        assertEquals(ConnectionCode.FAILED, ConnectionCode.from("CORE_RANDOM"))
    }

    @Test
    fun concurrentWritersCannotExceedTheBoundOrLoseRecordsAtTheSameTimestamp() {
        val log = ConnectionLog { moment }
        val pool = Executors.newFixedThreadPool(4)
        val start = CountDownLatch(1)
        try {
            val workers =
                List(4) {
                    pool.submit {
                        start.await()
                        repeat(250) { log.add("RECONNECTING", Protocol.WIREGUARD) }
                    }
                }
            start.countDown()
            workers.forEach { it.get(5, TimeUnit.SECONDS) }
            assertEquals((901L..1000L).toList(), log.events.value.map { it.sequence })
            assertEquals(100, log.export().lines().size)
        } finally {
            pool.shutdownNow()
        }
    }
}
