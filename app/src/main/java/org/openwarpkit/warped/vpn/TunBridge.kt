package org.openwarpkit.warped.vpn

import android.content.pm.PackageManager
import android.net.VpnService
import android.os.ParcelFileDescriptor
import com.wgtunnel.hevtunnel.TProxyService
import java.io.File
import kotlinx.coroutines.delay

internal class TunBridge(private val service: VpnService) : AutoCloseable {
    private var descriptor: ParcelFileDescriptor? = null
    private var forwarding = false

    fun establish(name: String, dns: List<String>, excludedApps: Set<String>) {
        stopForwarding()
        val builder =
            service
                .Builder()
                .setSession(name)
                .setMtu(MTU)
                .addAddress(V4, 32)
                .addAddress(V6, 128)
                .addRoute("0.0.0.0", 0)
                .addRoute("::", 0)
                .setBlocking(false)
                .addDisallowedApplication(service.packageName)
        for (address in dns) builder.addDnsServer(address)
        for (app in excludedApps - service.packageName) {
            try {
                builder.addDisallowedApplication(app)
            } catch (_: PackageManager.NameNotFoundException) {
                continue
            }
        }
        val old = descriptor
        descriptor = checkNotNull(builder.establish())
        old?.close()
    }

    suspend fun forward(port: Int) {
        check(!forwarding)
        require(port in 1..65535)
        val file = File(service.cacheDir, "socks-tunnel.yml")
        file.writeText(
            """
            misc:
              task-stack-size: 24576
            tunnel:
              mtu: $MTU
              ipv4: '$V4'
              ipv6: '$V6'
            socks5:
              address: '127.0.0.1'
              port: $port
              udp: 'udp'
            """
                .trimIndent(),
        )
        check(TProxyService.TProxyStartService(file.absolutePath, checkNotNull(descriptor).fd))
        forwarding = true
        repeat(50) {
            if (TProxyService.TProxyIsRunning()) return
            delay(20)
        }
        error("TUN_START")
    }

    fun counters(): Pair<Long, Long> {
        check(forwarding && TProxyService.TProxyIsRunning())
        val stats = TProxyService.TProxyGetStats()
        return (stats?.getOrNull(1) ?: 0L) to (stats?.getOrNull(3) ?: 0L)
    }

    fun stopForwarding() {
        if (forwarding) {
            TProxyService.TProxyStopService()
            forwarding = false
        }
    }

    override fun close() {
        try {
            stopForwarding()
        } finally {
            descriptor?.close()
            descriptor = null
        }
    }

    private companion object {
        const val MTU = 1280
        const val V4 = "192.0.2.2"
        const val V6 = "2001:db8::2"
    }
}
