package org.openwarpkit.warped

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import libXray.LibXray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.subscription.SubscriptionError
import org.openwarpkit.warped.subscription.SubscriptionException
import org.openwarpkit.warped.subscription.SubscriptionImporter
import org.openwarpkit.warped.subscription.XrayHandshakeHelper

@RunWith(AndroidJUnit4::class)
class OfflineXrayLifecycleTest {
    @Before
    fun offlineOnly() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("warpedOfflineXray") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "org.openwarpkit.warped.debug")
        requireOfflineEmulator(context)
    }

    @Test
    fun cancelledOwnerReleasesItsListenerAndCannotStopAReplacement() = runBlocking {
        assertFalse(running())
        val link = "vless://${UUID.randomUUID()}@127.0.0.1:9?type=tcp"
        val server = requireNotNull(SubscriptionImporter().importSource(link).selected)
        val owner = XrayHandshakeHelper()
        val replacement = XrayHandshakeHelper()
        val ready = CompletableDeferred<URI>()
        val job = launch {
            try {
                ready.complete(URI(owner.start(server)))
                awaitCancellation()
            } finally {
                owner.stop()
            }
        }
        try {
            val first = withTimeout(10_000) { ready.await() }
            assertLoopback(first)
            val rejected = runCatching { replacement.start(server) }.exceptionOrNull()
            assertEquals(
                SubscriptionError.ALREADY_RUNNING,
                (rejected as SubscriptionException).reason,
            )
            replacement.stop()
            assertLoopback(first)
            withTimeout(10_000) { job.cancelAndJoin() }
            assertStopped(first)

            val next = URI(replacement.start(server))
            assertFalse(first.userInfo == next.userInfo)
            owner.stop()
            assertLoopback(next)
            replacement.stop()
            replacement.stop()
            assertStopped(next)
        } finally {
            job.cancelAndJoin()
            replacement.stop()
        }
    }

    private fun running(): Boolean {
        val response = LibXray.invoke("""{"apiVersion":3,"method":"getXrayState"}""")
        val result = Json.parseToJsonElement(response).jsonObject
        assertTrue(result.getValue("success").jsonPrimitive.boolean)
        return result.getValue("data").jsonObject.getValue("running").jsonPrimitive.boolean
    }

    private fun assertLoopback(endpoint: URI) {
        assertEquals("socks5", endpoint.scheme)
        assertEquals("127.0.0.1", endpoint.host)
        assertTrue(endpoint.port in 1..65535)
        assertTrue(!endpoint.userInfo.isNullOrBlank())
        assertTrue(running())
        assertFalse(canBind(1, endpoint.port))
        assertTrue(canBind(2, endpoint.port))
    }

    private suspend fun assertStopped(endpoint: URI) {
        assertFalse(running())
        withTimeout(5_000) {
            while (!canBind(1, endpoint.port)) delay(20)
        }
    }

    private fun canBind(alias: Byte, port: Int): Boolean =
        try {
            ServerSocket().use { socket ->
                socket.reuseAddress = false
                val address = InetAddress.getByAddress(byteArrayOf(127, 0, 0, alias))
                socket.bind(InetSocketAddress(address, port))
            }
            true
        } catch (_: BindException) {
            false
        }
}
