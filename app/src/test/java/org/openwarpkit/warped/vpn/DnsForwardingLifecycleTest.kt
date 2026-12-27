package org.openwarpkit.warped.vpn

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsForwardingLifecycleTest {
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
