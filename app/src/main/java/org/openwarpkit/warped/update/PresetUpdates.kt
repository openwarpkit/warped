package org.openwarpkit.warped.update

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.openwarpkit.warped.ProjectLinks.REPOSITORY
import org.openwarpkit.warped.model.PresetList
import org.openwarpkit.warped.model.ProfileGenerator

internal data class PresetResponse(val text: String, val etag: String?)

private suspend fun fetchPresets(address: String, cached: PresetResponse?): PresetResponse =
    gitHubRequest(address, cached?.etag) { connection ->
        if (connection.responseCode == 304) return@gitHubRequest requireNotNull(cached)
        val length = connection.contentLengthLong
        require(length <= PresetList.MAX_BYTES)
        val bytes = connection.inputStream.use { it.readLimited(PresetList.MAX_BYTES) }
        require(length < 0 || bytes.size.toLong() == length)
        val etag =
            connection.getHeaderField("ETag")?.takeIf {
                it.length in 1..128 && it.all { c -> c.code in 33..126 }
            }
        PresetResponse(bytes.decodeToString(throwOnInvalidSequence = true), etag)
    }

internal suspend fun PresetList.refresh(
    cached: PresetResponse?,
    fetch: suspend (String, PresetResponse?) -> PresetResponse = ::fetchPresets,
): PresetResponse? {
    val url = "https://raw.githubusercontent.com/$REPOSITORY/files/$file"
    return try {
        withReleaseMirrors(url) { address ->
            val response = fetch(address, cached.takeIf { address == url })
            replace(response.text)
            if (address == url) response else response.copy(etag = null)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: java.io.IOException) {
        replace(null)
        null
    }
}

internal suspend fun refreshPresets(context: Context) = coroutineScope {
    val cache = context.getSharedPreferences("generator_presets", Context.MODE_PRIVATE)
    for (list in listOf(ProfileGenerator.signatures, ProfileGenerator.domains)) {
        launch {
            val key = list.file
            val text = cache.getString(key, null)
            val tag = cache.getString("$key.etag", null)
            val cached = if (text != null && tag != null) PresetResponse(text, tag) else null
            val result = list.refresh(cached) ?: return@launch
            if (result.etag != null && result != cached) {
                cache.edit {
                    putString(key, result.text)
                    putString("$key.etag", result.etag)
                }
            }
        }
    }
}
