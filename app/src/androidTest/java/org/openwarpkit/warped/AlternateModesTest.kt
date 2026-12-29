package org.openwarpkit.warped

import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wgtunnel.hevtunnel.TProxyService
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.engine.AetherEngine
import org.openwarpkit.warped.model.Carrier
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.ManualSettings
import org.openwarpkit.warped.model.Noise
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.vpn.WarpVpnService

@RunWith(AndroidJUnit4::class)
class AlternateModesTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val context = runner.targetContext
    private val probe = WarpProbe()

    private enum class Mode {
        H3,
        H2,
        WIREGUARD,
        GOOL,
        GOOL_CLASSIC,
        GOOL_CLASSIC_MANUAL,
        MIM,
        PSIPHON,
        TOR,
        PSIPHON_HANDSHAKE,
        PSIPHON_REGION,
    }

    @Test
    fun verifyWarpThroughSelectedMode() {
        assumeTrue(args.getString("warpedModes") == "warp-emulator")
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        check(context.packageName == "org.openwarpkit.warped.debug")
        check(AetherEngine.supportsManualNoise())
        val mode = Mode.valueOf(checkNotNull(args.getString("mode")))
        val cancelOnStart = args.getString("cancelOnStart") == "true"
        val app = context.warped
        runBlocking {
            val saved = app.repository.read()
            val original = saved.profiles.single()
            check(original == WarpProfile(id = original.id, name = "WARP"))
            check(saved.subscriptions.isEmpty() && saved.presets.isEmpty())
            check(
                !saved.settings.autoConnect && !saved.settings.onBoot && !saved.settings.killSwitch,
            )
            check(saved.settings.excludedApps.isEmpty())
            val folder = File(context.noBackupFilesDir, "identities").resolve(original.id)
            check(folder.resolve("identity-masque.toml").isFile)
            check(VpnService.prepare(context) == null)
            check(!app.serviceRunning && app.status.value.phase == Phase.IDLE)
            val candidate =
                when (mode) {
                    Mode.H3 -> original
                    Mode.H2 -> original.copy(protocol = Protocol.MASQUE_H2)
                    Mode.WIREGUARD -> original.copy(protocol = Protocol.WIREGUARD)
                    Mode.GOOL -> original.copy(protocol = Protocol.GOOL, nat64 = "off")
                    Mode.GOOL_CLASSIC -> original.copy(protocol = Protocol.GOOL_CLASSIC)
                    Mode.GOOL_CLASSIC_MANUAL ->
                        original.copy(
                            protocol = Protocol.GOOL_CLASSIC,
                            noise = Noise.MANUAL,
                            manual = ManualSettings(i3 = "<r 6>"),
                        )
                    Mode.MIM -> original.copy(protocol = Protocol.MIM)
                    Mode.PSIPHON ->
                        original.copy(protocol = Protocol.MASQUE_H2, carrier = Carrier.PSIPHON)
                    Mode.PSIPHON_REGION ->
                        original.copy(
                            protocol = Protocol.MASQUE_H2,
                            carrier = Carrier.PSIPHON,
                            region = "US",
                        )
                    Mode.TOR -> original.copy(protocol = Protocol.MASQUE_H2, carrier = Carrier.TOR)
                    Mode.PSIPHON_HANDSHAKE ->
                        original.copy(handshake = Handshake.PSIPHON, region = "US")
                }
            val prepared = saved.save(candidate)
            check(prepared.profiles.single() == candidate)
            val hasHelper =
                candidate.carrier != Carrier.DIRECT || candidate.handshake == Handshake.PSIPHON
            if (hasHelper) check(helpers().empty)
            check(!cancelOnStart || hasHelper)
            val started = SystemClock.elapsedRealtime()
            fun event(label: String) {
                val elapsed = SystemClock.elapsedRealtime() - started
                runner.sendStatus(
                    2,
                    Bundle().apply { putString("warpedMode", "${mode.name},$label,$elapsed") },
                )
            }
            try {
                app.repository.change {
                    check(it == saved)
                    prepared
                }
                event("start")
                WarpVpnService.connect(context, candidate.id)
                if (cancelOnStart) {
                    withTimeout(180_000) {
                        while (helpers().running == 0) {
                            check(app.status.value.phase !in setOf(Phase.CONNECTED, Phase.FAILED))
                            delay(250)
                        }
                    }
                    event("cancel")
                    return@runBlocking
                }
                val status =
                    withTimeout(385_000) {
                        app.status.first { it.phase == Phase.CONNECTED || it.phase == Phase.FAILED }
                    }
                event(status.phase.name)
                if (status.phase == Phase.FAILED) {
                    event(
                        when (app.error.value) {
                            R.string.warped_psiphon_failed -> "psiphon_failure"
                            R.string.warped_tor_failed -> "tor_failure"
                            R.string.warped_proxy_failed -> "proxy_failure"
                            R.string.warped_unsupported_server -> "unsupported_server"
                            else -> "general_failure"
                        },
                    )
                }
                check(status.phase == Phase.CONNECTED && status.id == candidate.id)
                check(TProxyService.TProxyIsRunning())
                val seen = withContext(Dispatchers.IO) { probe("wait") }
                val network = checkNotNull(seen["network"])
                val link =
                    withContext(Dispatchers.IO) {
                        probe("status", count = 2, spacing = 600, expected = network)
                    }
                val first = checkNotNull(link["sample00"]).split(',')
                val last = checkNotNull(link["sample01"]).split(',')
                check(first.getOrNull(9) == "true" && last.getOrNull(9) == "true")
                check(link["network"] == network)
                if (first[6] != last[6]) event("dns_changed_before_probe")
                val proof = withContext(Dispatchers.IO) { probe("https", expected = network) }
                val sample = checkNotNull(proof["sample00"]).split(',')
                val outcome =
                    sample.getOrNull(1)?.takeIf { it.matches(Regex("[a-zA-Z0-9_]{1,40}")) }
                        ?: "missing"
                event(outcome)
                if (proof["network"] != network) event("network_changed")
                if (sample.getOrNull(9) != "true") event("link_changed")
                check(
                    proof["network"] == network &&
                        sample.getOrNull(9) == "true" &&
                        outcome == "https_warp",
                )
                withTimeout(5000) {
                    app.status.first {
                        check(it.id == candidate.id && it.phase == Phase.CONNECTED)
                        it.downloaded > status.downloaded && it.uploaded > status.uploaded
                    }
                }
                event("traffic")
            } finally {
                try {
                    WarpVpnService.disconnect(context)
                    withTimeout(30_000) {
                        while (app.serviceRunning || app.status.value.phase != Phase.IDLE) delay(
                            100,
                        )
                        app.serviceLock.withLock {}
                    }
                    check(!TProxyService.TProxyIsRunning())
                    event("stopped")
                    if (hasHelper) {
                        val left = helpers()
                        if (left.running > 0) event("helper_exiting")
                        if (left.zombies > 0) event("awaiting_reap")
                        withTimeout(9000) {
                            while (!helpers().empty) delay(250)
                        }
                        event("helpers_stopped")
                    }
                } finally {
                    app.repository.change { if (it == prepared) saved else it }
                    check(app.repository.read() == saved)
                    event("restored")
                }
            }
        }
    }

    private data class Children(val running: Int, val zombies: Int, val torProcess: Boolean) {
        val empty: Boolean
            get() = running == 0 && zombies == 0 && !torProcess
    }

    private suspend fun helpers(): Children =
        withContext(Dispatchers.IO) {
            val uid = Process.myUid().toString()
            val descriptor =
                runner.uiAutomation.executeShellCommand("ps -A -o UID,PID,PPID,STAT,NAME")
            val input = ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader()
            val owned = input.useLines { lines ->
                lines
                    .map { it.trim().split(Regex("\\s+"), limit = 5) }
                    .filter { it.size == 5 && it[0] == uid }
                    .toList()
            }
            check(owned.any { it[1] == Process.myPid().toString() })
            val tools = owned.filter {
                it.last().substringAfterLast('/') in
                    setOf("liblyrebird.so", "libpsiphon.so", "libaether_cli.so")
            }
            val zombies = tools.count { it[3].startsWith("Z") }
            Children(
                tools.size - zombies,
                zombies,
                owned.any { it.last() == "${context.packageName}:tor" },
            )
        }
}
