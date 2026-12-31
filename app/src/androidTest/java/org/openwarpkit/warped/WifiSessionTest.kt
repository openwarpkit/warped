package org.openwarpkit.warped

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.BatteryManager
import android.os.Bundle
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wgtunnel.hevtunnel.TProxyService
import java.util.UUID
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import libXray.LibXray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.control.ConnectionCode
import org.openwarpkit.warped.model.ExitLocation
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.ManualSettings
import org.openwarpkit.warped.model.Noise
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.ProfileGenerator
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.SplitMode
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.WarpSettings
import org.openwarpkit.warped.model.dohUrl
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.storage.WarpRepository
import org.openwarpkit.warped.vpn.WarpVpnService

@RunWith(AndroidJUnit4::class)
class WifiSessionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val context = instrumentation.targetContext
    private val app = context.warped
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val probe = "org.openwarpkit.warped.probe"
    private val metrics = Bundle()
    @Volatile private var wifiBlocked = -1L
    @Volatile private var wifiBlocks = 0L

    private fun record(key: String, value: Long) {
        metrics.putLong("wifi_$key", value)
        instrumentation.addResults(metrics)
    }

    private fun wifi(): Network {
        val network = checkNotNull(cm.activeNetwork)
        val caps = checkNotNull(cm.getNetworkCapabilities(network))
        check(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
        check(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
        check(!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
        return network
    }

    private suspend fun awaitWifi(): Network =
        withTimeout(20_000) {
            while (cm.activeNetwork == null) delay(100)
            wifi()
        }

    private fun Map<String, Int>.hasDirectWifi(): Boolean =
        this["network"] == 1 && this["wifi"] == 1 && this["vpn"] == 0 && "failed" !in this

    private suspend fun requireWifiWithoutVpn() {
        check(cm.boundNetworkForProcess == null)
        val network = awaitWifi()
        check(probe(false).hasDirectWifi())
        check(wifi() == network)
    }

    private fun probe(traffic: Boolean): Map<String, Int> {
        val awaitAccess = args.getString("awaitAccess") == "true"
        val first = if (args.getString("first") == "aaaa") "aaaa" else "a"
        val start = SystemClock.elapsedRealtime()
        val command =
            "am instrument -w -r -e opt wifi-test -e ready $start -e awaitAccess $awaitAccess -e first $first -e probe $traffic $probe/.WifiCheck"
        val fd = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().useLines { lines ->
            lines
                .filter { it.startsWith("INSTRUMENTATION_RESULT: ") }
                .map { it.substringAfter(": ") }
                .mapNotNull { line ->
                    line.substringAfter('=').toIntOrNull()?.let { line.substringBefore('=') to it }
                }
                .toMap()
        }
    }

    private fun stopped(): Boolean {
        val result = LibXray.invoke("""{"apiVersion":3,"method":"getXrayState"}""")
        return !JSONObject(result).getJSONObject("data").getBoolean("running")
    }

    private suspend fun awaitConnected(timeoutMs: Long = 80_000): VpnStatus =
        withTimeout(timeoutMs) {
            app.status.first { it.phase == Phase.CONNECTED || it.phase == Phase.FAILED }
        }

    private var dnsMisses = 0

    private suspend fun verify(step: String, requireDoh: Boolean = false) {
        check(stopped() && TProxyService.TProxyIsRunning())
        val proof = probe(true)
        for ((key, value) in proof) {
            if (key != "network" && key != "wifi") record(step + "_" + key, value.toLong())
        }
        check(proof["vpn"] == 1 && proof["warp"] == 1 && proof["resolved"] == 1)
        if (requireDoh) {
            check(proof["dns"] == 1 && proof["virtualDns"] == 1 && proof["private"] == 0)
            check(proof["a"] == 1 && proof["aaaa"] == 1 && proof["stable"] == 1)
        }
        if (proof["a"] != 1 || proof["aaaa"] != 1) dnsMisses++
        val good =
            withTimeout(20_000) {
                app.status.first {
                    it.phase != Phase.CONNECTED ||
                        (it.exit != null && it.downloaded > 0 && it.uploaded > 0)
                }
            }
        check(good.phase == Phase.CONNECTED && good.exit is ExitLocation.Known)
        check(stopped())
    }

    private suspend fun interruptAndRecover(step: String = "after", exhausted: Boolean = false) =
        coroutineScope {
            val disrupted =
                async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(10_000) { app.status.first { it.phase != Phase.CONNECTED } }
                }
            val start = SystemClock.elapsedRealtime()
            check(TProxyService.TProxyStopService())
            val interruption = disrupted.await()
            record("interruption", interruption.phase.ordinal.toLong())
            check(interruption.exit == null)
            if (!exhausted) check(interruption.phase == Phase.RECONNECTING)
            else check(interruption.phase == Phase.FAILED)
            val waiting = probe(false)
            record("protected", (waiting["vpn"] ?: 0).toLong())
            record("pending", (waiting["pending"] ?: 0).toLong())
            check(waiting["vpn"] == 1 && waiting["pending"] == 1)
            if (exhausted) {
                delay(5000)
                check(
                    app.status.value.phase == Phase.FAILED &&
                        stopped() &&
                        !TProxyService.TProxyIsRunning(),
                )
                check(probe(false)["pending"] == 1)
                record("exhausted", 1)
                return@coroutineScope
            }
            val restored = awaitConnected()
            record(step + "Ms", SystemClock.elapsedRealtime() - start)
            check(restored.phase == Phase.CONNECTED)
            verify(step)
        }

    private data class PowerSample(
        val elapsed: Long,
        val awake: Long,
        val screenOff: Boolean,
        val doze: Boolean,
        val blocked: Long,
    )

    private fun interval(key: String, start: PowerSample, end: PowerSample) {
        record(key + "StartMs", start.elapsed)
        record(key + "StartAwakeMs", start.awake)
        record(key + "StartDoze", if (start.doze) 1 else 0)
        record(key + "StartBlocked", start.blocked)
        record(key + "EndMs", end.elapsed)
        record(key + "EndAwakeMs", end.awake)
        record(key + "EndDoze", if (end.doze) 1 else 0)
        record(key + "EndBlocked", end.blocked)
        record(key + "DurationMs", end.elapsed - start.elapsed)
        record(key + "AwakeDurationMs", end.awake - start.awake)
    }

    private suspend fun observe(seconds: Int) = coroutineScope {
        val start = SystemClock.elapsedRealtime()
        val uptime = SystemClock.uptimeMillis()
        val requireDoze = args.getString("requireDoze") == "true"
        val cpu = Process.getElapsedCpuTime()
        val battery = context.getSystemService(BatteryManager::class.java)
        val initialCharge = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        record("charging", if (battery.isCharging) 1 else 0)
        record("pssBeforeKb", Debug.getPss())
        val first = app.status.value
        val power = context.getSystemService(PowerManager::class.java)
        val changes = mutableListOf<PowerSample>()
        fun sample(): PowerSample =
            synchronized(changes) {
                val next =
                    PowerSample(
                        SystemClock.elapsedRealtime() - start,
                        SystemClock.uptimeMillis() - uptime,
                        !power.isInteractive,
                        power.isDeviceIdleMode,
                        wifiBlocked,
                    )
                val last = changes.lastOrNull()
                if (last == null || last.screenOff != next.screenOff || last.doze != next.doze)
                    changes.add(next)
                next
            }
        val receiver =
            object : android.content.BroadcastReceiver() {
                override fun onReceive(
                    context: android.content.Context,
                    intent: android.content.Intent,
                ) {
                    sample()
                }
            }
        val filter =
            android.content.IntentFilter(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED).apply {
                addAction(android.content.Intent.ACTION_SCREEN_OFF)
                addAction(android.content.Intent.ACTION_SCREEN_ON)
            }
        var gapOpened: PowerSample? = null
        var interruptions = 0L
        var totalGap = 0L
        var longestGap = 0L
        val observer =
            launch(start = CoroutineStart.UNDISPATCHED) {
                app.status
                    .map { it.id to it.phase }
                    .distinctUntilChanged()
                    .collect { (id, phase) ->
                        val now = sample()
                        val opened = gapOpened
                        if (phase == Phase.CONNECTED && id == first.id) {
                            if (opened != null) {
                                val gap = now.elapsed - opened.elapsed
                                totalGap += gap
                                longestGap = maxOf(longestGap, gap)
                                gapOpened = null
                                record("resumedMs", now.elapsed)
                                interval("gap$interruptions", opened, now)
                                record("gap${interruptions}Recovered", 1)
                            }
                        } else {
                            record("lastPhase", phase.ordinal.toLong())
                            if (opened == null) {
                                interruptions++
                                gapOpened = now
                                if (interruptions == 1L) {
                                    record("interruptedMs", now.elapsed)
                                    record("inDoze", if (now.doze) 1 else 0)
                                }
                            }
                            check(
                                id == first.id &&
                                    phase in setOf(Phase.STARTING, Phase.RECONNECTING),
                            )
                        }
                    }
            }
        var samples = 0L
        var stalled = 0L
        var sleepWhileOff = 0L
        var dozeMs = 0L
        androidx.core.content.ContextCompat.registerReceiver(
            context,
            receiver,
            filter,
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        try {
            sample()
            while (SystemClock.elapsedRealtime() - start < seconds * 1000L) {
                delay(5000)
                sample()
                if (app.status.value.phase == Phase.CONNECTED && !TProxyService.TProxyIsRunning())
                    stalled++
                samples++
            }
            check(awaitConnected().phase == Phase.CONNECTED)
        } finally {
            context.unregisterReceiver(receiver)
            withContext(NonCancellable) { observer.cancelAndJoin() }
            val timeline =
                synchronized(changes) {
                    val end = sample()
                    if (changes.last() !== end) changes.add(end)
                    changes.toList()
                }
            val end = timeline.last()
            val cpuMs = Process.getElapsedCpuTime() - cpu
            var offMs = 0L
            var dozeCount = 0L
            var dozeStart: PowerSample? = null
            for ((from, to) in timeline.zipWithNext()) {
                val duration = to.elapsed - from.elapsed
                if (from.screenOff) {
                    offMs += duration
                    sleepWhileOff += (duration - (to.awake - from.awake)).coerceAtLeast(0)
                }
                if (from.doze) {
                    if (dozeStart == null) dozeStart = from
                    if (from.screenOff) dozeMs += duration
                    if (!to.doze || to === end) {
                        dozeCount++
                        interval("doze$dozeCount", dozeStart, to)
                        dozeStart = null
                    }
                }
            }
            gapOpened?.let {
                val gap = end.elapsed - it.elapsed
                totalGap += gap
                longestGap = maxOf(longestGap, gap)
                interval("gap$interruptions", it, end)
                record("gap${interruptions}Recovered", 0)
            }
            record("durationMs", end.elapsed)
            record("awakeMs", end.awake)
            record("sleepMs", (end.elapsed - end.awake).coerceAtLeast(0))
            record("screenOffMs", offMs)
            record("sleepWhileOffMs", sleepWhileOff)
            record("requireDoze", if (requireDoze) 1 else 0)
            record("dozeMs", dozeMs)
            record("dozeCount", dozeCount)
            record("wifiBlocks", wifiBlocks)
            record("cpuMs", cpuMs)
            record("samples", samples)
            record("stalled", stalled)
            record("interruptions", interruptions)
            record("totalGapMs", totalGap)
            record("longestGapMs", longestGap)
            record("pssAfterKb", Debug.getPss())
            val charge = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
            if (charge > 0 && initialCharge > 0)
                record("chargeChangeUah", charge.toLong() - initialCharge)
        }
        verify("final")
        check(gapOpened == null && interruptions == 0L && stalled == 0L)
        check(sleepWhileOff >= 1000)
        if (requireDoze) check(dozeMs > 0)
    }

    private suspend fun interruptEmulatorWifi() = coroutineScope {
        WifiOnlyEmulator.requireTestDevice()
        val original = wifi()
        @Suppress("DEPRECATION")
        for (network in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(network) ?: continue
            if (
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            ) {
                check(network == original)
            }
        }
        val observed = kotlinx.coroutines.CompletableDeferred<Unit>()
        val lost = kotlinx.coroutines.CompletableDeferred<Unit>()
        val watcher =
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(net: Network, caps: NetworkCapabilities) {
                    if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        this@coroutineScope.cancel()
                    }
                    if (net == original) observed.complete(Unit)
                }

                override fun onLost(net: Network) {
                    if (net == original) lost.complete(Unit)
                }
            }
        val request =
            NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
        cm.registerNetworkCallback(request, watcher)
        try {
            withTimeout(5000) { observed.await() }
            check(wifi() == original && !lost.isCompleted)
            val start = SystemClock.elapsedRealtime()
            val restoring =
                try {
                    WifiOnlyEmulator.enableWifi(false)
                    withTimeout(20_000) {
                        lost.await()
                        while (cm.getNetworkCapabilities(original) != null) delay(100)
                        app.status.first { it.phase == Phase.RECONNECTING }
                    }
                    record("wifiLostMs", SystemClock.elapsedRealtime() - start)
                    check(cm.activeNetwork == null)
                    check(
                        app.status.value.exit == null &&
                            stopped() &&
                            !TProxyService.TProxyIsRunning(),
                    )
                    val pending = probe(false)
                    record("offlineProtected", (pending["vpn"] ?: 0).toLong())
                    record("offlineDns", (pending["pending"] ?: 0).toLong())
                    check(pending["vpn"] == 1 && pending["pending"] == 1)
                    WifiOnlyEmulator.requireOffline()
                    check(cm.activeNetwork == null && app.status.value.phase == Phase.RECONNECTING)
                    SystemClock.elapsedRealtime()
                } finally {
                    withContext(NonCancellable) {
                        WifiOnlyEmulator.enableWifi(true)
                        check(awaitWifi() != original)
                    }
                }
            record("wifiReturnedMs", SystemClock.elapsedRealtime() - restoring)
            check(awaitConnected().phase == Phase.CONNECTED)
            record("wifiRestoredMs", SystemClock.elapsedRealtime() - restoring)
            check(wifi() != original)
            verify("after")
        } finally {
            cm.unregisterNetworkCallback(watcher)
        }
    }

    private fun guardNetwork(network: Network, lost: () -> Unit) =
        object : ConnectivityManager.NetworkCallback() {
            override fun onBlockedStatusChanged(net: Network, blocked: Boolean) {
                if (net != network) return
                if (blocked && wifiBlocked != 1L) wifiBlocks++
                wifiBlocked = if (blocked) 1L else 0L
            }

            override fun onLost(net: Network) {
                if (net == network) lost()
            }
        }

    private suspend fun switchPolicy(settings: WarpSettings, expected: Phase = Phase.CONNECTED) =
        coroutineScope {
            val phase = app.status.value.phase
            val transition =
                async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(20_000) { app.status.first { it.phase != phase } }
                }
            app.repository.change { it.copy(settings = settings) }
            val first = transition.await()
            val result = awaitConnected()
            if (result.phase != expected) {
                record("initialPhase", phase.ordinal.toLong())
                record("nextPhase", first.phase.ordinal.toLong())
                record("expectedPhase", expected.ordinal.toLong())
                record("actualPhase", result.phase.ordinal.toLong())
                record("selectedVisible", (probe(false)["vpn"] ?: -1).toLong())
                record("missingError", if (app.error.value == R.string.warped_choose_app) 1 else 0)
                error("Unexpected session state")
            }
        }

    private suspend fun changeSplitModes(settings: WarpSettings) {
        WifiOnlyEmulator.requireTestDevice()
        switchPolicy(settings.copy(splitMode = SplitMode.OFF))
        verify("all")
        switchPolicy(settings.copy(splitMode = SplitMode.BYPASS, excludedApps = setOf(probe)))
        val bypass = probe(false)
        record("excludedVpn", (bypass["vpn"] ?: -1).toLong())
        record("excludedWifi", (bypass["wifi"] ?: -1).toLong())
        record("excludedMs", (bypass["networkMs"] ?: -1).toLong())
        check(bypass.hasDirectWifi())
        record("bypass", 1)
        switchPolicy(settings)
        verify("only")
        val absent = "$probe.absent"
        val missing =
            try {
                context.packageManager.getPackageUid(absent, 0)
                false
            } catch (_: PackageManager.NameNotFoundException) {
                true
            }
        check(missing)
        switchPolicy(settings.copy(includedApps = setOf(absent)), Phase.FAILED)
        val pending = probe(false)
        check(pending["vpn"] == 1 && pending["pending"] == 1)
        check(app.error.value == R.string.warped_choose_app)
        check(!TProxyService.TProxyIsRunning())
        record("missingBlocked", 1)
        switchPolicy(settings)
        verify("reselected")
    }

    private fun emulatorProfile(mode: String, entry: WarpProfile?): WarpProfile {
        val base =
            WarpProfile(
                id = UUID.nameUUIDFromBytes("warped-wifi-test".encodeToByteArray()).toString(),
                name = "WARP",
            )
        return when (mode) {
            "h2" -> base.copy(protocol = Protocol.MASQUE_H2)
            "wg" -> base.copy(protocol = Protocol.WIREGUARD, noise = Noise.OFF)
            "awg" -> base.copy(protocol = Protocol.WIREGUARD, noise = Noise.FIREWALL)
            "awg-manual" ->
                base.copy(
                    protocol = Protocol.WIREGUARD,
                    noise = Noise.MANUAL,
                    manual = ManualSettings(i1 = "<r 16>"),
                )
            "doh" -> base.copy(dns = "https://cloudflare-dns.com/dns-query")
            "doh2" -> base.copy(dns = "https://dns.quad9.net/dns-query")
            "entry" -> base.copy(entryProfileId = checkNotNull(entry).id)
            "h3",
            "wifi-loss",
            "split",
            "burst" -> base
            else -> error("Unexpected emulator session")
        }
    }

    private fun recordCodes() {
        val events = app.log.events.value
        val codes = events.map { it.code }
        val start = events.firstOrNull()?.timestamp?.toEpochMilli() ?: 0L
        events.forEachIndexed { index, event ->
            record("evt_${index}_${event.code.name}", event.timestamp.toEpochMilli() - start)
        }
        codes.lastOrNull()?.let { record("lastCode_${it.name}", 1) }
        for ((code, count) in codes.groupingBy { it }.eachCount()) {
            record("code_${code.name}", count.toLong())
        }
    }

    private fun checkFirstAttempts(count: Int) {
        val codes = app.log.events.value.map { it.code }
        val failures =
            setOf(
                ConnectionCode.RETRY_GATEWAY,
                ConnectionCode.CORE_MASQUE,
                ConnectionCode.HANDOFF_FAILED,
                ConnectionCode.HANDSHAKE_FAILED,
                ConnectionCode.GATEWAY_TIMEOUT,
            )
        check(codes.none { it in failures })
        for (event in
            listOf(
                ConnectionCode.CORE_START,
                ConnectionCode.HANDSHAKE,
                ConnectionCode.HANDSHAKE_DONE,
                ConnectionCode.CONNECTED,
            )) check(codes.count { it == event } == count)
        record("firstAttempts", count.toLong())
    }

    @Test
    fun wifiSession() {
        val mode = args.getString("warpedWifiSession")
        val virtual =
            mode in
                setOf(
                    "wifi-loss",
                    "burst",
                    "split",
                    "h3",
                    "h2",
                    "wg",
                    "awg",
                    "awg-manual",
                    "doh",
                    "doh2",
                    "entry",
                )
        assumeTrue(virtual || mode in setOf("warmup", "recovery", "idle", "cancel", "secondary"))
        val emulatorLoss = mode == "wifi-loss"
        if (virtual) WifiOnlyEmulator.requireTestDevice()
        val runner = instrumentation as WifiLabRunner
        check(context.packageName == "org.openwarpkit.warped.debug")
        check(context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        val pm = context.packageManager
        check(pm.checkSignatures(context.packageName, probe) == PackageManager.SIGNATURE_MATCH)
        @Suppress("DEPRECATION")
        check(pm.getApplicationInfo(probe, 0).flags and ApplicationInfo.FLAG_TEST_ONLY != 0)
        check(runner.isolated == app.noBackupFilesDir && runner.original != runner.isolated)
        check(!app.serviceRunning && VpnService.prepare(context) == null && stopped())
        val network = wifi()
        check(cm.boundNetworkForProcess == null)
        runBlocking(Dispatchers.IO) {
            val original = WarpRepository(runner.original).read()
            check(
                !original.settings.autoConnect &&
                    !original.settings.killSwitch &&
                    !original.settings.onBoot,
            )
            val entry =
                if (mode == "entry") {
                    WarpProfile(
                        id =
                            UUID.nameUUIDFromBytes("warped-wifi-entry".encodeToByteArray())
                                .toString(),
                        name = "MASQUE HTTP/3",
                        protocol = Protocol.MASQUE_H3,
                    )
                } else null
            val profile =
                when {
                    virtual -> emulatorProfile(checkNotNull(mode), entry)
                    mode == "secondary" -> {
                        val main = checkNotNull(original.defaultProfile)
                        val second = original.subscriptions.single { it.id != main.subscriptionId }
                        check(main.handshake == Handshake.SUBSCRIPTION && main.team.isBlank())
                        main.copy(
                            subscriptionId = second.id,
                            serverId = checkNotNull(second.selectedId),
                        )
                    }
                    else ->
                        checkNotNull(original.defaultProfile).let { source ->
                            if (args.getString("generatedPeer") == "true") {
                                source.copy(
                                    endpoint = ProfileGenerator.endpoint(Protocol.MASQUE_H3),
                                    generatedEndpoint = true,
                                )
                            } else source
                        }
                }
            record(
                "peerKind",
                when {
                    profile.endpoint.isBlank() -> 0L
                    profile.generatedEndpoint -> 1L
                    else -> 2L
                },
            )
            record("defaultDns", if (profile.dns.isBlank()) 1L else 0L)
            val sources =
                if (virtual) emptyList()
                else {
                    check(
                        profile.protocol == Protocol.MASQUE_H3 &&
                            profile.handshake == Handshake.SUBSCRIPTION,
                    )
                    val server = checkNotNull(original.server(profile))
                    val source = original.subscriptions.single { it.id == profile.subscriptionId }
                    listOf(
                        source.copy(url = null, servers = listOf(server), selectedId = server.id),
                    )
                }
            val settings =
                WarpSettings(
                    defaultId = profile.id,
                    splitMode = SplitMode.INCLUDE,
                    includedApps = setOf(probe),
                    killSwitch = true,
                )
            val temporary =
                WarpData(
                    profiles = listOfNotNull(profile, entry),
                    subscriptions = sources,
                    settings = settings,
                )
            check(app.repository.read() == WarpData())
            requireWifiWithoutVpn()
            val identity = if (virtual) runner.emulatorIdentity(profile) else null
            val entryIdentity = entry?.let { runner.emulatorIdentity(it, entry = true) }
            if (!emulatorLoss) check(cm.bindProcessToNetwork(network))
            try {
                if (identity != null) {
                    record("identityReused", if (identity.prepare()) 1 else 0)
                    if (entryIdentity != null) {
                        record("entryIdentityReused", if (entryIdentity.prepare()) 1 else 0)
                    }
                } else runner.copyIdentity(profile.id)
                app.repository.change { temporary }
                check(WarpRepository(runner.original).read() == original)
                coroutineScope {
                    val guard = guardNetwork(network) { cancel("Wi-Fi disconnected") }
                    if (!emulatorLoss) {
                        val request =
                            NetworkRequest.Builder()
                                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                                .build()
                        cm.registerNetworkCallback(request, guard)
                    }
                    try {
                        check(wifi() == network)
                        val start = SystemClock.elapsedRealtime()
                        WarpVpnService.connect(context, profile.id)
                        val initial = awaitConnected(if (entry == null) 80_000 else 160_000)
                        record("firstMs", SystemClock.elapsedRealtime() - start)
                        check(initial.phase == Phase.CONNECTED && initial.id == profile.id)
                        verify("before", requireDoh = virtual && profile.dohUrl() != null)
                        if (entry != null) {
                            val codes = app.log.events.value.map { it.code }
                            check(
                                ConnectionCode.ENTRY_READY in codes &&
                                    ConnectionCode.ENTRY_RELEASED !in codes,
                            )
                            record("entryReady", 1)
                        }
                        val cycles =
                            if (mode == "recovery") {
                                (args.getString("recoveries")?.toIntOrNull() ?: 1).coerceIn(1, 3)
                            } else 0
                        when (mode) {
                            "wifi-loss" -> interruptEmulatorWifi()
                            "split" -> changeSplitModes(settings)
                            "burst" -> {
                                for (i in 1..3) interruptAndRecover("restart$i")
                                interruptAndRecover(exhausted = true)
                            }
                            "recovery" ->
                                repeat(cycles) { n ->
                                    interruptAndRecover(if (n == 0) "after" else "after${n+1}")
                                }
                            "idle" ->
                                observe(
                                    (args.getString("seconds")?.toIntOrNull() ?: 900).coerceIn(
                                        30,
                                        3600,
                                    ),
                                )
                            "cancel" -> {
                                check(TProxyService.TProxyStopService())
                                val interrupted =
                                    withTimeout(10_000) {
                                        app.status.first { it.phase != Phase.CONNECTED }
                                    }
                                check(interrupted.phase == Phase.RECONNECTING)
                            }
                        }
                        WarpVpnService.disconnect(context)
                        withTimeout(12_000) { app.status.first { it.phase == Phase.IDLE } }
                        if (mode == "cancel") delay(3000)
                        val blocked = probe(false)
                        check(blocked["pending"] == 1 && blocked["vpn"] == 1)
                        check(
                            stopped() &&
                                !TProxyService.TProxyIsRunning() &&
                                app.status.value == VpnStatus(),
                        )
                        record("lockdown", 1)
                        record("dnsMisses", dnsMisses.toLong())
                        check(dnsMisses == 0)
                        if (args.getString("verifyFirst") == "true") checkFirstAttempts(cycles + 1)
                    } finally {
                        if (!emulatorLoss) cm.unregisterNetworkCallback(guard)
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    recordCodes()
                    try {
                        if (app.serviceRunning && app.status.value.phase != Phase.IDLE) {
                            WarpVpnService.disconnect(context)
                            withTimeout(15_000) { app.status.first { it.phase == Phase.IDLE } }
                        }
                    } finally {
                        try {
                            app.repository.change { WarpData() }
                            withTimeout(15_000) {
                                while (app.serviceRunning) delay(100)
                                if (identity != null)
                                    app.serviceLock.withLock {
                                        record("identityRetained", if (identity.retain()) 1 else 0)
                                        if (entryIdentity != null) {
                                            record(
                                                "entryIdentityRetained",
                                                if (entryIdentity.retain()) 1 else 0,
                                            )
                                        }
                                    }
                            }
                        } finally {
                            try {
                                if (!emulatorLoss) check(cm.bindProcessToNetwork(null))
                            } finally {
                                (app as WifiLabApplication).releaseStorage()
                            }
                        }
                    }
                    check(stopped() && !TProxyService.TProxyIsRunning())
                    check(WarpRepository(runner.original).read() == original)
                    requireWifiWithoutVpn()
                    record("restored", 1)
                }
            }
        }
    }
}
