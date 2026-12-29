package org.openwarpkit.warped.subscription

import java.io.IOException
import java.net.URI
import java.net.URL
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.openwarpkit.warped.storage.MemoryVault
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.storage.WarpRepository

class GitHubSubscriptionTest {
    private val publicFile = "https://raw.githubusercontent.com/example/list/main/nodes.txt"
    private val web = "https://github.com/example/list/blob/main/nodes.txt"
    private val valid = "trojan://fixture@edge.example.org:443#Test"

    private fun targets(input: String, seed: Int = 1) =
        GitHubSubscription.candidates(URI(input).toURL(), Random(seed)).map(URL::toExternalForm)

    @Test
    fun githubFileFormatsTryRawFirstAndShuffleDistinctMirrors() {
        val expected = targets(publicFile)
        assertEquals(5, expected.size)
        assertEquals(publicFile, expected.first())
        assertEquals(5, expected.map { URI(it).host }.distinct().size)
        for (link in
            listOf(
                web,
                "$web?raw=true",
                web.replace("/blob/", "/raw/"),
                web.replace("github.com", "www.github.com"),
            )) {
            assertEquals(expected, targets(link))
        }
        val orders = (1..25).map { targets(publicFile, it) }
        assertTrue(orders.distinct().size > 1)
        assertTrue(orders.flatten().all { it.startsWith("https://") })
        assertTrue(
            orders.flatten().any {
                it == "https://cdn.jsdelivr.net/gh/example/list@main/nodes.txt"
            },
        )
        assertTrue(
            orders.flatten().any {
                it == "https://cdn.statically.io/gh/example/list@main/nodes.txt"
            },
        )
        assertTrue(
            orders.flatten().any { it == "https://raw.bgithub.xyz/example/list/main/nodes.txt" },
        )
    }

    @Test
    fun refsAndEncodedFileNamesRemainIntact() {
        for (ref in listOf("heads/main", "tags/v1.2.0")) {
            val source = publicFile.replace("main/nodes.txt", "refs/$ref/a/b%20c.txt")
            val targets = targets(source)
            assertEquals(source, targets.first())
            assertEquals(5, targets.size)
            targets.drop(1).forEach {
                if ("raw.bgithub.xyz" in it) assertEquals(URI(source).rawPath, URI(it).rawPath)
                else assertTrue(it.endsWith("list@" + ref.substringAfter('/') + "/a/b%20c.txt"))
            }
        }
    }

    @Test
    fun unrelatedHostsCredentialsQueriesAndAmbiguousPathsAreNeverMirrored() {
        for (link in
            listOf(
                "https://subscription.example.org/list?token=secret",
                "$publicFile?token=secret",
                "$web?raw=1&access_token=secret",
                "$publicFile#secret",
                publicFile.replace("githubusercontent.com", "githubusercontent.com.example.org"),
                publicFile.replace("githubusercontent.com", "githubusercontent.com:8080"),
                publicFile.replace("https://", "https://name:pass@"),
                publicFile.replace("https:", "http:"),
                publicFile.replace("nodes.txt", "../secret"),
                publicFile.replace("nodes.txt", "%2e%2e/secret"),
                publicFile.replace("nodes.txt", "one%2Ftwo"),
                publicFile.replace("nodes.txt", "a%3Fb%3D1"),
                publicFile.replace("nodes.txt", "a%5cb"),
                "https://github.com/example/list",
                "https://github.com/example/list/issues/123",
                "https://github.com/example/list/tree/main/files",
                "https://github.com/example/list/blob/refs/heads/main",
            )) assertEquals(listOf(link), targets(link))
    }

    @Test
    fun successfulOriginStopsImmediately() = runBlocking {
        val calls = mutableListOf<String>()
        val source = SubscriptionImporter {
            calls += it.toExternalForm()
            valid
        }
            .importSource(web)
        assertEquals(listOf(publicFile), calls)
        assertEquals(web, source.url)
        assertEquals("Test", source.selected?.name)
    }

    @Test
    fun badGatewaysAndEmptyOrInvalidBodiesRetryAndPreserveSourceOnRefresh() = runBlocking {
        val calls = mutableListOf<String>()
        val importer =
            SubscriptionImporter(mirrorRandom = Random(12)) {
                calls += it.toExternalForm()
                when (calls.size) {
                    1 -> throw IOException("not reachable")
                    2 -> "<html>error</html>"
                    3 -> "invalid://input"
                    4 -> ""
                    5 -> valid
                    else -> valid.replace("Test", "Renamed")
                }
            }
        val original = importer.importSource(web)
        assertEquals(5, calls.size)
        assertEquals(web, original.url)
        assertEquals(5, calls.map { URI(it).host }.toSet().size)
        val updated = importer.refresh(original)
        assertEquals(original.id, updated.id)
        assertEquals(original.selectedId, updated.selectedId)
        assertEquals("Renamed", updated.selected?.name)
        assertEquals(web, updated.url)
        assertEquals(publicFile, calls.last())
    }

    @Test
    fun exhaustionKeepsPreviousDataAndNeverExceedsFiveAttempts() = runBlocking {
        val before = WarpData().put(SubscriptionImporter { valid }.importSource(publicFile))
        val vault = MemoryVault(before)
        val calls = mutableListOf<String>()
        val repo =
            WarpRepository(
                vault,
                SubscriptionImporter {
                    calls += it.host
                    throw IOException("private")
                },
            )
        val error = runCatching { repo.refresh(before.subscriptions.single().id) }.exceptionOrNull()
        assertEquals(SubscriptionError.DOWNLOAD_FAILED, (error as SubscriptionException).reason)
        assertNull(error.cause)
        assertEquals(5, calls.size)
        assertEquals(calls.size, calls.distinct().size)
        assertEquals(0, vault.writes)
        assertEquals(before, repo.read())
    }

    @Test
    fun otherSubscriptionsAndUrlsWithSecretsHaveOnlyOneAttempt() = runBlocking {
        for (input in listOf("https://provider.example/secret", "$publicFile?token=private")) {
            val calls = mutableListOf<String>()
            val importer = SubscriptionImporter {
                calls += it.toExternalForm()
                throw IOException(input)
            }
            val error = runCatching { importer.importSource(input) }.exceptionOrNull()
            assertTrue(error is SubscriptionException)
            assertFalse(error.toString().contains(input))
            assertEquals(listOf(input), calls)
        }
    }

    @Test
    fun cancellationAndOversizedInputStopTheChain() = runBlocking {
        var calls = 0
        val importer = SubscriptionImporter {
            calls++
            throw CancellationException()
        }
        assertTrue(
            runCatching { importer.importSource(web) }.exceptionOrNull() is CancellationException,
        )
        assertEquals(1, calls)
        val tooLarge = SubscriptionImporter {
            calls++
            "X".repeat(2 * 1024 * 1024 + 1)
        }
        val failure = runCatching { tooLarge.importSource(web) }.exceptionOrNull()
        assertEquals(SubscriptionError.TOO_LARGE, (failure as SubscriptionException).reason)
        assertEquals(2, calls)
    }
}
