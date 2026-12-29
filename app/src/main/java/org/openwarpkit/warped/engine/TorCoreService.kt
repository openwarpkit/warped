package org.openwarpkit.warped.engine

import android.app.Application
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.RemoteException
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess
import org.openwarpkit.warped.model.Carrier

class TorCoreService : ProcessCoreService("tor")

abstract class ProcessCoreService(private val suffix: String) : Service() {
    private val core =
        object : ITorCore.Stub() {
            private var handle = 0L

            @Synchronized
            override fun start(payload: ByteArray): Long =
                try {
                    check(Binder.getCallingUid() == Process.myUid() && handle == 0L)
                    NativeBinding.start(payload).also { handle = it }
                } finally {
                    payload.fill(0)
                }

            @Synchronized override fun poll(): LongArray = NativeBinding.poll(handle)

            @Synchronized
            override fun stop() {
                if (handle > 0L) NativeBinding.stop(handle)
            }

            @Synchronized
            override fun release() {
                if (handle > 0L) NativeBinding.release(handle)
                handle = 0L
            }
        }

    override fun onBind(intent: Intent): IBinder? {
        check(Application.getProcessName() == "$packageName:$suffix")
        return core.takeIf { NativeBinding.available }
    }

    override fun onDestroy() {
        try {
            core.stop()
            core.release()
        } finally {
            super.onDestroy()
            if (Application.getProcessName() == "$packageName:$suffix") {
                Handler(mainLooper).post { exitProcess(0) }
            }
        }
    }
}

internal fun Context.engineFor(carrier: Carrier): AetherEngine {
    if (carrier != Carrier.TOR || !NativeBinding.available) return AetherEngine()
    val app = applicationContext
    return AetherEngine { request ->
        require(
            "--tor-reverse" in request.arguments && request.manual == null && !request.handoff,
        )
        ProcessCoreSession.open(app, request, TorCoreService::class.java, "CORE_TOR")
    }
}

private class CoreConnection : ServiceConnection, IBinder.DeathRecipient {
    private val ready = CountDownLatch(1)
    private val exited = CountDownLatch(1)
    @Volatile private var service: ITorCore? = null

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        try {
            binder.linkToDeath(this, 0)
            service = ITorCore.Stub.asInterface(binder)
        } catch (_: RemoteException) {
            binderDied()
        } finally {
            ready.countDown()
        }
    }

    override fun binderDied() {
        service = null
        ready.countDown()
        exited.countDown()
    }

    override fun onServiceDisconnected(name: ComponentName) = binderDied()

    override fun onBindingDied(name: ComponentName) = binderDied()

    override fun onNullBinding(name: ComponentName) = binderDied()

    fun awaitService(): ITorCore {
        if (!ready.await(10, TimeUnit.SECONDS)) throw IOException("CORE_BIND_TIMEOUT")
        return service ?: throw IOException("CORE_BIND_FAILED")
    }

    fun detach(context: Context) {
        context.unbindService(this)
        if (service != null && !exited.await(5, TimeUnit.SECONDS)) {
            throw IOException("CORE_STOP_TIMEOUT")
        }
    }
}

internal class ProcessCoreSession
private constructor(
    private val context: Context,
    private val connection: CoreConnection,
    private val remote: ITorCore,
    private val handle: Long,
    private val failureCode: String,
) : EngineSession {
    override fun poll(): EngineSnapshot =
        try {
            nativeSnapshot(handle) { remote.poll() }
        } catch (_: RemoteException) {
            failure(failureCode)
        }

    override fun stop() {
        try {
            remote.stop()
        } catch (_: RemoteException) {}
    }

    override fun close() {
        try {
            remote.release()
        } catch (_: RemoteException) {} finally {
            connection.detach(context)
        }
    }

    companion object {
        fun open(
            context: Context,
            request: EngineRequest,
            serviceType: Class<out ProcessCoreService>,
            failureCode: String,
        ): EngineSession {
            check(Looper.myLooper() != Looper.getMainLooper())
            val connection = CoreConnection()
            val intent = Intent(context, serviceType)
            if (!context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) {
                context.unbindService(connection)
                throw IOException("CORE_BIND_FAILED")
            }
            try {
                val service = connection.awaitService()
                val payload = request.payload()
                val handle =
                    try {
                        service.start(payload)
                    } finally {
                        payload.fill(0)
                    }
                return ProcessCoreSession(context, connection, service, handle, failureCode)
            } catch (error: Throwable) {
                try {
                    connection.detach(context)
                } catch (cleanup: Throwable) {
                    error.addSuppressed(cleanup)
                }
                throw error
            }
        }
    }
}
