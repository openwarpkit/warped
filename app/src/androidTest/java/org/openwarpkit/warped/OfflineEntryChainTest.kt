package org.openwarpkit.warped

import android.app.ActivityManager
import android.content.ComponentName
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.DataInputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.engine.AetherEngine
import org.openwarpkit.warped.engine.EngineState
import org.openwarpkit.warped.engine.EntryCore0
import org.openwarpkit.warped.engine.EntryCore1
import org.openwarpkit.warped.engine.EntryCore2
import org.openwarpkit.warped.engine.EntryCore3
import org.openwarpkit.warped.engine.entryEngine
import org.openwarpkit.warped.model.PingTarget
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.subscription.SecondProbe
import org.openwarpkit.warped.subscription.ServerProbeService
import org.openwarpkit.warped.subscription.ShareLink
import org.openwarpkit.warped.subscription.SubscriptionImporter
import org.openwarpkit.warped.subscription.XrayHandshakeHelper
import org.openwarpkit.warped.subscription.canRunSecondProbe
import org.openwarpkit.warped.ui.testServers
import org.openwarpkit.warped.vpn.plan

@RunWith(AndroidJUnit4::class)
class OfflineEntryChainTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val loop = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    @Before
    fun isolated() {
        assumeTrue(
            InstrumentationRegistry.getArguments().getString("warpedOfflineEntries") == "true",
        )
        requireOfflineEmulator(context)
        check(context.packageName == "org.openwarpkit.warped.debug")
    }

    @Test(timeout = 40_000)
    fun twoNativeCoresUseDifferentPrivateProcessesAndReleaseIndependently() =
        runBlocking(Dispatchers.IO) {
            check(AetherEngine.supportsManualNoise())
            val services =
                listOf(
                    EntryCore0::class.java,
                    EntryCore1::class.java,
                    EntryCore2::class.java,
                    EntryCore3::class.java,
                )
            val names = services.mapIndexed { slot, type ->
                val info = context.packageManager.getServiceInfo(ComponentName(context, type), 0)
                assertFalse(info.exported)
                assertEquals("${context.packageName}:entry$slot", info.processName)
                info.processName
            }
            val manager = context.getSystemService(ActivityManager::class.java)
            fun workers() =
                manager.runningAppProcesses.orEmpty().filter {
                    it.uid == Process.myUid() && it.processName in names
                }
            val opened = linkedMapOf<AetherEngine, Long>()
            fun release(engine: AetherEngine) {
                val handle = checkNotNull(opened.remove(engine))
                try {
                    engine.stop(handle)
                } finally {
                    engine.release(handle)
                }
            }
            try {
                for (slot in 0..1) {
                    val engine = context.entryEngine(slot)
                    val args =
                        WarpProfile(name = "WARP")
                            .plan(
                                47100 + slot,
                                File(context.cacheDir, "worker-$slot"),
                                context.applicationInfo.nativeLibraryDir,
                            )
                            .arguments + "--invalid-entry-argument"
                    val handle = engine.start(args)
                    opened[engine] = handle
                    val deadline = SystemClock.elapsedRealtime() + 5_000
                    while (
                        engine.poll(handle).state == EngineState.STARTING &&
                            SystemClock.elapsedRealtime() < deadline
                    ) SystemClock.sleep(30)
                    assertEquals("INVALID_ARGUMENTS", engine.poll(handle).error)
                }
                val live = workers()
                assertEquals(2, live.size)
                assertTrue(live.all { it.pid != Process.myPid() })
                val first = live.single { it.processName == names.first() }.pid
                release(opened.keys.last())
                val deadline = SystemClock.elapsedRealtime() + 3_000
                while (workers().size != 1 && SystemClock.elapsedRealtime() < deadline) SystemClock
                    .sleep(40)
                assertEquals(first, workers().single().pid)
                assertEquals(
                    "INVALID_ARGUMENTS",
                    opened.entries.single().let { (engine, id) -> engine.poll(id).error },
                )
            } finally {
                for (engine in opened.keys.toList()) release(engine)
            }
            val deadline = SystemClock.elapsedRealtime() + 3_000
            while (workers().isNotEmpty() && SystemClock.elapsedRealtime() < deadline) SystemClock
                .sleep(40)
            assertTrue(workers().isEmpty())
        }

    private fun Socket.send(vararg bytes: Int) =
        getOutputStream().write(bytes.map { it.toByte() }.toByteArray())

    private fun Socket.read(size: Int): ByteArray =
        ByteArray(size).also { DataInputStream(getInputStream()).readFully(it) }

    private fun Socket.initiate(uri: URI) {
        soTimeout = 5000
        connect(InetSocketAddress(loop, uri.port), 5000)
        send(5, 1, 2)
        assertArrayEquals(byteArrayOf(5, 2), read(2))
        val user = uri.userInfo.substringBefore(':').toByteArray()
        val pass = uri.userInfo.substringAfter(':').toByteArray()
        getOutputStream()
            .write(
                byteArrayOf(1, user.size.toByte()) + user + byteArrayOf(pass.size.toByte()) + pass,
            )
        assertArrayEquals(byteArrayOf(1, 0), read(2))
        send(5, 1, 0, 1, 127, 0, 0, 1, 0, 9, 42)
    }

    private fun Socket.greet(command: Int, relayPort: Int): Int {
        soTimeout = 5000
        val methods = read(2)
        assertEquals(5, methods[0].toInt())
        check(read(methods[1].toInt() and 255).any { it.toInt() == 0 })
        send(5, 0)
        assertArrayEquals(byteArrayOf(5, command.toByte(), 0, 1), read(4))
        val address = read(4)
        val port = DataInputStream(getInputStream()).readUnsignedShort()
        send(5, 0, 0, 1, 127, 0, 0, 1, relayPort shr 8, relayPort and 255)
        if (command == 1) assertArrayEquals(loop.address, address)
        return port
    }

    private suspend fun verifyTransport(
        port: Int,
        transport: String,
        checkTraffic: (Socket, UUID) -> Unit,
    ) {
        val user = UUID.randomUUID()
        val server =
            checkNotNull(
                SubscriptionImporter()
                    .importSource("vless://$user@127.0.0.1:$port?type=$transport")
                    .selected,
            )
        val helper = XrayHandshakeHelper(true)
        ServerSocket(0, 1, loop).use { entry ->
            entry.soTimeout = 7500
            try {
                val uri = URI(helper.start(server, entry.localPort))
                Socket().use { client ->
                    client.initiate(uri)
                    entry.accept().use { wire -> checkTraffic(wire, user) }
                }
            } finally {
                helper.stop()
            }
        }
    }

    private fun Socket.expectVless(user: UUID, port: Int) {
        assertEquals(port, greet(1, 0))
        assertEquals(0, DataInputStream(getInputStream()).readUnsignedByte())
        val request = ByteBuffer.wrap(read(16))
        assertEquals(user, UUID(request.long, request.long))
    }

    @Test(timeout = 25_000)
    fun actualBatchMeasurementFollowsTheSelectedEntry() = runBlocking {
        ServerSocket(0, 1, loop).use { target ->
            target.soTimeout = 250
            ServerSocket(0, 1, loop).use { entry ->
                entry.soTimeout = 7500
                val user = UUID.randomUUID()
                val link = "vless://$user@127.0.0.1:${target.localPort}?type=tcp"
                val server = checkNotNull(SubscriptionImporter().importSource(link).selected)
                val helper = XrayHandshakeHelper()
                val results =
                    async(Dispatchers.IO) { helper.measure(listOf(server), entry.localPort) }
                entry.accept().use { it.expectVless(user, target.localPort) }
                assertNull(results.await().single())
            }
            try {
                target.accept().use { fail("PING_DIRECT") }
            } catch (_: SocketTimeoutException) {}
        }
    }

    @Test(timeout = 25_000)
    fun tenSimultaneousProbesReachOnlyTheSelectedEntry() = runBlocking {
        val service =
            context.packageManager.getServiceInfo(
                ComponentName(context, ServerProbeService::class.java),
                0,
            )
        assertFalse(service.exported)
        assertEquals("${context.packageName}:probes", service.processName)
        val manager = context.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        assumeTrue(
            canRunSecondProbe(
                manager.isLowRamDevice,
                info.lowMemory,
                info.availMem,
                info.threshold,
            ),
        )
        ServerSocket(0, 1, loop).use { target ->
            target.soTimeout = 250
            ServerSocket(0, 16, loop).use { entry ->
                entry.soTimeout = 3500
                val destination =
                    requireNotNull(PingTarget.parse("https://probe.example.org:8443/check"))
                val users = List(10) { UUID.randomUUID() }
                val servers = users.map { user ->
                    checkNotNull(
                        ShareLink.parse("vless://$user@127.0.0.1:${target.localPort}?type=tcp"),
                    )
                }
                val helper = XrayHandshakeHelper()
                SecondProbe(context).use { secondary ->
                    val results =
                        async(Dispatchers.IO) {
                            val answered = mutableListOf<String>()
                            testServers(
                                servers,
                                { batch -> helper.measure(batch, entry.localPort, destination) },
                                { batch ->
                                    withContext(Dispatchers.IO) {
                                        secondary.measure(batch, entry.localPort, destination)
                                    }
                                },
                            ) { batch, delays ->
                                assertEquals(batch.map { null }, delays)
                                answered += batch.map { it.id }
                            }
                            answered
                        }
                    val accepted = mutableListOf<Socket>()
                    try {
                        repeat(10) { accepted += entry.accept() }
                        for (socket in accepted) {
                            assertEquals(target.localPort, socket.greet(1, 0))
                            val stream = DataInputStream(socket.getInputStream())
                            assertEquals(0, stream.readUnsignedByte())
                            assertTrue(UUID(stream.readLong(), stream.readLong()) in users)
                            socket.read(stream.readUnsignedByte())
                            assertEquals(1, stream.readUnsignedByte())
                            assertEquals(destination.port, stream.readUnsignedShort())
                            assertEquals(2, stream.readUnsignedByte())
                            assertEquals(
                                destination.host,
                                socket.read(stream.readUnsignedByte()).decodeToString(),
                            )
                        }
                    } finally {
                        accepted.forEach { it.close() }
                    }
                    val ids = results.await()
                    assertEquals(10, ids.size)
                    assertEquals(servers.map { it.id }.toSet(), ids.toSet())
                }
            }
            try {
                target.accept().use { fail("PING_DIRECT") }
            } catch (_: SocketTimeoutException) {}
        }
    }

    @Test(timeout = 25_000)
    fun realXrayCarriesTheSubscriptionConnectionOverTheEntrySocks() = runBlocking {
        ServerSocket(0, 1, loop).use { target ->
            target.soTimeout = 250
            verifyTransport(target.localPort, "tcp") { wire, user ->
                wire.expectVless(user, target.localPort)
            }
            try {
                target.accept().use { fail("TCP_DIRECT") }
            } catch (_: SocketTimeoutException) {}
        }
    }

    @Test(timeout = 25_000)
    fun realXrayCarriesKcpDatagramsThroughTheEntryUdpAssociation() = runBlocking {
        DatagramSocket(0, loop).use { target ->
            target.soTimeout = 250
            DatagramSocket(0, loop).use { relay ->
                relay.soTimeout = 7000
                verifyTransport(target.localPort, "kcp&mtu=1300&tti=40") { wire, _ ->
                    wire.greet(3, relay.localPort)
                    val packet = DatagramPacket(ByteArray(4096), 4096)
                    relay.receive(packet)
                    assertTrue(packet.length > 10)
                    assertArrayEquals(
                        byteArrayOf(0, 0, 0, 1, 127, 0, 0, 1),
                        packet.data.copyOfRange(0, 8),
                    )
                    assertEquals(
                        target.localPort,
                        ByteBuffer.wrap(packet.data, 8, 2).short.toInt() and 65535,
                    )
                }
                try {
                    target.receive(DatagramPacket(ByteArray(4096), 4096))
                    fail("UDP_DIRECT")
                } catch (_: SocketTimeoutException) {}
            }
        }
    }
}
