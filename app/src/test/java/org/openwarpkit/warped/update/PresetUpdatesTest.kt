package org.openwarpkit.warped.update

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.openwarpkit.warped.model.PresetList
import org.openwarpkit.warped.model.ProfileGenerator

class PresetUpdatesTest {
    private val direct = "https://raw.githubusercontent.com/openwarpkit/warped/files/"
    private val domains = "one.example\ntwo.example"
    private val signatures = "<b 0x01>\n<b 0x02>"

    @Test
    fun packagedListsCanRotateWithoutAnyNetwork() {
        for (list in listOf(PresetList.domains(), PresetList.signatures())) {
            val initial = list.choose("")
            assertNotEquals(initial, list.choose(initial))
        }
        val previous = ProfileGenerator.domain()
        assertNotEquals(previous, ProfileGenerator.domain(previous.uppercase()))
    }

    @Test
    fun rejectEmptyPartialInvalidOrOversizeUpdates() {
        val list = PresetList.domains()
        assertEquals(
            listOf("one.example", "two.example"),
            list.parse("\uFEFFONE.EXAMPLE\r\ntwo.example\n\none.example"),
        )
        for (text in
            listOf(
                "",
                "a.b\nA.B",
                "$domains\n127.0.0.1",
                "$domains\nhttps://bad.example",
                "$domains\n<html>",
                " ".repeat(PresetList.MAX_BYTES + 1),
            )) {
            assertThrows(IllegalArgumentException::class.java) { list.parse(text) }
        }
        val i1 = PresetList.signatures()
        for (extra in
            listOf(
                "<b 0x01a>",
                "<b 0x00><t>",
                "<b 0xzz>",
                "<b 0x" + "ab".repeat(2049) + ">",
                "<r 0>",
                "I1 = <b 0xff>",
            )) {
            assertThrows(IllegalArgumentException::class.java) { i1.parse("$signatures\n$extra") }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { ByteArray(101).inputStream().readLimited(100) }
        }
    }

    @Test
    fun rawUpdatesAreAppliedAndNotModifiedResponsesReuseValidatedData() = runBlocking {
        val list = PresetList.domains()
        val response = PresetResponse(domains, "tag")
        val first =
            list.refresh(null) { url, cached ->
                assertEquals(direct + "domains.txt", url)
                assertNull(cached)
                response
            }
        assertEquals("one.example", list.choose("two.example"))
        val second = PresetList.domains()
        assertSame(response, second.refresh(first) { _, cached -> requireNotNull(cached) })
        assertEquals("two.example", second.choose("one.example"))
        second.refresh(first) { _, _ -> PresetResponse("three.example\nfour.example", "new") }
        assertEquals("four.example", second.choose("three.example"))
    }

    @Test
    fun retryInvalidRawAndUnavailableMirrorWithoutLeakingRawValidator() = runBlocking {
        val list = PresetList.signatures()
        val attempts = mutableListOf<String>()
        val old = PresetResponse(signatures, "old")
        val result =
            list.refresh(old) { address, cached ->
                attempts.add(address)
                if (address == direct + "i1.txt") {
                    assertSame(old, cached)
                    PresetResponse("<html>", "bad")
                } else {
                    assertNull(cached)
                    if (attempts.size == 2) throw IOException()
                    PresetResponse(signatures, "mirror-tag")
                }
            }
        assertEquals(3, attempts.size)
        assertTrue(attempts.drop(1).all { it.endsWith("/" + direct + "i1.txt") })
        assertEquals(PresetResponse(signatures, null), result)
        assertEquals("<b 0x01>", list.choose("<b 0x02>"))
    }

    @Test
    fun bothListsAreRestoredBeforeNetworkAndSurviveInvalidResponses() = runBlocking {
        val saved =
            mapOf("domains.txt" to domains, "domains.txt.etag" to "old", "i1.txt" to signatures)
        val hosts = PresetList.domains()
        val packets = PresetList.signatures()
        val hostCache = hosts.restore(saved)
        val packetCache = packets.restore(saved)
        assertEquals(PresetResponse(domains, "old"), hostCache)
        assertEquals(PresetResponse(signatures, null), packetCache)
        assertEquals("one.example", hosts.choose("two.example"))
        assertEquals("<b 0x01>", packets.choose("<b 0x02>"))
        assertNull(hosts.refresh(hostCache) { _, _ -> throw IOException() })
        assertNull(
            packets.refresh(packetCache) { _, validator ->
                assertNull(validator)
                PresetResponse("<html>", "bad")
            },
        )
        assertEquals("two.example", hosts.choose("one.example"))
        assertEquals("<b 0x02>", packets.choose("<b 0x01>"))
    }

    @Test
    fun onlyMissingOrInvalidLocalDataUsesBuiltInList() = runBlocking {
        val saved = mapOf("i1.txt" to signatures, "domains.txt.etag" to "orphan")
        val packets = PresetList.signatures()
        assertNotNull(packets.restore(saved))
        for (entry in listOf(null, "invalid", 42)) {
            val hosts = PresetList.domains()
            val cached = hosts.restore(saved + ("domains.txt" to entry))
            assertNull(cached)
            assertNull(
                hosts.refresh(cached) { _, validator ->
                    assertNull(validator)
                    throw IOException()
                },
            )
            val packaged =
                javaClass.getResourceAsStream("/warped-domains.txt")!!.bufferedReader().use {
                    hosts.parse(it.readText())
                }
            assertTrue(hosts.choose("") in packaged)
            assertEquals("<b 0x01>", packets.choose("<b 0x02>"))
        }
    }

    @Test
    fun invalidValidatorDoesNotDiscardValidSavedText() {
        val hosts = PresetList.domains()
        val saved = mapOf("domains.txt" to domains, "domains.txt.etag" to "bad\nheader")
        assertEquals(PresetResponse(domains, null), hosts.restore(saved))
        assertEquals("one.example", hosts.choose("two.example"))
    }

    @Test
    fun cancellationStopsAllRetries() {
        var attempts = 0
        assertThrows(CancellationException::class.java) {
            runBlocking {
                PresetList.signatures().refresh(null) { _, _ ->
                    attempts++
                    throw CancellationException()
                }
            }
        }
        assertEquals(1, attempts)
    }
}
