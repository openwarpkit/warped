package org.openwarpkit.warped.storage

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.openwarpkit.warped.subscription.SubscriptionImporter

class WarpRepository
internal constructor(
    private val vault: WarpVault,
    private val importer: SubscriptionImporter = SubscriptionImporter(),
) {
    constructor(directory: File) : this(ProfileVault(directory))

    constructor(
        context: Context,
    ) : this(ProfileVault(context.noBackupFilesDir), SubscriptionImporter(context))

    private val mutex = Mutex()
    private val imports = ConcurrentHashMap<String, CompletableDeferred<Result<String>>>()
    private val latest = MutableStateFlow<WarpData?>(null)
    val data = latest.asStateFlow()

    suspend fun read(): WarpData =
        withContext(Dispatchers.IO) {
            mutex.withLock { latest.value ?: vault.load().also { latest.value = it } }
        }

    suspend fun change(transform: (WarpData) -> WarpData): WarpData =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val before = latest.value ?: vault.load()
                val after = transform(before)
                currentCoroutineContext().ensureActive()
                if (before != after) vault.save(after)
                latest.value = after
                after
            }
        }

    suspend fun add(input: String, preset: Boolean = false): String {
        val url = importer.sourceUrl(input)?.toExternalForm()
        if (url == null) {
            val item = importer.importSource(input)
            change { it.put(item) }
            return item.id
        }
        val pending = CompletableDeferred<Result<String>>()
        while (true) {
            currentCoroutineContext().ensureActive()
            val shared = imports.putIfAbsent(url, pending) ?: break
            val result = shared.await()
            if (result.exceptionOrNull() !is CancellationException) return result.getOrThrow()
        }
        val result = runCatching { publish(input, url, preset) }
        imports.remove(url, pending)
        pending.complete(result)
        return result.getOrThrow()
    }

    private suspend fun publish(input: String, url: String, preset: Boolean): String {
        val original = read().subscriptions.firstOrNull { it.url == url }
        if (preset && original != null) return original.id
        val item = importer.importSource(input, original, preset || original?.preset == true)
        val published = change { current ->
            val existing = current.subscriptions.firstOrNull { it.url == url }
            check(original == null || original == existing)
            if (existing != null && original == null) current else current.put(item)
        }
        return published.subscriptions.first { it.url == url }.id
    }

    suspend fun refresh(id: String) = refresh(id, scheduled = false)

    internal suspend fun refresh(id: String, scheduled: Boolean) {
        val saved = read()
        if (scheduled && !saved.settings.refreshSubscriptions) return
        val source = saved.subscriptions.firstOrNull { it.id == id } ?: return
        val refreshed = importer.refresh(source)
        change { current ->
            if (scheduled && !current.settings.refreshSubscriptions) current
            else if (source in current.subscriptions) current.put(refreshed) else current
        }
    }
}
