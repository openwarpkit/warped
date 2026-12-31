package org.openwarpkit.warped.vpn

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsForwardingLifecycleTest {
    private val route = Route(null, null, Uplink(1, Transport.WIFI), emptySet(), true, false)
    private val resolvers = listOf("192.0.2.1", "2001:db8::1")
    private val pending = listOf("192.0.2.3")

    private class Descriptor(val dns: List<String>) : AutoCloseable {
        var closes = 0

        override fun close() {
            closes++
        }
    }

    private class Devices {
        val opened = mutableListOf<Descriptor>()
        var accept: (Boolean) -> Boolean = { true }
        var uids = mapOf("test.app" to 7)
        val policies = mutableListOf<Boolean>()
        val tun = TunInterface { plan, active, repeatFirst ->
            TunRequest(if (active) null else plan.pending(uids)) {
                opened.lastOrNull()?.let { assertEquals(0, it.closes) }
                if (accept(active))
                    Descriptor(plan.dns(active)).also {
                        opened.add(it)
                        policies.add(repeatFirst)
                    }
                else null
            }
        }
    }

    @Test
    fun restoringTheSamePolicyKeepsTheBlockedTunButNeverReusesAnActiveOne() = runBlocking {
        val devices = Devices()
        val tunnel = devices.tun
        fun plan() = TunPlan("profile", resolvers, route)
        tunnel.establish(plan())
        tunnel.activate {}
        tunnel.ensureBlocked()
        val blocked = devices.opened.last()
        tunnel.establish(plan())
        assertEquals(3, devices.opened.size)
        assertEquals(0, blocked.closes)
        tunnel.activate {}
        assertEquals(1, blocked.closes)
        tunnel.establish(plan())
        assertEquals(
            listOf(pending, resolvers, pending, resolvers, pending),
            devices.opened.map { it.dns },
        )
        tunnel.close()
        assertTrue(devices.opened.all { it.closes == 1 })
    }

    @Test
    fun differentUidLinkOrPolicyCannotReuseAPendingTun() {
        val devices = Devices()
        val tunnel = devices.tun
        tunnel.establish(TunPlan("profile", resolvers, route))
        devices.uids = mapOf("test.app" to 8)
        tunnel.establish(TunPlan("profile", resolvers, route))
        val next = route.copy(uplink = Uplink(2, Transport.WIFI))
        tunnel.establish(TunPlan("profile", resolvers, next))
        val included = next.copy(includedApps = setOf("test.app"))
        tunnel.establish(TunPlan("profile", resolvers, included))
        tunnel.establish(TunPlan("profile", listOf("192.0.2.5"), included))
        assertEquals(5, devices.opened.size)
        tunnel.close()
        assertTrue(devices.opened.all { it.closes == 1 })
    }

    @Test
    fun reconnectReusesTheOriginalDnsAndKeepsJustOneBlockedInterface() = runBlocking {
        val servers = resolvers.toMutableList()
        val devices = Devices()
        val tun = devices.tun
        tun.ensureBlocked()
        tun.establish(TunPlan("profile", servers, route))
        servers.clear()
        repeat(2) {
            tun.ensureBlocked()
            assertEquals(pending, devices.opened.last().dns)
            tun.activate { assertEquals(resolvers, it.dns) }
            tun.ensureBlocked()
        }
        assertEquals(
            listOf(pending, resolvers, pending, resolvers, pending),
            devices.opened.map { it.dns },
        )
        assertEquals(listOf(1, 1, 1, 1, 0), devices.opened.map { it.closes })
        tun.close()
        tun.ensureBlocked()
        tun.close()
        assertTrue(devices.opened.all { it.closes == 1 })
    }

    @Test
    fun wifiRecoveryRenewsTheNetworkOnceWithoutChangingItsDns() = runBlocking {
        val devices = Devices()
        val plan = TunPlan("profile", resolvers, route)
        val tun = devices.tun
        tun.establish(plan)
        tun.activate {}
        devices.accept = { false }
        assertTrue(runCatching { tun.ensureBlocked() }.isFailure)
        devices.accept = { true }
        repeat(2) {
            tun.ensureBlocked()
            tun.ensureBlocked()
            tun.activate { assertEquals(resolvers, it.dns) }
        }
        assertEquals(listOf(false, false, true, true, false, false), devices.policies)
        val mobile = TunPlan("profile", resolvers, route.copy(uplink = Uplink(5, Transport.MOBILE)))
        tun.establish(mobile)
        tun.activate {}
        tun.ensureBlocked()
        assertEquals(listOf(false, false, false), devices.policies.takeLast(3))
        tun.close()
    }

    @Test
    fun refusedOrRevokedSwapKeepsThePendingDescriptorUntilRetry() = runBlocking {
        val devices = Devices()
        val tun = devices.tun
        tun.establish(TunPlan("profile", resolvers, route))
        devices.accept = { false }
        val refused = runCatching { tun.activate { throw AssertionError() } }
        assertTrue(refused.exceptionOrNull() is IllegalStateException)
        devices.accept = { throw SecurityException() }
        val revoked = runCatching { tun.activate { throw AssertionError() } }
        assertTrue(revoked.exceptionOrNull() is SecurityException)
        assertEquals(0, devices.opened.single().closes)
        devices.accept = { true }
        tun.activate { assertEquals(resolvers, it.dns) }
        assertEquals(listOf(1, 0), devices.opened.map { it.closes })
        tun.close()
    }

    @Test
    fun cancellationDuringSwapRestoresBlockedDnsBeforeStartingTheReader() = runBlocking {
        val devices = Devices()
        val tun = devices.tun
        tun.establish(TunPlan("profile", resolvers, route))
        val task = launch {
            devices.accept = { active ->
                if (active) cancel()
                true
            }
            tun.activate { throw AssertionError() }
        }
        task.join()
        assertTrue(task.isCancelled)
        assertEquals(listOf(pending, resolvers, pending), devices.opened.map { it.dns })
        assertEquals(listOf(1, 1, 0), devices.opened.map { it.closes })
        tun.close()
    }

    @Test
    fun earlyReaderExitStopsBeforeRestoringPendingDns() = runBlocking {
        val devices = Devices()
        val tun = devices.tun
        tun.establish(TunPlan("profile", resolvers, route))
        var stopped = false
        devices.accept = { active -> active || stopped }
        val failure = runCatching {
            tun.activate {
                TunBridge.startForwarder(
                    start = { true },
                    running = { false },
                    stop = { stopped = true },
                )
            }
        }
        assertTrue(failure.exceptionOrNull() is IllegalStateException)
        assertTrue(stopped)
        assertEquals(listOf(pending, resolvers, pending), devices.opened.map { it.dns })
        tun.close()
    }

    @Test
    fun failedRollbackPreservesTheOriginalErrorAndKeepsTheTunUntilRetry() = runBlocking {
        val devices = Devices()
        val tun = devices.tun
        tun.establish(TunPlan("profile", resolvers, route))
        val cancelled = CancellationException()
        val revoked = SecurityException()
        devices.accept = { active -> if (active) true else throw revoked }
        val failure = runCatching { tun.activate { throw cancelled } }.exceptionOrNull()
        assertSame(cancelled, failure)
        assertSame(revoked, failure?.suppressed?.single())
        assertEquals(listOf(1, 0), devices.opened.map { it.closes })
        devices.accept = { true }
        tun.ensureBlocked()
        tun.ensureBlocked()
        assertEquals(listOf(pending, resolvers, pending), devices.opened.map { it.dns })
        assertEquals(listOf(1, 1, 0), devices.opened.map { it.closes })
        tun.close()
    }

    @Test
    fun cancelledBeforeStartNeverOwnsTheTunReader() = runBlocking {
        val task = launch {
            cancel()
            TunBridge.startForwarder(
                start = { throw AssertionError() },
                running = { throw AssertionError() },
                stop = { throw AssertionError() },
            )
        }
        task.join()
        assertTrue(task.isCancelled)
    }

    @Test
    fun cancellationAfterNativeStartAlwaysStopsTheNewWorker() = runBlocking {
        var stops = 0
        val task = launch {
            TunBridge.startForwarder(
                start = {
                    cancel()
                    true
                },
                running = { throw AssertionError() },
                stop = { stops++ },
            )
        }
        task.join()
        assertTrue(task.isCancelled)
        assertEquals(1, stops)
    }

    @Test
    fun cancellationWhileCheckingRunningCannotPublishReady() = runBlocking {
        var stops = 0
        val task = launch {
            TunBridge.startForwarder(
                start = { true },
                running = {
                    cancel()
                    true
                },
                stop = { stops++ },
            )
            throw AssertionError()
        }
        task.join()
        assertTrue(task.isCancelled)
        assertEquals(1, stops)
    }

    @Test
    fun failedStartDoesNotStopAnExistingWorker() = runBlocking {
        val result = runCatching {
            TunBridge.startForwarder(
                start = { false },
                running = { throw AssertionError() },
                stop = { throw AssertionError() },
            )
        }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun earlyNativeExitIsTerminalAndJoinsOnlyOnce() = runBlocking {
        var checks = 0
        var stops = 0
        val failure = runCatching {
            TunBridge.startForwarder(
                start = { true },
                running = { ++checks > 1 },
                stop = { stops++ },
            )
        }
            .exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(1, checks)
        assertEquals(1, stops)
    }

    @Test
    fun failedCleanupPreservesCancellation() = runBlocking {
        val failure = runCatching {
            TunBridge.startForwarder(
                start = { true },
                running = { throw CancellationException() },
                stop = { throw IllegalStateException() },
            )
        }
            .exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertTrue(failure?.suppressed?.single() is IllegalStateException)
    }

    @Test
    fun successfulStartTransfersOwnershipToTheSession() = runBlocking {
        val calls = mutableListOf<String>()
        TunBridge.startForwarder(
            start = { calls.add("start") },
            running = { calls.add("running") },
            stop = { throw AssertionError() },
        )
        assertEquals(listOf("start", "running"), calls)
    }
}
