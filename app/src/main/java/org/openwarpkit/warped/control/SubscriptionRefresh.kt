package org.openwarpkit.warped.control

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.openwarpkit.warped.storage.WarpRepository
import org.openwarpkit.warped.warped

internal class SubscriptionSchedule(private val apply: suspend (Boolean) -> Unit) {
    private val mutex = Mutex()
    private var scheduled: Boolean? = null

    suspend fun sync(enabled: () -> Boolean, onFailure: () -> Unit) {
        mutex.withLock {
            val next = enabled()
            if (scheduled == next) return
            scheduled = null
            try {
                apply(next)
                scheduled = next
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onFailure()
            }
        }
    }
}

internal suspend fun WarpRepository.refreshScheduled(runAttemptCount: Int): Boolean {
    val saved = read()
    if (!saved.settings.refreshSubscriptions) return false
    var retry = false
    for (source in saved.subscriptions) {
        if (source.url == null) continue
        val latest = data.value ?: return false
        if (!latest.settings.refreshSubscriptions) return false
        val current = latest.subscriptions.firstOrNull { it.id == source.id } ?: continue
        if (current.url != source.url || current.updatedAt != source.updatedAt) continue
        try {
            refresh(source.id, scheduled = true)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            retry = true
        }
    }
    return retry && runAttemptCount < 2 && read().settings.refreshSubscriptions
}

class SubscriptionRefresh(private val context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result =
        if (context.warped.repository.refreshScheduled(runAttemptCount)) Result.retry()
        else Result.success()

    companion object {
        private const val NAME = "warped.refresh"

        internal suspend fun schedule(context: Context, enabled: Boolean) {
            val work = WorkManager.getInstance(context)
            if (!enabled) {
                work.cancelUniqueWork(NAME).await()
                return
            }
            val job =
                PeriodicWorkRequestBuilder<SubscriptionRefresh>(24, TimeUnit.HOURS)
                    .setInitialDelay(24, TimeUnit.HOURS)
                    .setConstraints(
                        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
                    )
                    .build()
            work.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, job).await()
        }
    }
}
