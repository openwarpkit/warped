package org.openwarpkit.warped.storage

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.openwarpkit.warped.subscription.SubscriptionImporter

class WarpRepository(directory: File) {
    private val mutex = Mutex()
    private val vault = ProfileVault(directory)
    private val importer = SubscriptionImporter()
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
                if (before != after) vault.save(after)
                latest.value = after
                after
            }
        }

    suspend fun add(input: String): String {
        val original = read().subscriptions.firstOrNull { it.url == input.trim() }
        val item = importer.importSource(input, original)
        change { current ->
            check(original == null || original in current.subscriptions)
            current.put(item)
        }
        return item.id
    }

    suspend fun refresh(id: String) {
        val source = read().subscriptions.firstOrNull { it.id == id } ?: return
        val refreshed = importer.refresh(source)
        change { current ->
            if (source in current.subscriptions) current.put(refreshed) else current
        }
    }
}
