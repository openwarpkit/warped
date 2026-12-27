package org.openwarpkit.warped.control

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import org.openwarpkit.warped.storage.WarpRepository
import org.openwarpkit.warped.warped

internal suspend fun WarpRepository.refreshScheduled(runAttemptCount: Int): Boolean {
    val saved = read()
    if (!saved.settings.refreshSubscriptions) return false
    var retry = false
    for (source in saved.subscriptions) {
        if (source.url == null) continue
        if (!read().settings.refreshSubscriptions) return false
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

        fun schedule(context: Context, enabled: Boolean) {
            val work = WorkManager.getInstance(context)
            if (!enabled) {
                work.cancelUniqueWork(NAME)
                return
            }
            val job =
                PeriodicWorkRequestBuilder<SubscriptionRefresh>(24, TimeUnit.HOURS)
                    .setInitialDelay(24, TimeUnit.HOURS)
                    .setConstraints(
                        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
                    )
                    .build()
            work.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, job)
        }
    }
}
