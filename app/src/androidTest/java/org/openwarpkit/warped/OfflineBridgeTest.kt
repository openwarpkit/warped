package org.openwarpkit.warped

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wgtunnel.hevtunnel.TProxyService
import java.io.File
import java.io.FileDescriptor
import java.net.InetAddress
import java.net.ServerSocket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineBridgeTest {
    @Test
    fun nativeTunReadsDatagramsAndContactsOnlyTheLoopbackSocksFixture() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        requireOfflineEmulator(context)
        val tun = FileDescriptor()
        val client = FileDescriptor()
        Os.socketpair(OsConstants.AF_UNIX, OsConstants.SOCK_DGRAM, 0, tun, client)
        try {
            Os.fcntlInt(tun, OsConstants.F_SETFL, OsConstants.O_NONBLOCK)
            val loopback = InetAddress.getByName("127.0.0.1")
            ServerSocket(0, 1, loopback).use { fixture ->
                fixture.soTimeout = 5_000
                val config = File.createTempFile("offline-tun", ".yml", context.cacheDir)
                try {
                    config.writeText(
                        """
                        misc:
                          task-stack-size: 24576
                        tunnel:
                          mtu: 1280
                          ipv4: '192.0.2.2'
                          ipv6: '2001:db8::2'
                        socks5:
                          address: '127.0.0.1'
                          port: ${fixture.localPort}
                          udp: 'udp'
                        """
                            .trimIndent(),
                    )
                    ParcelFileDescriptor.dup(tun).use { descriptor ->
                        assertTrue(
                            TProxyService.TProxyStartService(config.absolutePath, descriptor.fd),
                        )
                        try {
                            val deadline = SystemClock.elapsedRealtime() + 5_000
                            while (
                                !TProxyService.TProxyIsRunning() &&
                                    SystemClock.elapsedRealtime() < deadline
                            ) {
                                SystemClock.sleep(20)
                            }
                            assertTrue(TProxyService.TProxyIsRunning())
                            val packet =
                                "45000020000100004011f6c8c0000202c0000201afc8afc9000c000001020304"
                                    .hexToByteArray()
                            assertEquals(packet.size, Os.write(client, packet, 0, packet.size))
                            fixture.accept().use { socket ->
                                socket.soTimeout = 3_000
                                assertTrue(socket.inetAddress.isLoopbackAddress)
                                assertEquals(5, socket.getInputStream().read())
                            }
                            assertEquals(4, requireNotNull(TProxyService.TProxyGetStats()).size)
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
}
