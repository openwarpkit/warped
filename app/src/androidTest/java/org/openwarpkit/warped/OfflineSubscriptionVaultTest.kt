package org.openwarpkit.warped

import android.util.AtomicFile
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.storage.ProfileVault
import org.openwarpkit.warped.storage.WarpRepository
import org.openwarpkit.warped.subscription.SubscriptionImporter
import org.openwarpkit.warped.vpn.Request
import org.openwarpkit.warped.vpn.Transport
import org.openwarpkit.warped.vpn.Uplink
import org.openwarpkit.warped.vpn.route

@RunWith(AndroidJUnit4::class)
class OfflineSubscriptionVaultTest {
    private val source = "https://subscription.invalid/list"
    private val link = "vless://${UUID.randomUUID()}@node.invalid:443?security=tls&type=tcp"

    private fun withIsolatedVault(block: suspend CoroutineScope.(File) -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("warpedOfflineVault") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "org.openwarpkit.warped.debug")
        requireOfflineEmulator(context)
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        check(store.containsAlias("warped.profiles.v1"))
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "subscription-").toFile()
        val file = File(folder, "profiles.bin")
        try {
            runBlocking { withTimeout(20_000) { block(folder) } }
            val encrypted = file.readBytes()
            assertTrue(encrypted.isNotEmpty())
            val text = encrypted.decodeToString()
            assertFalse(text.contains(source))
            assertFalse(text.contains(link.substringBefore('?')))
        } finally {
            AtomicFile(file).delete()
            check(folder.delete())
        }
    }

    @Test
    fun concurrentFirstImportPersistsOneSelectedNode() = withIsolatedVault { folder ->
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val downloads = AtomicInteger()
        val importer = SubscriptionImporter { url ->
            check(url.toExternalForm() == source)
            downloads.incrementAndGet()
            entered.complete(Unit)
            release.await()
            "$link#Alpha"
        }
        val repo = WarpRepository(ProfileVault(folder), importer)
        val first = async { repo.add(source) }
        entered.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) { repo.add("  $source  ") }
        release.complete(Unit)
        val id = first.await()
        assertEquals(id, second.await())
        assertEquals(1, downloads.get())
        val saved = WarpRepository(folder).read().subscriptions.single()
        val server = saved.servers.single()
        assertEquals(id, saved.id)
        assertEquals(server.id, saved.selectedId)
        assertEquals("Alpha", saved.selected?.name)
        assertEquals(repo.read().subscriptions.single(), saved)
    }

    @Test
    fun renamedNodeSurvivesReloadWithoutEmittingANewRoute() = withIsolatedVault { folder ->
        var label = "Alpha"
        val importer = SubscriptionImporter { url ->
            check(url.toExternalForm() == source)
            "$link#$label"
        }
        val repo = WarpRepository(ProfileVault(folder), importer)
        val sourceId = repo.add(source)
        val selected = requireNotNull(repo.read().subscriptions.single().selected)
        val profile =
            WarpProfile(
                name = "WARP",
                handshake = Handshake.SUBSCRIPTION,
                subscriptionId = sourceId,
                serverId = selected.id,
            )
        repo.change { it.save(profile) }
        val reader = WarpRepository(ProfileVault(folder), importer)
        val initial = reader.read()
        val uplink = Uplink(7, Transport.WIFI)
        val request = Request.Manual(profile.id, uplink.id)
        val routes =
            async(start = CoroutineStart.UNDISPATCHED) {
                reader.data
                    .filterNotNull()
                    .take(2)
                    .map { it.route(request, uplink) }
                    .distinctUntilChanged()
                    .toList()
            }
        label = "Beta"
        reader.refresh(sourceId)
        val refreshed = WarpRepository(folder).read()
        val savedProfile = refreshed.profiles.single()
        val sourceAfter = refreshed.subscriptions.single()
        assertEquals("Alpha", initial.server(profile)?.name)
        assertEquals("Beta", sourceAfter.selected?.name)
        assertEquals("Beta", refreshed.server(savedProfile)?.name)
        assertEquals(sourceId, savedProfile.subscriptionId)
        assertEquals(selected.id, savedProfile.serverId)
        assertEquals(selected.id, sourceAfter.selectedId)
        val route = routes.await().single()
        assertEquals(Handshake.SUBSCRIPTION, route.profile?.handshake)
        assertTrue(route.server?.link == selected.link)
        assertEquals(route, refreshed.route(request, uplink))
    }
}
