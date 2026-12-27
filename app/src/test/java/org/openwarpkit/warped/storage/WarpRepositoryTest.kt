package org.openwarpkit.warped.storage

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.count
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.WarpSettings
import org.openwarpkit.warped.subscription.SubscriptionError
import org.openwarpkit.warped.subscription.SubscriptionException
import org.openwarpkit.warped.subscription.SubscriptionImporter
import org.openwarpkit.warped.vpn.Request
import org.openwarpkit.warped.vpn.Transport
import org.openwarpkit.warped.vpn.Uplink
import org.openwarpkit.warped.vpn.mayReuseGateway
import org.openwarpkit.warped.vpn.route

internal class MemoryVault(initial: WarpData = WarpData()) : WarpVault {
    private var stored = initial
    var writes = 0
    var rejectWrite = false

    override fun load(): WarpData = stored

    override fun save(data: WarpData) {
        if (rejectWrite) throw IOException()
        stored = data
        writes++
    }
}

class WarpRepositoryTest {
    private val url = "https://subscription.invalid/list"
    private val node =
        "vless://10101010-1111-4222-8333-000000000000@local.invalid:443?security=tls&type=tcp"
    private val other = node.replace("local.invalid", "other.invalid")

    @Test
    fun duplicateImportsShareOneInFlightDownloadAndSequentialReimportKeepsItsId() = runBlocking {
        val attempts = AtomicInteger()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val vault = MemoryVault()
        val importer = SubscriptionImporter {
            attempts.incrementAndGet()
            entered.complete(Unit)
            release.await()
            node
        }
        val repo = WarpRepository(vault, importer)
        val first = async { repo.add(url) }
        withTimeout(5_000) { entered.await() }
        val second = async(start = CoroutineStart.UNDISPATCHED) { repo.add("  \uFEFF$url ") }
        release.complete(Unit)
        val id = first.await()
        assertEquals(id, second.await())
        assertEquals(1, attempts.get())
        assertEquals(1, vault.writes)
        assertEquals(id, repo.read().subscriptions.single().id)
        assertEquals(id, repo.add(url))
        assertEquals(2, attempts.get())
        assertEquals(id, WarpRepository(vault).read().subscriptions.single().id)
    }

