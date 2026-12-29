package org.openwarpkit.warped.vpn

import android.content.pm.PackageManager
import android.net.VpnService
import android.os.ParcelFileDescriptor
import com.wgtunnel.hevtunnel.TProxyService
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.openwarpkit.warped.R

internal class TunBridge(private val service: VpnService) : AutoCloseable, TunnelForwarder {
    private data class Plan(
        val name: String,
        val dns: List<String>,
        val excludedApps: Set<String>,
        val includedApps: Set<String>?,
    )

    private var plan: Plan? = null
    private var descriptor: ParcelFileDescriptor? = null
    private var forwarding = false

    fun establish(name: String, dns: List<String>, route: Route) {
        stopForwarding()
        install(
            Plan(name, dns.toList(), route.excludedApps.toSet(), route.includedApps?.toSet()),
            active = false,
        )
    }

    private fun install(next: Plan, active: Boolean) {
        val (name, dns, excludedApps, includedApps) = next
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
        if (active) {
            require(dns.isNotEmpty())
            for (address in dns) builder.addDnsServer(address)
        } else {
            val pending = pendingDns(dns)
            builder.addRoute(pending, 32).addDnsServer(pending)
        }
        val packages =
            if (includedApps == null) excludedApps + service.packageName
            else includedApps - service.packageName
        var installed = 0
        for (app in packages) {
            try {
                if (includedApps != null) builder.addAllowedApplication(app)
                else builder.addDisallowedApplication(app)
                installed++
            } catch (_: PackageManager.NameNotFoundException) {
                continue
            }
        }
        if (includedApps != null && installed == 0) {
            throw TunnelFailure(R.string.warped_choose_app)
        }
        val fresh = checkNotNull(builder.establish())
        val old = descriptor
        descriptor = fresh
        plan = next
        old?.close()
    }

    override fun prepareReconnect() {
        check(!forwarding)
        install(checkNotNull(plan), active = false)
    }

    override suspend fun forward(port: Int) {
        check(!forwarding)
        require(port in 1..65535)
        currentCoroutineContext().ensureActive()
        val file = File(service.cacheDir, "socks-tunnel.yml")
        file.writeText(socksConfig(port))
        currentCoroutineContext().ensureActive()
        install(checkNotNull(plan), active = true)
        val fd = checkNotNull(descriptor).fd
        startForwarder(
            start = { TProxyService.TProxyStartService(file.absolutePath, fd) },
            running = { TProxyService.TProxyIsRunning() },
            stop = { check(TProxyService.TProxyStopService()) },
        )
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
            val old = descriptor
            descriptor = null
            plan = null
            old?.close()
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
