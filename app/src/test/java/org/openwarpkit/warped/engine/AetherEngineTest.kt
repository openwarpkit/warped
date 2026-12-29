package org.openwarpkit.warped.engine

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AetherEngineTest {
    private val address = "127.0.0.1:27412"
    private val arguments =
        listOf(
            "--bind",
            address,
            "--config",
            File("profile/identity.toml").absolutePath,
            "--native-lib-dir",
            File("native").absolutePath,
        )

    @Test
    fun handoffRequiresSuccessfulMigrationAndListenerInTheSameConnection() {
        val events = CliEvents(address, true)
        val ready = "[+] socks5 server listening on $address"
        val migrated = "[+] [handoff] moved to this line, local -> remote"
        events.accept("[handoff] quic handshake done through the helper")
        events.accept(ready)
        assertEquals(EngineSnapshot(EngineState.STARTING), events.snapshot)
        events.accept(migrated)
        events.accept("[-] MASQUE tunnel ended: validation; reconnecting")
        events.accept(ready)
        assertEquals(EngineSnapshot(EngineState.STARTING), events.snapshot)
        events.accept(migrated)
        events.accept("[+] socks5 server listening on 127.0.0.1:27413")
        assertEquals(EngineState.STARTING, events.snapshot.state)
        events.accept(ready)
        assertEquals(EngineSnapshot(EngineState.READY, true), events.snapshot)
        events.accept("[-] MASQUE tunnel closed; reconnecting")
        events.accept(ready)
        assertEquals(EngineSnapshot(EngineState.RECONNECTING), events.snapshot)
        events.accept(migrated)
        events.accept(ready)
        assertEquals(EngineSnapshot(EngineState.READY, true), events.snapshot)
    }

    @Test
    fun directWireguardReportsStatsAndRecoveryWithNoHandoff() {
        val events = CliEvents(address, false)
        events.accept("[+] socks5 server listening on $address")
        events.accept("[=] up 1.5 KiB down 1.0 MiB uptime 00:00:05")
        assertEquals(EngineSnapshot(EngineState.READY, false, 1536, 1048576), events.snapshot)
        events.accept("[=] up x down y uptime 00:00:10")
        events.accept("[-] WireGuard tunnel ended: network; reconnecting")
        assertEquals(
            EngineSnapshot(EngineState.RECONNECTING, false, 1536, 1048576),
            events.snapshot,
        )
        assertNull(events.snapshot.error)
    }

    @Test
    fun credentialValuesAreAbsentFromTheExecutableArguments() {
        val proxy = "socks5://user:secret@127.0.0.1:6543"
        val request =
            EngineRequest(
                arguments +
                    listOf(
                        "--masque",
                        "--h3",
                        "--handshake-via",
                        proxy,
                        "--team",
                        "example",
                        "--access-token",
                        "token",
                    ),
                null,
            )
        val builder = request.cliBuilder()
        assertEquals(proxy, builder.environment()["AETHER_HANDSHAKE_VIA"])
        assertEquals("example", builder.environment()["AETHER_TEAM"])
        assertEquals("token", builder.environment()["AETHER_ACCESS_TOKEN"])
        assertTrue(builder.command().contains("--h3"))
        for (secret in listOf(proxy, "example", "token")) {
            assertFalse(secret in builder.command())
        }
    }

    @Test
    fun rejectsInvalidSignatureSyntaxAndCapsGeneratedSize() {
        val valid = ManualNoise(0, 0, 0, i2 = "<b 0x0001><t><rd 2><rc 8-10>", i4 = "<c>")
        assertTrue(valid.isValid())
        assertTrue(valid.copy(i1 = "<r 2048>").isValid())
        assertTrue(valid.copy(i1 = "<d><ds><dz 2>").isValid())
        for (invalid in
            listOf(
                "<b 0x>",
                "<b A>",
                "<b ZZ>",
                "<r 2048><t>",
                "garbage",
                "<r 3-1>",
                "<r 2",
                "<z>",
            )) {
            assertFalse(invalid, valid.copy(i5 = invalid).isValid())
        }
        assertFalse(valid.copy(jc = -1).isValid())
        assertFalse(valid.copy(jc = 129).isValid())
        assertFalse(valid.copy(jmin = 10, jmax = 9).isValid())
        assertFalse(valid.copy(jmax = 2049).isValid())
    }

    @Test
    fun allManualParametersArePassedToTheNativeSessionWithNoProfileRetry() {
        val manual = ManualNoise(7, 10, 15, "<t>", "", "<b 0x02>", "", "<r 1>")
        val request = EngineRequest(arguments + "--wg", manual)
        assertNull(request.validate())
        val body = Json.parseToJsonElement(request.payload().decodeToString()).jsonObject
        val fields = body.getValue("manual").jsonObject
        val signatures = fields.getValue("signatures").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(manual.signatures, signatures)
        assertEquals("7", fields.getValue("jc").jsonPrimitive.content)
        assertEquals("10", fields.getValue("jmin").jsonPrimitive.content)
        assertEquals("15", fields.getValue("jmax").jsonPrimitive.content)
        assertTrue("--no-profile-retry" in request.coreArguments())
    }

    @Test
    fun invalidCombinationsNeverLaunchTheCore() {
        val engine = AetherEngine { error("unexpected start") }
        for (unsupported in listOf("--wg", "--gool-classic", "--h2", "-6", "--tor-reverse")) {
            val handle = engine.start(arguments + listOf(unsupported, "--handshake-via", "DE"))
            assertEquals(failure("INVALID_HANDOFF"), engine.poll(handle))
            engine.release(handle)
        }
        val invalid = engine.start(arguments + "--masque", ManualNoise(1, 10, 15))
        assertEquals(failure("INVALID_NOISE"), engine.poll(invalid))
        engine.release(invalid)
        val duplicate = engine.start(arguments + listOf("--bind", "0.0.0.0:8800"))
        assertEquals(failure("INVALID_BIND"), engine.poll(duplicate))
        engine.release(duplicate)
    }

    @Test
    fun staleHandlesCannotInterruptAnotherTunnel() {
        var stopped = 0
        var closed = 0
        val engine = AetherEngine {
            object : EngineSession {
                override fun poll() = EngineSnapshot(EngineState.READY)

                override fun stop() {
                    stopped++
                }

                override fun close() {
                    closed++
                }
            }
        }
        val first = engine.start(arguments + "--wg")
        engine.stop(first)
        engine.release(first)
        val next = engine.start(arguments + "--masque")
        engine.release(first)
        engine.stop(first)
        assertEquals(EngineState.STOPPED, engine.poll(first).state)
        assertEquals(EngineState.READY, engine.poll(next).state)
        assertEquals(1, stopped)
        assertEquals(1, closed)
        engine.release(next)
        assertEquals(2, closed)
    }

    @Test
    fun nativeStateMappingFailsClosed() {
        assertEquals(
            EngineSnapshot(EngineState.READY, true),
            decodeSnapshot(longArrayOf(1, 1, 0, 0, 0)),
        )
        assertEquals(
            EngineSnapshot(EngineState.RECONNECTING),
            decodeSnapshot(longArrayOf(2, 1, 0, 0, 0)),
        )
        assertEquals(failure("CORE_HANDOFF"), decodeSnapshot(longArrayOf(4, 0, 0, 0, 5)))
        assertEquals(failure("CORE_ABI"), decodeSnapshot(longArrayOf(1, 1, 0)))
    }

    @Test
    fun reportsNativeProgressSeparatelyFromTerminalErrors() {
        val expected =
            listOf(
                "DNS_FAILED",
                "REGISTERING",
                "SCANNING",
                "HANDSHAKE",
                "NO_ENDPOINT",
                "GATEWAY_TIMEOUT",
                "CORE_MASQUE",
                "CORE_WIREGUARD",
                "HANDSHAKE_REPLY",
                "HANDOFF_FAILED",
            )
        expected.forEachIndexed { i, name ->
            val code = 15L + i
            val snapshot = decodeSnapshot(longArrayOf(0, 0, 0, 0, code))
            assertEquals(name, snapshot.event)
            assertNull(snapshot.error)
            assertFalse(snapshot.handoffComplete)
            assertNull(decodeSnapshot(longArrayOf(4, 0, 0, 0, code)).event)
        }
        assertNull(decodeSnapshot(longArrayOf(0, 0, 0, 0, Long.MAX_VALUE)).event)
        assertEquals(failure("CORE_DNS"), decodeSnapshot(longArrayOf(4, 0, 0, 0, 15)))
    }
}
