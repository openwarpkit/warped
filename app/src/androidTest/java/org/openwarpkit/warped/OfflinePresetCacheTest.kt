package org.openwarpkit.warped

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.model.PresetList
import org.openwarpkit.warped.update.PresetResponse
import org.openwarpkit.warped.update.startUpdates

@RunWith(AndroidJUnit4::class)
class OfflinePresetCacheTest {
    @Test
    fun rawAndMirrorSurviveRestartAndFailedUpdatesIndependently() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "preset-cache-test"
        context.deleteSharedPreferences(name)
        val cache = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val signatures = "<b 0x01>\n<b 0x02>"
        val hosts = "one.example\ntwo.example"
        try {
            coroutineScope {
                PresetList.signatures().startUpdates(cache, this) { _, _ ->
                    PresetResponse("<b 0x03>\n<b 0x04>", "raw-tag")
                }
            }
            assertEquals("raw-tag", cache.getString("i1.txt.etag", null))
            assertFalse(cache.contains("domains.txt"))
            coroutineScope {
                PresetList.signatures().startUpdates(cache, this) { url, previous ->
                    if (url.startsWith("https://raw.githubusercontent.com/")) {
                        assertEquals("raw-tag", previous?.etag)
                        throw IOException()
                    }
                    assertNull(previous)
                    PresetResponse(signatures, "mirror-tag")
                }
                PresetList.domains().startUpdates(cache, this) { _, _ ->
                    PresetResponse(hosts, null)
                }
            }
            assertEquals(mapOf("i1.txt" to signatures, "domains.txt" to hosts), cache.all)
            val packets = PresetList.signatures()
            val domains = PresetList.domains()
            coroutineScope {
                packets.startUpdates(cache, this) { _, previous ->
                    assertNull(previous)
                    throw IOException()
                }
                domains.startUpdates(cache, this) { _, _ -> PresetResponse("<html>", "bad") }
                assertEquals("<b 0x01>", packets.choose("<b 0x02>"))
                assertEquals("one.example", domains.choose("two.example"))
            }
            assertEquals("<b 0x02>", packets.choose("<b 0x01>"))
            assertEquals("two.example", domains.choose("one.example"))
            assertEquals(mapOf("i1.txt" to signatures, "domains.txt" to hosts), cache.all)
            coroutineScope {
                domains.startUpdates(cache, this) { _, _ ->
                    PresetResponse("three.example\nfour.example", "new-tag")
                }
            }
            assertEquals("three.example", domains.choose("four.example"))
            assertEquals("new-tag", cache.getString("domains.txt.etag", null))
            assertEquals(signatures, cache.getString("i1.txt", null))
        } finally {
            context.deleteSharedPreferences(name)
        }
    }
}
