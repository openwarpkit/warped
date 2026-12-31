package org.openwarpkit.warped.vpn

import android.content.pm.PackageManager
import android.net.VpnService
import android.os.ParcelFileDescriptor
import com.wgtunnel.hevtunnel.TProxyService
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.openwarpkit.warped.warped

internal class TunBridge(private val service: VpnService) : AutoCloseable, TunnelForwarder {
    private val tun = TunInterface(::prepare)
    private var forwarding = false

    fun establish(name: String, dns: List<String>, route: Route) {
        stopForwarding()
        tun.establish(TunPlan(name, dns, route))
    }

    private fun prepare(
        plan: TunPlan,
        active: Boolean,
        repeatFirst: Boolean,
    ): TunRequest<ParcelFileDescriptor> {
        val builder = service.Builder().setSession(plan.name).setMtu(MTU).setBlocking(false)
        if (!active || plan.ipv4) builder.addAddress(V4, 32).addRoute("0.0.0.0", 0)
        if (!active || plan.ipv6) builder.addAddress(V6, 128).addRoute("::", 0)
        if (!active) builder.addRoute(plan.pendingDns, 32)
        for (address in plan.dns(active)) builder.addDnsServer(address)
        val packages = service.packageManager
        val uids = mutableMapOf<String, Int>()
        plan.applyApplications(service.packageName, repeatFirst) { app, include ->
            try {
                val uid = packages.getPackageUid(app, 0)
                if (uid < 0) return@applyApplications false
                if (include) builder.addAllowedApplication(app)
                else builder.addDisallowedApplication(app)
                if (!active) uids[app] = uid
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }
        return TunRequest(if (active) null else plan.pending(uids), builder::establish)
    }

    fun ensureBlocked() {
        check(!forwarding)
        tun.ensureBlocked()
    }

    override fun prepareReconnect() = ensureBlocked()

    override suspend fun forward(port: Int) {
        check(!forwarding)
        require(port in 1..65535)
        currentCoroutineContext().ensureActive()
        val file = File(service.warped.cacheDir, "socks-tunnel.yml")
        file.writeText(socksConfig(port))
        tun.activate { descriptor ->
            val fd = descriptor.fd
            startForwarder(
                start = { TProxyService.TProxyStartService(file.absolutePath, fd) },
                running = { TProxyService.TProxyIsRunning() },
                stop = { check(TProxyService.TProxyStopService()) },
            )
        }
        forwarding = true
    }

    override fun counters(): Pair<Long, Long> {
        check(forwarding && TProxyService.TProxyIsRunning())
        val stats = TProxyService.TProxyGetStats()
        return (stats?.getOrNull(1) ?: 0L) to (stats?.getOrNull(3) ?: 0L)
    }

    override fun stopForwarding() {
        if (!forwarding) return
        try {
            check(TProxyService.TProxyStopService())
        } finally {
            forwarding = false
        }
    }

    override fun close() {
        try {
            stopForwarding()
        } finally {
            tun.close()
        }
    }

    internal companion object {
        internal suspend fun startForwarder(
            start: () -> Boolean,
            running: () -> Boolean,
            stop: () -> Unit,
        ) {
            val context = currentCoroutineContext()
            context.ensureActive()
            check(start())
            try {
                context.ensureActive()
                check(running()) { "TUN_START" }
                context.ensureActive()
            } catch (failure: Throwable) {
                try {
                    stop()
                } catch (cleanup: Throwable) {
                    failure.addSuppressed(cleanup)
                }
                throw failure
            }
        }

        private const val MTU = 1280
        private const val V4 = "192.0.2.2"
        private const val V6 = "2001:db8::2"

        internal fun pendingDns(servers: List<String>): String =
            (1..6).firstNotNullOf { n ->
                "192.0.2.$n".takeIf { it != V4 && it !in servers }
            }

        internal fun socksConfig(port: Int): String =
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
                .trimIndent()
    }
}
