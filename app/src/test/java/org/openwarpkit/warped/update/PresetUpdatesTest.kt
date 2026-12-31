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
    fun unavailableSourcesUseTheBuildSnapshotAndLeaveOtherListsAlone() = runBlocking {
        val first = PresetList.domains()
        val second = PresetList.signatures()
        first.replace(domains)
        second.replace(signatures)
        val cached = PresetResponse(domains, "old")
        assertNull(first.refresh(cached) { _, _ -> throw IOException() })
        val packaged =
            javaClass.getResourceAsStream("/warped-domains.txt")!!.bufferedReader().use {
                first.parse(it.readText())
            }
        assertTrue(first.choose("") in packaged)
        assertEquals("<b 0x02>", second.choose("<b 0x01>"))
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
