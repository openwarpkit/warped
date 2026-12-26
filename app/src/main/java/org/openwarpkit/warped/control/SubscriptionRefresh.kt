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
import org.openwarpkit.warped.warped

class SubscriptionRefresh(private val context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val repo = context.warped.repository
        val saved = repo.read()
        if (!saved.settings.refreshSubscriptions) return Result.success()
        var retry = false
        for (source in saved.subscriptions.filter { it.url != null }) {
            try {
                if (!repo.read().settings.refreshSubscriptions) break
                repo.refresh(source.id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                retry = true
            }
        }
        return if (retry && runAttemptCount < 2) Result.retry() else Result.success()
    }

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
