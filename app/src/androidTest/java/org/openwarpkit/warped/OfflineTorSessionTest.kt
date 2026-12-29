package org.openwarpkit.warped

import android.app.ActivityManager
import android.content.ComponentName
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.engine.AetherEngine
import org.openwarpkit.warped.engine.EngineState
import org.openwarpkit.warped.engine.TorCoreService
import org.openwarpkit.warped.engine.engineFor
import org.openwarpkit.warped.model.Carrier
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.vpn.plan

@RunWith(AndroidJUnit4::class)
class OfflineTorSessionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun privateTorWorkerIsReleasedBetweenAttemptsWithoutStoppingTheApp() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("warpedOfflineTor") == "true")
        requireOfflineEmulator(context)
        check(context.packageName == "org.openwarpkit.warped.debug")
        check(AetherEngine.supportsManualNoise())
        val mainProcess = Process.myPid()
        val info =
            context.packageManager.getServiceInfo(
                ComponentName(context, TorCoreService::class.java),
                0,
            )
        assertFalse(info.exported)
        assertEquals("${context.packageName}:tor", info.processName)
        val app = context.getSystemService(ActivityManager::class.java)
        fun tor() =
            app.runningAppProcesses.orEmpty().firstOrNull {
                it.uid == Process.myUid() && it.processName == info.processName
            }
        val profile =
            WarpProfile(name = "WARP", protocol = Protocol.MASQUE_H2, carrier = Carrier.TOR)
        val arguments =
            profile
                .plan(
                    41937,
                    File(context.cacheDir, "tor-test"),
                    context.applicationInfo.nativeLibraryDir,
                )
                .arguments + "--warped-test-invalid-option"
        val engine = context.engineFor(Carrier.TOR)
        val workers = mutableSetOf<Int>()
        runBlocking(Dispatchers.IO) {
            repeat(3) {
                requireOfflineEmulator(context)
                val handle = engine.start(arguments)
                try {
                    val worker = checkNotNull(tor())
                    assertTrue(worker.pid != mainProcess && workers.add(worker.pid))
                    val limit = SystemClock.elapsedRealtime() + 5000
                    var snapshot = engine.poll(handle)
                    while (
                        snapshot.state == EngineState.STARTING &&
                            SystemClock.elapsedRealtime() < limit
                    ) {
                        SystemClock.sleep(40)
                        snapshot = engine.poll(handle)
                    }
                    assertEquals(EngineState.FAILED, snapshot.state)
                    assertEquals("INVALID_ARGUMENTS", snapshot.error)
                } finally {
                    try {
                        engine.stop(handle)
                    } finally {
                        engine.release(handle)
                    }
                }
                val limit = SystemClock.elapsedRealtime() + 3000
                while (tor() != null && SystemClock.elapsedRealtime() < limit) SystemClock.sleep(40)
                assertTrue(tor() == null)
                assertTrue(Process.myPid() == mainProcess)
                assertEquals(EngineState.STOPPED, engine.poll(handle).state)
            }
        }
    }
}