    @Test
    fun unrelatedSourcesDoNotWaitForOneAnother() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val importer = SubscriptionImporter { requested ->
            if (requested.path == "/list") {
                entered.complete(Unit)
                release.await()
            }
            node
        }
        val repo = WarpRepository(MemoryVault(), importer)
        val first = async { repo.add(url) }
        withTimeout(5_000) { entered.await() }
        val second = withTimeout(5_000) { repo.add("$url-other") }
        assertFalse(first.isCompleted)
        release.complete(Unit)
        assertNotEquals(second, first.await())
        assertEquals(2, repo.read().subscriptions.size)
    }

    @Test
    fun cancellingAWaiterDoesNotCancelTheOwner() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val repo =
            WarpRepository(
                MemoryVault(),
                SubscriptionImporter {
                    calls.incrementAndGet()
                    entered.complete(Unit)
                    release.await()
                    node
                },
            )
        val owner = async { repo.add(url) }
        withTimeout(5_000) { entered.await() }
        val waiter = async(start = CoroutineStart.UNDISPATCHED) { repo.add(url) }
        withTimeout(5_000) { waiter.cancelAndJoin() }
        release.complete(Unit)
        assertEquals(owner.await(), repo.read().subscriptions.single().id)
        assertEquals(1, calls.get())
    }

    @Test
    fun survivingWaiterRetriesWhenItsOwnerIsCancelled() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val vault = MemoryVault()
        val repo =
            WarpRepository(
                vault,
                SubscriptionImporter {
                    if (calls.incrementAndGet() == 1) {
                        entered.complete(Unit)
                        awaitCancellation()
                    }
                    node
                },
            )
        val first = async { repo.add(url) }
        withTimeout(5_000) { entered.await() }
        val waiter = async(start = CoroutineStart.UNDISPATCHED) { repo.add(url) }
        first.cancelAndJoin()
        val id = withTimeout(5_000) { waiter.await() }
        assertEquals(id, repo.read().subscriptions.single().id)
        assertEquals(2, calls.get())
        assertEquals(1, vault.writes)
    }

    @Test
    fun unsuccessfulImportIsSharedAndNeverPoisonsTheNextAttempt() = runBlocking {
        val calls = AtomicInteger()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val vault = MemoryVault()
        val repo =
            WarpRepository(
                vault,
                SubscriptionImporter {
                    if (calls.incrementAndGet() == 1) {
                        entered.complete(Unit)
                        release.await()
                        throw IOException()
                    }
                    node
                },
            )
        suspend fun failure() = runCatching { repo.add(url) }.exceptionOrNull()
        val owner = async { failure() }
        withTimeout(5_000) { entered.await() }
        val waiter = async(start = CoroutineStart.UNDISPATCHED) { failure() }
        release.complete(Unit)
        for (error in listOf(owner.await(), waiter.await())) {
            assertEquals(SubscriptionError.DOWNLOAD_FAILED, (error as SubscriptionException).reason)
        }
        assertEquals(0, vault.writes)
        assertEquals(1, calls.get())
        assertEquals(repo.add(url), repo.read().subscriptions.single().id)
        assertEquals(2, calls.get())
    }

    @Test
    fun aConcurrentWriterCannotPublishAnExtraUrlOrLeaveADanglingId() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val repo =
            WarpRepository(
                MemoryVault(),
                SubscriptionImporter {
                    entered.complete(Unit)
                    release.await()
                    node
                },
            )
        val pending = async { repo.add(url) }
        withTimeout(5_000) { entered.await() }
        val existing = SubscriptionImporter { other }.importSource(url)
        repo.change { it.put(existing) }
        release.complete(Unit)
        assertEquals(existing.id, pending.await())
        assertEquals(existing, repo.read().subscriptions.single())
    }

    @Test
    fun staleRefreshCannotOverwriteSelectionDeletionOrNewerContents() = runBlocking {
        val source = SubscriptionImporter { "$node\n$other" }.importSource(url)
        val initial = WarpData().put(source)
        val edits =
            listOf<(WarpData) -> WarpData>(
                { it.removeSource(source.id) },
                { it.put(source.select(source.servers.last().id)) },
                { it.put(source.copy(servers = source.servers.reversed())) },
            )
        for (edit in edits) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val vault = MemoryVault(initial)
            val repo =
                WarpRepository(
                    vault,
                    SubscriptionImporter {
                        entered.complete(Unit)
                        release.await()
                        "$node#Late"
                    },
                )
            val refresh = async { repo.refresh(source.id) }
            withTimeout(5_000) { entered.await() }
            val expected = repo.change(edit)
            release.complete(Unit)
            refresh.await()
            assertEquals(expected, repo.read())
            assertEquals(expected, WarpRepository(vault).read())
            assertEquals(1, vault.writes)
        }
    }

    @Test
    fun racingRefreshPreservesTheFirstCommitAndIndependentProfileEdit() = runBlocking {
        val source = SubscriptionImporter { node }.importSource(url)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val vault = MemoryVault(WarpData().put(source))
        val importer = SubscriptionImporter {
            if (calls.incrementAndGet() == 1) {
                entered.complete(Unit)
                release.await()
                "$node#Stale"
            } else "$node#Fresh"
        }
        val repo = WarpRepository(vault, importer)
        val slow = async { repo.refresh(source.id) }
        withTimeout(5_000) { entered.await() }
        val profile = WarpProfile(name = "WARP")
        repo.change { it.save(profile) }
        withTimeout(5_000) { repo.refresh(source.id) }
        release.complete(Unit)
        slow.await()
        val saved = WarpRepository(vault).read()
        assertEquals("Fresh", saved.subscriptions.single().selected?.name)
        assertEquals(profile, saved.profiles.single())
        assertEquals(2, vault.writes)
    }

    @Test
    fun refreshRetainsUnrelatedEditsAndPublishesOnlyAfterDurableSave() = runBlocking {
        val source = SubscriptionImporter { "$node#Before" }.importSource(url)
        val vault = MemoryVault(WarpData().put(source))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val repo =
            WarpRepository(
                vault,
                SubscriptionImporter {
                    entered.complete(Unit)
                    release.await()
                    "$node#After"
                },
            )
        val failed = async { runCatching { repo.refresh(source.id) } }
        withTimeout(5_000) { entered.await() }
        val edited = repo.change { it.save(WarpProfile(name = "WARP")) }
        vault.rejectWrite = true
        release.complete(Unit)
        assertTrue(failed.await().exceptionOrNull() is IOException)
        assertEquals(edited, repo.data.value)
        assertEquals(edited, WarpRepository(vault).read())
        vault.rejectWrite = false
        repo.refresh(source.id)
        val saved = WarpRepository(vault).read()
        assertEquals(edited.profiles, saved.profiles)
        assertEquals("After", saved.subscriptions.single().selected?.name)
        assertEquals(saved, repo.data.value)
        assertEquals(2, vault.writes)
    }

    @Test
    fun displayChangesKeepRunningRouteAndMissingPinsStayUnresolved() = runBlocking {
        var text = "$node#Alpha"
        val repo = WarpRepository(MemoryVault(), SubscriptionImporter { text })
        val id = repo.add(url)
        val source = repo.read().subscriptions.single()
        val profile =
            WarpProfile(
                name = "WARP",
                handshake = Handshake.SUBSCRIPTION,
                subscriptionId = id,
                serverId = source.selectedId,
            )
        val first = repo.change {
            it.copy(settings = WarpSettings(autoConnect = true)).save(profile)
        }
        val wifi = Uplink(7, Transport.WIFI)
        fun WarpData.route() = route(Request.Auto, wifi)
        text = "$node#Beta\n$other"
        repo.refresh(id)
        val second = repo.read()
        assertEquals("Beta", second.server(profile)?.name)
        assertEquals(profile.serverId, second.subscriptions.single().selectedId)
        assertEquals(source.selected?.link, second.route().server?.link)
        val timestampOnly = first.put(source.copy(updatedAt = source.updatedAt + 1))
        val selected = second.subscriptions.single()
        val third = repo.change { it.put(selected.select(selected.servers.last().id)) }
        assertEquals("Beta", third.server(profile)?.name)
        val events =
            flowOf(first, timestampOnly, second, third)
                .map { 1 to it.route() }
                .distinctUntilChanged()
                .count()
        assertEquals(1, events)
        text = other
        repo.refresh(id)
        val missing = repo.read().route()
        assertNull(missing.server)
        assertEquals(Handshake.SUBSCRIPTION, missing.profile?.handshake)
        assertFalse(requireNotNull(missing.profile).mayReuseGateway)
        assertNotEquals(third.route(), missing)
    }
}
