package org.openwarpkit.warped.model

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test
import org.openwarpkit.warped.engine.QuicInitial

class ProfileGeneratorTest {
    @Test
    fun freshProfilesAndPresetRotation() {
        val p = ProfileGenerator.create("WARP", Protocol.WIREGUARD, true)
        assertEquals(Noise.MANUAL, p.noise)
        assertEquals(ManualSettings(7, 40, 70, p.manual.i1), p.manual)
        assertTrue(p.manual.i1.isNotEmpty())
        assertNotEquals(p.manual.i1, ProfileGenerator.signature(p.manual.i1))
        assertTrue(p.manual.toNoise().isValid())
        assertNull(p.validationError())
        assertEquals("WARP 3", ProfileGenerator.name(listOf(p, p.copy(name = "warp 2"))))
        assertEquals(IpMode.DUAL, p.trafficIp)
        assertNotEquals(
            Noise.MANUAL,
            ProfileGenerator.create("WARP", Protocol.MASQUE_H3, true).noise,
        )
    }

    @Test
    fun endpointsRespectPoolsAndRotateBothParts() {
        val random = Random(73)
        for (protocol in listOf(Protocol.WIREGUARD, Protocol.MASQUE_H3, Protocol.MASQUE_H2)) {
            var last = ""
            repeat(500) {
                val next = ProfileGenerator.endpoint(protocol, last, random = random)
                val host = next.substringBeforeLast(':')
                val port = next.substringAfterLast(':')
                assertNotEquals(last.substringBeforeLast(':'), host)
                assertNotEquals(last.substringAfterLast(':'), port)
                if (protocol != Protocol.WIREGUARD) {
                    assertTrue(
                        host.substringBeforeLast('.') in listOf("162.159.198", "162.159.199"),
                    )
                    assertTrue(port.toInt() in listOf(443, 500, 1701, 4500, 4443, 8443, 8095))
                }
                assertNull(
                    WarpProfile(name = "WARP", protocol = protocol, endpoint = next)
                        .validationError(),
                )
                last = next
            }
        }
    }

    @Test
    fun domainGenerationMatchesReferenceForShortAndLongFrames() {
        assertNull(QuicInitial.domain("127.0.0.1"))
        assertNull(QuicInitial.domain("https://example.org/a"))
        assertEquals("example.org", QuicInitial.domain(" Example.ORG. "))
        assertTrue(ManualSettings(i1 = QuicInitial.generate("example.org")).toNoise().isValid())
        assertEquals(
            "<b 0xc100000001012a0000327edddf70af90816fdcd4676f805b7aad49f2737723a205126cee1edb379" +
                "ef9d867afe44ffb623e3d6c6004420a6e9cc92541>",
            QuicInitial.generate("example.org", 42),
        )
        assertEquals(
            "<b 0xc400000001010000002a78886f6babe123578cdc69eb3a3fc2b0d6c781d9a7042129330540b9fca" +
                "9758dd5c4b5596dde2018aa24>",
            QuicInitial.generate("a.b", 0),
        )
        assertEquals(
            "<b 0xce0000000101ff0000406a2c5d093f53d666f03a024f056098febf6c4db2e28df2f0fbdd9ec86de" +
                "bfcd2c20fc119fea9803ed255b402378192fd717d38e2bfcd5d5c58742697e8b178662ce2cb02d816a2d" +
                "4c1c7b3127e754f7c5a119144655e7f68d8fd3c853334b15e797f8d0c5927dd8f95f123>",
            QuicInitial.generate("g".repeat(62) + ".org", -1),
        )
    }
}
