package org.openwarpkit.warped.subscription

import android.app.ActivityManager
import android.app.Application
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Process
import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import org.openwarpkit.warped.model.PingTarget

private const val MAX_PAYLOAD = 256 * 1024
private const val PROBE_HEADROOM = 96L * 1024 * 1024

internal fun canRunSecondProbe(
    lowRam: Boolean,
    lowMemory: Boolean,
    available: Long,
    threshold: Long,
): Boolean = !lowRam && !lowMemory && available - threshold >= PROBE_HEADROOM

class ServerProbeService : Service() {
    private val helper = XrayHandshakeHelper()
    private val probe =
        object : IServerProbe.Stub() {
            override fun measure(servers: ByteArray, upstreamPort: Int, testUrl: String): IntArray =
                try {
                    check(Binder.getCallingUid() == Process.myUid())
                    require(servers.size in 1..MAX_PAYLOAD && upstreamPort in 0..65535)
                    val nodes =
                        Json.decodeFromString<List<SubscriptionServer>>(servers.decodeToString())
                    val results = runBlocking {
                        helper.measure(
                            nodes,
                            upstreamPort.takeUnless { it == 0 },
                            requireNotNull(PingTarget.parse(testUrl)),
                        )
                    }
                    IntArray(results.size) { results[it] ?: -1 }
                } catch (_: Exception) {
                    intArrayOf()
                } finally {
                    servers.fill(0)
                }
        }

    override fun onBind(intent: Intent): IBinder {
        check(Application.getProcessName() == "$packageName:probes")
        return probe
    }
}

internal class SecondProbe(private val context: Context) : ServiceConnection, Closeable {
    private val ready = CompletableDeferred<IServerProbe?>()
    private var bound = false
    @Volatile private var lost = false

    override fun onServiceConnected(name: ComponentName, service: IBinder) {
        ready.complete(IServerProbe.Stub.asInterface(service))
    }

    override fun onServiceDisconnected(name: ComponentName) {
        lost = true
        ready.complete(null)
    }

    override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)

    override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)

    private fun hasCapacity(): Boolean {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return false
        val memory = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(memory)
        return canRunSecondProbe(
            manager.isLowRamDevice,
            memory.lowMemory,
            memory.availMem,
            memory.threshold,
        )
    }

    suspend fun measure(
        servers: List<SubscriptionServer>,
        port: Int?,
        target: PingTarget = PingTarget.default,
    ): List<Int?>? {
        val values =
            try {
                request(servers, port, target)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        if (values == null) close()
        return values
    }

    private suspend fun request(
        servers: List<SubscriptionServer>,
        port: Int?,
        target: PingTarget,
    ): List<Int?>? {
        if (lost || !hasCapacity()) return null
        if (!bound) {
            val intent = Intent(context, ServerProbeService::class.java)
            bound = true
            if (!context.bindService(intent, this, Context.BIND_AUTO_CREATE)) return null
        }
        val remote = withTimeoutOrNull(2000) { ready.await() } ?: return null
        currentCoroutineContext().ensureActive()
        val payload = Json.encodeToString(servers).encodeToByteArray()
        val delays =
            try {
                if (payload.size > MAX_PAYLOAD) return null
                remote.measure(payload, port ?: 0, target.url)
            } finally {
                payload.fill(0)
            }
        if (delays.size != servers.size || delays.any { it !in -1..9999 }) return null
        return delays.map { it.takeIf { ms -> ms >= 0 } }
    }

    override fun close() {
        if (bound) {
            bound = false
            lost = true
            try {
                context.unbindService(this)
            } catch (_: IllegalArgumentException) {}
        }
    }
}
