package org.openwarpkit.warped

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.io.DataInputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import libXray.LibXray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.control.SubscriptionRefresh
import org.openwarpkit.warped.control.SubscriptionSchedule
import org.openwarpkit.warped.engine.AetherEngine
import org.openwarpkit.warped.engine.EngineState
import org.openwarpkit.warped.engine.ManualNoise
import org.openwarpkit.warped.subscription.SubscriptionImporter
import org.openwarpkit.warped.subscription.XrayHandshakeHelper

internal fun requireOfflineEmulator(context: Context) {
    assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
    val networks = context.getSystemService(ConnectivityManager::class.java)
    check(networks.activeNetwork == null)
    if (Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON) == 1)
        return
    check(InstrumentationRegistry.getArguments().getString("warpedOfflineWifi") == "true")
    WifiOnlyEmulator.requireOffline()
    @Suppress("DEPRECATION")
    check(
        networks.allNetworks.all {
            networks.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ==
                true
        },
    )
}

@RunWith(AndroidJUnit4::class)
class OfflineRuntimeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun offline() {
        requireOfflineEmulator(context)
    }

    @Test
    fun subscriptionRefreshKeepsOneDailyJobAcrossRestartsAndCancelsOnDisable() = runBlocking {
        check(context.packageName == "org.openwarpkit.warped.debug")
        val work = WorkManager.getInstance(context)
        fun active() =
            work.getWorkInfosForUniqueWork("warped.refresh").get(5, TimeUnit.SECONDS).filterNot {
                it.state.isFinished
            }

        fun schedule() = SubscriptionSchedule { SubscriptionRefresh.schedule(context, it) }
        check(active().isEmpty())
        try {
            val first = schedule()
            first.sync({ true }) { error("enqueue") }
            val job = active().single()
            assertEquals(WorkInfo.State.ENQUEUED, job.state)
            assertEquals(NetworkType.CONNECTED, job.constraints.requiredNetworkType)
            val day = TimeUnit.DAYS.toMillis(1)
            assertEquals(day, job.initialDelayMillis)
            assertEquals(day, checkNotNull(job.periodicityInfo).repeatIntervalMillis)
            first.sync({ true }) { error("duplicate") }
            val next = schedule()
            next.sync({ true }) { error("restart") }
            assertEquals(job.id, active().single().id)
            next.sync({ false }) { error("cancel") }
            assertTrue(active().isEmpty())
        } finally {
            SubscriptionRefresh.schedule(context, false)
        }
    }

    @Test
    fun bundledToolsAreExecutableAndAetherReportsVersion() {
        val libs = File(context.applicationInfo.nativeLibraryDir)
        for (name in listOf("libaether_cli.so", "libpsiphon.so", "liblyrebird.so")) {
            assertTrue(name, File(libs, name).canExecute())
        }
        val process =
            ProcessBuilder(File(libs, "libaether_cli.so").absolutePath, "--version")
                .directory(context.cacheDir)
                .redirectErrorStream(true)
                .start()
        try {
            assertTrue(process.waitFor(15, TimeUnit.SECONDS))
            assertEquals(0, process.exitValue())
            val version = process.inputStream.bufferedReader().use { it.readText() }
            assertTrue(version.trim().startsWith("aether "))
        } finally {
            process.destroy()
        }
    }

    @Test
    fun manualEngineCanRejectInvalidArgumentsAndReleaseNativeSession() {
        assumeTrue(AetherEngine.supportsManualNoise())
        val core = AetherEngine()
        val args =
            listOf(
                "--invalid-argument",
                "--wg",
                "--bind",
                "127.0.0.1:50001",
                "--config",
                File(context.cacheDir, "offline.toml").absolutePath,
                "--native-lib-dir",
                context.applicationInfo.nativeLibraryDir,
            )
        val handle = core.start(args, ManualNoise(2, 40, 80, i3 = "<r 6>"))
        try {
            val end = SystemClock.elapsedRealtime() + 10_000
            while (
                core.poll(handle).state == EngineState.STARTING &&
                    SystemClock.elapsedRealtime() < end
            ) {
                SystemClock.sleep(20)
            }
            val snapshot = core.poll(handle)
            assertEquals(EngineState.FAILED, snapshot.state)
            assertEquals("INVALID_ARGUMENTS", snapshot.error)
            assertFalse(snapshot.handoffComplete)
        } finally {
            core.stop(handle)
            core.release(handle)
        }
        assertEquals(EngineState.STOPPED, core.poll(handle).state)
    }

    @Test
    fun xrayStartsAuthenticatedLoopbackAndStopsBeforeAnyConnect() = runBlocking {
        val link = "vless://11111111-2222-4333-a444-555555555555@127.0.0.1:9?type=tcp"
        val server = requireNotNull(SubscriptionImporter().importSource(link).selected)
        val helper = XrayHandshakeHelper()
        repeat(2) {
            try {
                val endpoint = URI(helper.start(server))
                assertEquals("127.0.0.1", endpoint.host)
                val user = endpoint.userInfo.substringBefore(':').toByteArray()
                val password = endpoint.userInfo.substringAfter(':').toByteArray()
                Socket().use { socket ->
                    socket.soTimeout = 4_000
                    socket.connect(InetSocketAddress(endpoint.host, endpoint.port), 4_000)
                    val input = DataInputStream(socket.getInputStream())
                    val output = socket.getOutputStream()
                    output.write(byteArrayOf(5, 1, 2))
                    assertEquals(5, input.readUnsignedByte())
                    assertEquals(2, input.readUnsignedByte())
                    output.write(
                        byteArrayOf(1, user.size.toByte()) +
                            user +
                            byteArrayOf(password.size.toByte()) +
                            password,
                    )
                    assertEquals(1, input.readUnsignedByte())
                    assertEquals(0, input.readUnsignedByte())
                }
            } finally {
                helper.stop()
            }
            val result = LibXray.invoke("""{"apiVersion":3,"method":"getXrayState"}""")
            val response = Json.parseToJsonElement(result).jsonObject
            assertTrue(response.getValue("success").jsonPrimitive.boolean)
            assertFalse(
                response.getValue("data").jsonObject.getValue("running").jsonPrimitive.boolean,
            )
        }
    }
}
