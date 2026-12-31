package org.openwarpkit.warped.vpn

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.DOH_VIRTUAL_DNS
import org.openwarpkit.warped.model.IpMode

internal data class PendingTun(
    val network: Long,
    val name: String,
    val dns: List<String>,
    val include: Boolean,
    val uids: Map<String, Int>,
)

internal class TunRequest<D : AutoCloseable>(val pending: PendingTun?, val open: () -> D?)

internal class TunPlan(val name: String, dns: List<String>, route: Route) {
    val trafficIp = route.profile?.trafficIp ?: IpMode.DUAL
    val ipv4 = trafficIp != IpMode.IPV6 || DOH_VIRTUAL_DNS in dns
    val ipv6 = trafficIp != IpMode.IPV4
    private val network = route.uplink.takeIf { it.type == Transport.WIFI }?.id
    val wifi = network != null
    private val servers = dns.toList()
    private val include = route.includedApps != null
    private val packages = (route.includedApps ?: route.excludedApps).toSet()
    val pendingDns = TunBridge.pendingDns(servers)

    fun pending(uids: Map<String, Int>): PendingTun? = network?.let {
        PendingTun(it, name, servers, include, uids.toMap())
    }

    fun dns(active: Boolean): List<String> {
        if (!active) return listOf(pendingDns)
        require(servers.isNotEmpty())
        return servers
    }

    fun applyApplications(
        self: String,
        repeatFirst: Boolean = false,
        add: (String, Boolean) -> Boolean,
    ) {
        var first: String? = null
        if (!include) {
            check(add(self, false))
            first = self
        }
        for (app in packages) {
            if (app != self && add(app, include) && first == null) first = app
        }
        if (first == null) throw TunnelFailure(R.string.warped_choose_app)
        // Android compares package lists for VPN handover but routes a set of UIDs.
        if (repeatFirst) check(add(first, include))
    }
}

internal class TunInterface<D : AutoCloseable>(
    private val prepare: (TunPlan, Boolean, Boolean) -> TunRequest<D>,
) : AutoCloseable {
    private class Installed<D>(
        val plan: TunPlan,
        val active: Boolean,
        val descriptor: D,
        val pending: PendingTun?,
        val repeatFirst: Boolean,
    )

    private var current: Installed<D>? = null

    fun establish(plan: TunPlan) {
        replace(plan, active = false)
    }

    private fun replace(plan: TunPlan, active: Boolean): D {
        val old = current
        val repeatFirst = plan.wifi && old != null && (old.repeatFirst xor (old.active && !active))
        val request = prepare(plan, active, repeatFirst)
        if (
            !active &&
                old != null &&
                !old.active &&
                request.pending != null &&
                old.pending == request.pending
        ) {
            current = Installed(plan, false, old.descriptor, request.pending, old.repeatFirst)
            return old.descriptor
        }
        val fresh = checkNotNull(request.open())
        current = Installed(plan, active, fresh, request.pending, repeatFirst)
        old?.descriptor?.close()
        return fresh
    }

    fun ensureBlocked() {
        val installed = current ?: return
        if (installed.active) establish(installed.plan)
    }

    suspend fun activate(start: suspend (D) -> Unit) {
        val context = currentCoroutineContext()
        context.ensureActive()
        val installed = checkNotNull(current)
        check(!installed.active)
        try {
            val descriptor = replace(installed.plan, active = true)
            context.ensureActive()
            start(descriptor)
        } catch (failure: Throwable) {
            try {
                ensureBlocked()
            } catch (cleanup: Throwable) {
                failure.addSuppressed(cleanup)
            }
            throw failure
        }
    }

    override fun close() {
        val old = current
        current = null
        old?.descriptor?.close()
    }
}
