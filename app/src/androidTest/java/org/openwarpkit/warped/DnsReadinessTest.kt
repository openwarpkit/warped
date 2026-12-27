package org.openwarpkit.warped

import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.vpn.WarpVpnService

@RunWith(AndroidJUnit4::class)
class DnsReadinessTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val context = runner.targetContext
    private val run = UUID.randomUUID().toString().replace("-", "")
    private val processes = mutableSetOf<String>()

    @Test
    fun checkFreshAndResidentResolvers() {
        assumeTrue(args.getString("warpedDns") == "warp-emulator")
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        check(context.packageName == "org.openwarpkit.warped.debug")
        check(VpnService.prepare(context) == null)
        val api = args.getString("api") ?: "default"
        val family = api == "family"
        check(family || api in setOf("default", "bound", "https"))
        val early = args.getString("early") == "true"
        val first = args.getString("first") ?: "resident"
        check(first == "resident" || first == "fresh")
        val app = context.warped
        runBlocking {
            val data = app.repository.read()
            val profile = data.profiles.single()
            check(
                profile.protocol in
                    setOf(Protocol.MASQUE_H3, Protocol.MASQUE_H2, Protocol.WIREGUARD),
            )
            check(
                profile == WarpProfile(id = profile.id, name = "WARP", protocol = profile.protocol),
            )
            check(data.subscriptions.isEmpty())
            check(
                !data.settings.autoConnect &&
                    !data.settings.killSwitch &&
                    data.settings.excludedApps.isEmpty(),
            )
            check(app.status.value.phase == Phase.IDLE && !app.serviceRunning)
            val identity = File(context.noBackupFilesDir, "identities").resolve(profile.id)
            val config =
                if (profile.protocol == Protocol.WIREGUARD) "identity.toml"
                else "identity-masque.toml"
            check(identity.resolve(config).isFile)
            val marker = identity.resolve("verified-route").isFile
            val observed = async(Dispatchers.IO) { probe("wait") }
            var changed = false
            var ready = 0L
            val monitor =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    app.status.collect { status ->
                        if (ready == 0L && status.phase == Phase.CONNECTED)
                            ready = SystemClock.elapsedRealtime()
                        if (
                            ready != 0L &&
                                (status.phase != Phase.CONNECTED || status.id != profile.id)
                        )
                            changed = true
                    }
                }
            try {
                delay(500)
                WarpVpnService.connect(context, profile.id)
                val seen = observed.await()
                val visible = checkNotNull(seen["vpnSeen"]?.toLongOrNull())
                val network = checkNotNull(seen["network"])
                check(network.matches(Regex("[a-zA-Z0-9_-]{16}")))
                withTimeout(100_000) {
                    app.status.first { it.phase == Phase.CONNECTED || it.phase == Phase.FAILED }
                    check(app.status.value.phase == Phase.CONNECTED)
                    while (ready == 0L) delay(5)
                }
                val relative = visible - ready
                emit("start,${profile.protocol},$marker,$relative,${seen["privateInitial"]}")
                val arms = if (first == "fresh") listOf(true, false) else listOf(false, true)
                val apis = if (family) listOf("a", "aaaa", "aaaa", "a") else List(3) { api }
                var offset = if (early) 0 else 10_000 + maxOf(0, relative.toInt())
                val interval = if (early) 1800 else 5000
                for (cold in arms) {
                    val groups = if (cold) apis.map(::listOf) else listOf(apis)
                    for (group in groups) {
                        check(!changed && app.status.value.phase == Phase.CONNECTED)
                        val lead = if (early) 1000 else 2200
                        val remaining = ready + offset - SystemClock.elapsedRealtime() - lead
                        if (remaining > 0) delay(remaining)
                        val results =
                            withContext(Dispatchers.IO) {
                                probe(
                                    group.joinToString("-"),
                                    group.size,
                                    interval,
                                    ready,
                                    offset,
                                    network,
                                )
                            }
                        val process = checkNotNull(results["process"])
                        val unchanged = network == results["network"] && !changed
                        val unique = processes.add(process)
                        val mode =
                            results["mode"]?.takeIf {
                                it in setOf("opportunistic", "hostname", "off")
                            } ?: "unknown"
                        val arm = if (cold) "fresh" else "resident"
                        for (i in group.indices) {
                            val sample = checkNotNull(results["sample0$i"])
                            check(sample.matches(Regex("[a-zA-Z0-9_,-]{1,180}")))
                            emit("sample,$arm,$mode,$unique,$unchanged,$offset,$sample")
                            val fields = sample.split(',')
                            check(unchanged && unique && fields.getOrNull(9) == "true")
                            check(fields[0] == group[i])
                            val success =
                                when (fields[0]) {
                                    "https" -> fields[1] == "https_warp"
                                    "a",
                                    "aaaa" -> fields[1].matches(Regex("r0_n[1-9][0-9]*"))
                                    else -> fields[1].matches(Regex("n[1-9][0-9]*"))
                                }
                            check(success)
                            offset += interval
                        }
                    }
                }
                check(!changed && app.status.value.phase == Phase.CONNECTED)
            } finally {
                monitor.cancelAndJoin()
                WarpVpnService.disconnect(context)
                withTimeout(12_000) {
                    while (app.serviceRunning || app.status.value.phase != Phase.IDLE) delay(50)
                }
            }
        }
    }

    private fun emit(value: String) {
        runner.sendStatus(2, Bundle().apply { putString("warpedLab", value) })
    }

    private fun probe(
        api: String,
        count: Int = 1,
        spacing: Int = 5000,
        ready: Long = 0,
        offset: Int = 0,
        expected: String = "wait",
    ): Map<String, String> {
        val command =
            "am instrument -w -e opt warp-emulator -e run $run -e api $api -e count $count " +
                "-e spacing $spacing -e ready $ready -e offset $offset -e expected $expected " +
                "org.openwarpkit.warped.probe/.DnsCheck"
        val result = runner.uiAutomation.executeShellCommand(command)
        val reader = ParcelFileDescriptor.AutoCloseInputStream(result).bufferedReader()
        return reader.useLines { lines ->
            lines
                .filter { it.startsWith("INSTRUMENTATION_RESULT: ") }
                .map { it.substringAfter(": ") }
                .associate { it.substringBefore('=') to it.substringAfter('=') }
        }
    }
}
