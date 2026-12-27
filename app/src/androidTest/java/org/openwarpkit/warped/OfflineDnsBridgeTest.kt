package org.openwarpkit.warped

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wgtunnel.hevtunnel.TProxyService
import java.io.DataInputStream
import java.io.File
import java.io.FileDescriptor
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.vpn.TunBridge

@RunWith(AndroidJUnit4::class)
class OfflineDnsBridgeTest {
    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val clientIp = "c0000202".hexToByteArray()
    private val resolverIp = "c0000201".hexToByteArray()

    @Test
    fun freshUdpAssociationsReturnBothDnsFamiliesThroughTun() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        requireOfflineEmulator(context)
        assertFalse(TProxyService.TProxyIsRunning())
        val tun = FileDescriptor()
        val client = FileDescriptor()
        Os.socketpair(OsConstants.AF_UNIX, OsConstants.SOCK_DGRAM, 0, tun, client)
        try {
            Os.fcntlInt(tun, OsConstants.F_SETFL, OsConstants.O_NONBLOCK)
            ServerSocket(0, 4, loopback).use { server ->
                server.soTimeout = TIMEOUT
                val config = File.createTempFile("dns-test", ".yml", context.cacheDir)
                try {
                    config.writeText(TunBridge.socksConfig(server.localPort))
                    ParcelFileDescriptor.dup(tun).use { descriptor ->
                        runBlocking {
                            TunBridge.startForwarder(
                                start = {
                                    TProxyService.TProxyStartService(
                                        config.absolutePath,
                                        descriptor.fd,
                                    )
                                },
                                running = { TProxyService.TProxyIsRunning() },
                                stop = { check(TProxyService.TProxyStopService()) },
                            )
                        }
                        try {
                            repeat(3) { round ->
                                val order = if (round == 1) listOf(28, 1) else listOf(1, 28)
                                exchange(server, client, 48000 + round, order)
                            }
                        } finally {
                            TProxyService.TProxyStopService()
                        }
                        assertFalse(TProxyService.TProxyIsRunning())
                    }
                } finally {
                    config.delete()
                }
            }
        } finally {
            Os.close(tun)
            Os.close(client)
        }
    }

    private fun exchange(
        server: ServerSocket,
        client: FileDescriptor,
        port: Int,
        order: List<Int>,
    ) {
        val queries = order.associateWith { type -> query(type, port) }
        for (payload in queries.values) {
            val request = packet(payload, port)
            assertEquals(request.size, Os.write(client, request, 0, request.size))
        }
        server.accept().use { control ->
            DatagramSocket(0, loopback).use { relay ->
                relay.soTimeout = TIMEOUT
                associate(control, relay.localPort)
                val replies = mutableListOf<DatagramPacket>()
                val pending = queries.toMutableMap()
                repeat(queries.size) {
                    val frame = DatagramPacket(ByteArray(1280), 1280)
                    relay.receive(frame)
                    assertTrue(frame.address.isLoopbackAddress)
                    val bytes = frame.data
                    assertTrue(frame.length >= 22)
                    assertTrue(bytes.copyOfRange(0, 4).contentEquals(byteArrayOf(0, 0, 0, 1)))
                    assertTrue(bytes.copyOfRange(4, 8).contentEquals(resolverIp))
                    assertEquals(53, word(bytes, 8))
                    val type = word(bytes, frame.length - 4)
                    val request = checkNotNull(pending.remove(type))
                    assertTrue(request.contentEquals(bytes.copyOfRange(10, frame.length)))
                    val response = bytes.copyOf(10) + answer(request, type)
                    replies += DatagramPacket(response, response.size, frame.socketAddress)
                }
                replies.asReversed().forEach(relay::send)
                val expected = queries.mapValues { (type, q) -> answer(q, type) }.toMutableMap()
                val deadline = SystemClock.elapsedRealtime() + TIMEOUT
                var sawSolicitation = false
                while (expected.isNotEmpty()) {
                    val data = readTun(client, deadline)
                    if (isLoopbackDad(data)) {
                        assertFalse(sawSolicitation)
                        sawSolicitation = true
                        continue
                    }
                    assertTrue(data.size >= 40)
                    assertEquals(0x45, data[0].toInt())
                    assertEquals(17, data[9].toInt())
                    assertEquals(data.size, word(data, 2))
                    assertTrue(data.copyOfRange(12, 16).contentEquals(resolverIp))
                    assertTrue(data.copyOfRange(16, 20).contentEquals(clientIp))
                    assertEquals(53, word(data, 20))
                    assertEquals(port, word(data, 22))
                    assertEquals(data.size - 20, word(data, 24))
                    val type = word(data, 28 + queries.values.first().size - 4)
                    assertTrue(
                        checkNotNull(expected.remove(type))
                            .contentEquals(data.copyOfRange(28, data.size)),
                    )
                }
            }
        }
    }

    private fun associate(socket: Socket, port: Int) {
        assertTrue(socket.inetAddress.isLoopbackAddress)
        socket.soTimeout = TIMEOUT
        val input = DataInputStream(socket.getInputStream())
        val output = socket.getOutputStream()
        assertEquals(5, input.readUnsignedByte())
        val methods = ByteArray(input.readUnsignedByte())
        input.readFully(methods)
        assertTrue(0.toByte() in methods)
        output.write(byteArrayOf(5, 0))
        assertEquals(5, input.readUnsignedByte())
        assertEquals(3, input.readUnsignedByte())
        assertEquals(0, input.readUnsignedByte())
        val addressLength =
            when (input.readUnsignedByte()) {
                1 -> 4
                4 -> 16
                3 -> input.readUnsignedByte()
                else -> throw AssertionError()
            }
        input.readFully(ByteArray(addressLength + 2))
        output.write(byteArrayOf(5, 0, 0, 1) + loopback.address + short(port))
    }

    private fun isLoopbackDad(data: ByteArray): Boolean =
        data.size == 64 &&
            (data[0].toInt() ushr 4) == 6 &&
            word(data, 4) == 24 &&
            data[6].toInt() == 58 &&
            data[7] == 255.toByte() &&
            (8..23).all { data[it].toInt() == 0 } &&
            data.copyOfRange(24, 40).contentEquals(LOOPBACK_SOLICITED_NODE) &&
            data[40] == 135.toByte() &&
            data[41].toInt() == 0 &&
            (44..62).all { data[it].toInt() == 0 } &&
            data[63].toInt() == 1

    private fun readTun(client: FileDescriptor, deadline: Long): ByteArray {
        val waiter =
            StructPollfd().apply {
                fd = client
                events = OsConstants.POLLIN.toShort()
            }
        val remaining = deadline - SystemClock.elapsedRealtime()
        assertTrue(remaining > 0)
        assertEquals(1, Os.poll(arrayOf(waiter), remaining.toInt()))
        assertTrue((waiter.revents.toInt() and OsConstants.POLLIN) != 0)
        val packet = ByteArray(1280)
        return packet.copyOf(Os.read(client, packet, 0, packet.size))
    }

    private fun packet(payload: ByteArray, port: Int): ByteArray {
        val packet = ByteBuffer.allocate(28 + payload.size)
        packet.putShort(0x4500).putShort(packet.capacity().toShort()).putInt(0)
        packet.putShort(0x4011).putShort(0).put(clientIp).put(resolverIp)
        val sum = (0 until 20 step 2).sumOf { word(packet.array(), it) }
        val folded = (sum and 0xffff) + (sum ushr 16)
        packet.putShort(10, ((folded and 0xffff) + (folded ushr 16)).inv().toShort())
        packet.putShort(port.toShort()).putShort(53)
        packet.putShort((payload.size + 8).toShort()).putShort(0).put(payload)
        return packet.array()
    }

    private fun query(type: Int, port: Int) =
        short(port + type) +
            "010000010000000000000161047465737400".hexToByteArray() +
            short(type) +
            short(1)

    private fun answer(query: ByteArray, type: Int): ByteArray {
        val answer = query.copyOf()
        answer[2] = 0x81.toByte()
        answer[3] = 0x80.toByte()
        answer[7] = 1
        val data = if (type == 1) "c0000203" else "20010db8000000000000000000000003"
        val record = data.hexToByteArray()
        return answer +
            "c00c".hexToByteArray() +
            short(type) +
            "00010000003c".hexToByteArray() +
            short(record.size) +
            record
    }

    private fun short(value: Int) = byteArrayOf((value ushr 8).toByte(), value.toByte())

    private fun word(bytes: ByteArray, offset: Int) =
        ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)

    private companion object {
        const val TIMEOUT = 5_000
        val LOOPBACK_SOLICITED_NODE = "ff0200000000000000000001ff000001".hexToByteArray()
    }
}
