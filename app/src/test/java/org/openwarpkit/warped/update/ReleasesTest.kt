package org.openwarpkit.warped.update

import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReleasesTest {
    @get:Rule val temp = TemporaryFolder()
    private val sample = "fixture".encodeToByteArray()
    private val digest = MessageDigest.getInstance("SHA-256").digest(sample).toHexString()
    private val url =
        "https://github.com/openwarpkit/warped/releases/download/v0.10/warped_0.10_universal.apk"
    private val metadata =
        """
        {"tag_name":"v0.10","draft":false,"prerelease":false,
         "assets":[{"name":"warped_0.10_universal.apk","browser_download_url":"$url","size":7,"digest":"sha256:$digest"}]}
    """
            .trimIndent()

    @Test
    fun onlyNewStableReleaseOfInstalledVariantIsEligible() {
        assertEquals("0.10", parseRelease(metadata, "0.9", "universal")?.version)
        assertNull(parseRelease(metadata, "0.10.1", "universal"))
        assertNull(parseRelease(metadata, "0.10", "universal"))
        assertNull(parseRelease(metadata, "0.2", "x86_64"))
        assertNull(parseRelease(metadata.replace("false", "true"), "0.2", "universal"))
        assertThrows(IllegalArgumentException::class.java) {
            parseRelease(metadata.replace(url, "https://example.org/other.apk"), "0.2", "universal")
        }
    }

    @Test
    fun apkVariantIsDeterminedByItsOwnLibraries() {
        val abis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        for (abi in abis + "universal") {
            val apk = temp.newFile()
            ZipOutputStream(apk.outputStream()).use { zip ->
                for (arch in if (abi == "universal") abis else listOf(abi)) {
                    zip.putNextEntry(ZipEntry("lib/$arch/libaether_cli.so"))
                    zip.write(sample)
                    zip.closeEntry()
                }
            }
            assertEquals(abi, apkVariant(apk))
        }
    }

    @Test
    fun badOrIncompleteDownloadsNeverBecomeInstallable() {
        val release = requireNotNull(parseRelease(metadata, "0.9", "universal"))
        val file = temp.newFile()
        for (bad in listOf("fixtur", "fixturE", "fixture!")) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { release.writeVerified(bad.byteInputStream(), file) {} }
            }
        }
        runBlocking { release.writeVerified(sample.inputStream(), file) {} }
        assertArrayEquals(sample, file.readBytes())
    }

    @Test
    fun mirrorRetriesKeepTheOriginalAssetAndRespectCancellation() {
        val attempts = mutableListOf<String>()
        val result = runBlocking {
            withReleaseMirrors(url) {
                attempts.add(it)
                if (attempts.size < 3) throw IOException()
                42
            }
        }
        assertEquals(42, result)
        assertEquals(url, attempts.first())
        assertTrue(attempts.drop(1).all { it.endsWith("/$url") })
        var count = 0
        assertThrows(CancellationException::class.java) {
            runBlocking {
                withReleaseMirrors<Unit>(url) {
                    count++
                    throw CancellationException()
                }
            }
        }
        assertEquals(1, count)
    }
}
