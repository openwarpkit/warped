package org.openwarpkit.warped.update

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipFile
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*
import org.openwarpkit.warped.ProjectLinks
import org.openwarpkit.warped.ProjectLinks.REPOSITORY

private const val LATEST = "https://api.github.com/repos/$REPOSITORY/releases/latest"
private val mirrors = listOf("gh-proxy.com", "gh-proxy.org")
private val supported = setOf("arm64-v8a", "armeabi-v7a", "x86_64")
private val versionPattern =
    Regex("""(?:android-)?v?(0|[1-9][0-9]{0,3})\.(0|[1-9][0-9]{0,2})(?:\.(0|[1-9][0-9]{0,2}))?""")

internal fun apkVariant(apk: File): String =
    ZipFile(apk).use { zip ->
        val abis = supported.filter { zip.getEntry("lib/$it/libaether_cli.so") != null }
        if (abis.size == supported.size) "universal" else abis.single()
    }

private fun versionNumber(tag: String): Long {
    val match = requireNotNull(versionPattern.matchEntire(tag))
    return match.groupValues.drop(1).fold(0L) { acc, digit ->
        acc * 1000 + (digit.toLongOrNull() ?: 0L)
    }
}

internal data class Release(
    val version: String,
    val variant: String,
    val url: String,
    val size: Long,
    val sha256: String,
)

internal fun parseRelease(text: String, installed: String, variant: String): Release? {
    val json = Json.parseToJsonElement(text).jsonObject
    if (
        json.getValue("draft").jsonPrimitive.boolean ||
            json.getValue("prerelease").jsonPrimitive.boolean
    )
        return null
    val tag = json.getValue("tag_name").jsonPrimitive.content
    if (versionNumber(tag) <= versionNumber(installed)) return null
    require(variant in supported || variant == "universal")
    val version = tag.removePrefix("android-").removePrefix("v")
    val name = "warped_${version}_$variant.apk"
    val asset =
        json
            .getValue("assets")
            .jsonArray
            .map { it.jsonObject }
            .singleOrNull { it["name"]?.jsonPrimitive?.content == name } ?: return null
    val url = "${ProjectLinks.SOURCE}/releases/download/$tag/$name"
    require(asset.getValue("browser_download_url").jsonPrimitive.content == url)
    val size = asset.getValue("size").jsonPrimitive.long
    require(size in 1L..512L * 1024 * 1024)
    val digest = asset.getValue("digest").jsonPrimitive.content
    require(digest.matches(Regex("sha256:[0-9a-f]{64}")))
    return Release(version, variant, url, size, digest.substringAfter(':'))
}

internal suspend fun <T> withReleaseMirrors(url: String, action: suspend (String) -> T): T {
    var failure: Exception? = null
    for (address in listOf(url) + mirrors.map { "https://$it/$url" }) {
        currentCoroutineContext().ensureActive()
        try {
            return action(address)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            failure = e
        }
    }
    throw IOException("Release unavailable", failure)
}

private suspend fun <T> fetch(url: String, read: suspend (InputStream) -> T): T =
    gitHubRequest(url) { connection -> connection.inputStream.use { read(it) } }

internal suspend fun <T> gitHubRequest(
    url: String,
    etag: String? = null,
    read: suspend (HttpsURLConnection) -> T,
): T {
    var current = URL(url)
    repeat(6) {
        currentCoroutineContext().ensureActive()
        require(
            current.protocol == "https" &&
                current.userInfo == null &&
                current.port in setOf(-1, 443),
        )
        require(
            current.host in mirrors ||
                current.host in
                    setOf(
                        "github.com",
                        "api.github.com",
                        "raw.githubusercontent.com",
                        "release-assets.githubusercontent.com",
                        "objects.githubusercontent.com",
                        "github-releases.githubusercontent.com",
                    ),
        )
        val connection = current.openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 5000
            connection.readTimeout = 15000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (etag != null) connection.setRequestProperty("If-None-Match", etag)
            when (connection.responseCode) {
                200 -> return read(connection)
                304 -> {
                    require(etag != null)
                    return read(connection)
                }
                301,
                302,
                303,
                307,
                308 -> current = URL(current, requireNotNull(connection.getHeaderField("Location")))
                else -> throw IOException()
            }
        } finally {
            connection.disconnect()
        }
    }
    throw IOException()
}

internal suspend fun InputStream.readLimited(limit: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val bytes = ByteArray(8192)
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = read(bytes)
        if (count < 0) break
        require(output.size() + count <= limit)
        output.write(bytes, 0, count)
    }
    return output.toByteArray()
}

internal suspend fun latestRelease(installed: String, variant: String): Release? =
    withReleaseMirrors(LATEST) { address ->
        fetch(address) { input ->
            parseRelease(input.readLimited(1024 * 1024).decodeToString(), installed, variant)
        }
    }

internal suspend fun Release.writeVerified(
    stream: InputStream,
    file: File,
    progress: (Float) -> Unit,
) {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var length = 0L
    file.outputStream().use { output ->
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = stream.read(buffer)
            if (n < 0) break
            length += n
            require(length <= size)
            digest.update(buffer, 0, n)
            output.write(buffer, 0, n)
            progress(length.toFloat() / size)
        }
    }
    require(length == size && digest.digest().toHexString() == sha256)
}

internal suspend fun Release.download(
    directory: File,
    validate: (File) -> Unit,
    progress: (Float) -> Unit,
): File {
    check(directory.isDirectory || directory.mkdirs())
    return withReleaseMirrors(url) { address ->
        val part = File.createTempFile("download-", ".apk", directory)
        try {
            progress(0f)
            fetch(address) { writeVerified(it, part, progress) }
            validate(part)
            val result = File(directory, "warped.apk")
            check(part.renameTo(result))
            result
        } finally {
            part.delete()
        }
    }
}
