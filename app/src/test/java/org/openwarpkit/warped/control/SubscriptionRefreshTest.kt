package org.openwarpkit.warped.control

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openwarpkit.warped.model.WarpSettings
import org.openwarpkit.warped.storage.MemoryVault
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.storage.WarpRepository
import org.openwarpkit.warped.subscription.SubscriptionImporter

class SubscriptionRefreshTest {
    private val node = "trojan://fixture@node.invalid:443"
    private val first = "https://source.invalid/first"
    private val second = "https://source.invalid/second"

    @Test
    fun repeatedStartupReconcilesOncePerProcessAndPreferenceChange() = runBlocking {
        val operations = mutableListOf<Boolean>()
        val schedule = SubscriptionSchedule { operations.add(it) }
        for (enabled in listOf(false, false, true, true, false, false)) {
            schedule.sync({ enabled }) { error("unexpected failure") }
        }
        SubscriptionSchedule { operations.add(it) }.sync({ false }) { error("unexpected failure") }
        assertEquals(listOf(false, true, false, false), operations)
    }

    @Test
    fun unavailableSchedulerAndFailedChangesAreRetried() = runBlocking {
        val operations = mutableListOf<Boolean>()
        val schedule = SubscriptionSchedule {
            operations.add(it)
            if (operations.size == 1 || operations.size == 3) throw IllegalStateException()
        }
        var errors = 0
        for (enabled in listOf(false, false, true, false, true, true)) {
            schedule.sync({ enabled }) { errors++ }
        }
        assertEquals(2, errors)
        assertEquals(listOf(false, false, true, false, true), operations)
    }

    @Test
    fun pendingStartupReadsTheLatestSettingWhenPreviousWorkCompletes() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val operations = mutableListOf<Boolean>()
        var enabled = false
        val schedule = SubscriptionSchedule {
            operations.add(it)
            release.await()
        }
        fun sync() =
            async(start = CoroutineStart.UNDISPATCHED) {
                schedule.sync({ enabled }) { error("unexpected failure") }
            }
        val first = sync()
        val duplicate = sync()
        enabled = true
        val changed = sync()
        assertEquals(listOf(false), operations)
        release.complete(Unit)
        withTimeout(5_000) {
            first.await()
            duplicate.await()
            changed.await()
        }
        assertEquals(listOf(false, true), operations)
    }

    @Test
    fun cancelledSchedulingNeverMarksTheRequestAsSuccessful() = runBlocking {
        var operations = 0
        val schedule = SubscriptionSchedule {
            if (++operations == 1) awaitCancellation()
        }
        val first =
            async(start = CoroutineStart.UNDISPATCHED) {
                schedule.sync({ true }) { error("unexpected failure") }
            }
        withTimeout(5_000) { first.cancelAndJoin() }
        assertTrue(first.isCancelled)
        schedule.sync({ true }) { error("unexpected failure") }
        assertEquals(2, operations)
    }

    private suspend fun saved(): WarpData {
        val importer = SubscriptionImporter { "$node#Before" }
        return WarpData(
            settings = WarpSettings(refreshSubscriptions = true),
            subscriptions =
                listOf(
                    importer.importSource(node),
                    importer.importSource(first),
                    importer.importSource(second),
                ),
        )
    }

    @Test
    fun retriesAreBoundedAndOneFailureDoesNotBlockAnotherSource() = runBlocking {
        val initial = saved()
        for (attempt in 0..2) {
            val requests = mutableListOf<String>()
            val vault = MemoryVault(initial)
            val importer = SubscriptionImporter {
                requests.add(it.path)
                if (it.path == "/first") throw IOException()
                "$node#After"
            }
            val repo = WarpRepository(vault, importer)
            assertEquals(attempt < 2, repo.refreshScheduled(attempt))
            assertEquals(listOf("/first", "/second"), requests)
            assertEquals(1, vault.writes)
            val next = repo.read()
            assertEquals(initial.subscriptions.take(2), next.subscriptions.take(2))
            assertEquals("After", next.subscriptions.last().selected?.name)
        }
    }

    @Test
    fun workerSkipsASourceRefreshedManuallyWhileAnotherWasDownloading() = runBlocking {
        val saved = saved()
        val pending = saved.subscriptions.last().copy(updatedAt = 1)
        val vault = MemoryVault(saved.put(pending))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val requests = mutableListOf<String>()
        val importer = SubscriptionImporter {
            requests.add(it.path)
            if (it.path == "/first") {
                entered.complete(Unit)
                release.await()
                "$node#Scheduled"
            } else "$node#Manual"
        }
        val repo = WarpRepository(vault, importer)
        val worker = async { repo.refreshScheduled(0) }
        withTimeout(5_000) { entered.await() }
        withTimeout(5_000) { repo.refresh(pending.id) }
        release.complete(Unit)
        assertFalse(withTimeout(5_000) { worker.await() })
        assertEquals(listOf("/first", "/second"), requests)
        assertEquals(2, vault.writes)
        val result = repo.read().subscriptions
        assertEquals("Scheduled", result[1].selected?.name)
        assertEquals("Manual", result[2].selected?.name)
    }

    @Test
    fun disablingDuringRefreshPreventsLateWritesAndFurtherRequests() = runBlocking {
        val initial = saved()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val requests = mutableListOf<String>()
        val importer = SubscriptionImporter {
            requests.add(it.path)
            entered.complete(Unit)
            release.await()
            "$node#After"
        }
        val vault = MemoryVault(initial)
        val repo = WarpRepository(vault, importer)
        val worker = async { repo.refreshScheduled(0) }
        withTimeout(5_000) { entered.await() }
        repo.change { it.copy(settings = it.settings.copy(refreshSubscriptions = false)) }
        release.complete(Unit)
        assertFalse(worker.await())
        assertFalse(repo.refreshScheduled(0))
        assertEquals(listOf("/first"), requests)
        assertEquals(initial.subscriptions, repo.read().subscriptions)
        assertEquals(1, vault.writes)
        repo.refresh(initial.subscriptions.last().id)
        assertEquals("After", repo.read().subscriptions.last().selected?.name)
    }

    @Test
    fun cancellingScheduledWorkDoesNotContinueOrRetry() = runBlocking {
        val initial = saved()
        val entered = CompletableDeferred<Unit>()
        val requests = mutableListOf<String>()
        val importer = SubscriptionImporter {
            requests.add(it.path)
            entered.complete(Unit)
            awaitCancellation()
        }
        val vault = MemoryVault(initial)
        val repo = WarpRepository(vault, importer)
        val worker = async { repo.refreshScheduled(0) }
        withTimeout(5_000) { entered.await() }
        withTimeout(5_000) { worker.cancelAndJoin() }
        assertTrue(worker.isCancelled)
        assertEquals(listOf("/first"), requests)
        assertEquals(0, vault.writes)
        assertEquals(initial, repo.read())
    }
}
