package org.openwarpkit.warped.update

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.openwarpkit.warped.BuildConfig
import org.openwarpkit.warped.ProjectLinks.REPOSITORY
import org.openwarpkit.warped.model.PresetList
import org.openwarpkit.warped.model.ProfileGenerator

internal data class PresetResponse(val text: String, val etag: String?)

internal typealias PresetFetch = suspend (String, PresetResponse?) -> PresetResponse

private fun String.validEtag() = length in 1..128 && all { it.code in 33..126 }

internal fun PresetList.restore(saved: Map<String, *>): PresetResponse? {
    val text = saved[file] as? String ?: return null
    try {
        replace(text)
    } catch (_: IllegalArgumentException) {
        return null
    }
    val etag = (saved["$file.etag"] as? String)?.takeIf { it.validEtag() }
    return PresetResponse(text, etag)
}

private suspend fun fetchPresets(address: String, cached: PresetResponse?): PresetResponse =
    gitHubRequest(address, cached?.etag) { connection ->
        if (connection.responseCode == 304) return@gitHubRequest requireNotNull(cached)
        val length = connection.contentLengthLong
        require(length <= PresetList.MAX_BYTES)
        val bytes = connection.inputStream.use { it.readLimited(PresetList.MAX_BYTES) }
        require(length < 0 || bytes.size.toLong() == length)
        val etag = connection.getHeaderField("ETag")?.takeIf { it.validEtag() }
        PresetResponse(bytes.decodeToString(throwOnInvalidSequence = true), etag)
    }

internal suspend fun PresetList.refresh(
    cached: PresetResponse?,
    fetch: PresetFetch = ::fetchPresets,
): PresetResponse? {
    val url = "https://raw.githubusercontent.com/$REPOSITORY/files/$file"
    return try {
        withReleaseMirrors(url) { address ->
            val response = fetch(address, cached?.takeIf { address == url && it.etag != null })
            currentCoroutineContext().ensureActive()
            replace(response.text)
            if (address == url) response else response.copy(etag = null)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: java.io.IOException) {
        null
    }
}

internal fun PresetList.startUpdates(
    cache: SharedPreferences,
    scope: CoroutineScope,
    fetch: PresetFetch? = if (BuildConfig.DEBUG) null else ::fetchPresets,
) {
    val cached = restore(cache.all)
    if (fetch == null) return
    scope.launch(Dispatchers.IO) {
        val result = refresh(cached, fetch) ?: return@launch
        if (result != cached) {
            cache.edit(commit = true) {
                putString(file, result.text)
                putString("$file.etag", result.etag)
            }
        }
    }
}

internal fun startPresetUpdates(context: Context, scope: CoroutineScope) {
    val cache = context.getSharedPreferences("generator_presets", Context.MODE_PRIVATE)
    ProfileGenerator.signatures.startUpdates(cache, scope)
    ProfileGenerator.domains.startUpdates(cache, scope)
}
