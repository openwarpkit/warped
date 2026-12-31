package org.openwarpkit.warped.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import org.openwarpkit.warped.MainActivity
import org.openwarpkit.warped.R
import org.openwarpkit.warped.VpnStatus
import org.openwarpkit.warped.control.WarpTile
import org.openwarpkit.warped.control.WarpWidget
import org.openwarpkit.warped.engine.engineFor
import org.openwarpkit.warped.engine.entryEngine
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.dnsAddresses
import org.openwarpkit.warped.warped

private const val CHANNEL = "warped.vpn"
private const val CONNECT = "org.openwarpkit.warped.CONNECT"
private const val DISCONNECT = "org.openwarpkit.warped.DISCONNECT"
private const val APPLY = "org.openwarpkit.warped.APPLY"
private const val RESTORE = "org.openwarpkit.warped.RESTORE"
private const val BOOT = "org.openwarpkit.warped.BOOT"
private const val ID = "profileId"

class WarpVpnService : VpnService() {
    private val controller by lazy { TunnelController(this) }

    override fun onCreate() {
        super.onCreate()
        controller.onCreate()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) =
        controller.onStartCommand(intent, flags, startId)

    override fun onRevoke() = controller.onRevoke()

    override fun onDestroy() {
        controller.onDestroy()
        super.onDestroy()
    }

    companion object {
        private fun intent(context: Context, action: String): Intent {
            val proxy = context.warped.repository.data.value?.settings?.proxyMode == true
            val type = if (proxy) WarpProxyService::class.java else WarpVpnService::class.java
            return Intent(context, type).setAction(action)
        }

        fun connect(context: Context, id: String? = null) =
            send(context, intent(context, CONNECT).putExtra(ID, id))

        fun disconnect(context: Context) = send(context, intent(context, DISCONNECT))

        fun apply(context: Context) = send(context, intent(context, APPLY))

        fun restore(context: Context) = send(context, intent(context, RESTORE))

        fun boot(context: Context) = send(context, intent(context, BOOT))

        private fun send(context: Context, intent: Intent) {
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: IllegalStateException) {
                context.warped.error.value = R.string.warped_failed
            } catch (_: SecurityException) {
                context.warped.error.value =
                    if (intent.component?.className == WarpProxyService::class.java.name)
                        R.string.warped_failed
                    else R.string.vpn_permission_required
            }
        }
    }
}

class WarpProxyService : Service() {
    private val controller by lazy { TunnelController(this) }

    override fun onBind(intent: Intent): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        controller.onCreate()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) =
        controller.onStartCommand(intent, flags, startId)

    override fun onDestroy() {
        controller.onDestroy()
        super.onDestroy()
    }
}

private class TunnelController(private val owner: Service) : ContextWrapper(owner) {
    private val vpn = owner as? VpnService
    private val notificationId = if (vpn == null) 222 else 221
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val requests = MutableStateFlow<VpnStart?>(null)
    private val notice = MutableStateFlow<Pair<String?, Int>?>(null)
    private val network = MutableStateFlow(Uplink(0, Transport.NONE))
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val lastStart by lazy {
        warped.getSharedPreferences(if (vpn == null) "proxy.start" else "vpn.start", MODE_PRIVATE)
    }
    private val boot by lazy {
        Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
    }
    private val uplinks = UplinkTracker()
    private val callback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(net: Network, caps: NetworkCapabilities) {
                network.value =
                    uplinks.update(
                        caps.uplink(net),
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                        Build.VERSION.SDK_INT >= 31,
                    )
            }

            override fun onBlockedStatusChanged(net: Network, blocked: Boolean) {
                uplinks.setBlocked(net.networkHandle, blocked)
            }

            override fun onLost(net: Network) {
                network.value = uplinks.remove(net.networkHandle)
            }
        }

    private val legacyDefault =
        object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(net: Network, caps: NetworkCapabilities) {
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) {
                    network.value = uplinks.prefer(net.networkHandle)
                }
            }
        }

    fun onCreate() {
        warped.serviceStarted()
        notifications.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                getString(R.string.tunnel_control),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        scope.launch {
            combine(notice, warped.repository.data) { message, data ->
                    message?.let { (id, label) ->
                        data?.profiles?.find { it.id == id }?.name to label
                    }
                }
                .distinctUntilChanged()
                .collect { message ->
                    if (message != null) {
                        notifications.notify(
                            notificationId,
                            notification(message.first, message.second),
                        )
                        WarpTile.refresh(this@TunnelController)
                    }
                }
        }
        val request =
            NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
        val handler = Handler(mainLooper)
        if (Build.VERSION.SDK_INT >= 31) {
            connectivity.registerBestMatchingNetworkCallback(request, callback, handler)
        } else {
            connectivity.registerNetworkCallback(request, callback, handler)
            connectivity.registerDefaultNetworkCallback(legacyDefault, handler)
        }
        scope.launch {
            warped.serviceLock.withLock {
                val bridge = vpn?.let(::TunBridge)
                try {
                    val repository = warped.repository
                    repository.read()
                    combine(
                            requests.filterNotNull(),
                            repository.data.filterNotNull(),
                            network,
                        ) { start, data, net ->
                            start.attempt to data.route(start.request, net)
                        }
                        .distinctUntilChangedBy { (attempt, route) ->
                            attempt to route.connectionKey()
                        }
                        .collectLatest { (number, route) ->
                            if ((route.proxyPort == null) != (vpn != null)) {
                                bridge?.close()
                                owner.stopSelf()
                            } else {
                                serve(bridge, route, number)
                            }
                        }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    failed(R.string.warped_load_failed)
                    owner.stopSelf()
                } finally {
                    bridge?.close()
                    if (warped.status.value.phase != Phase.FAILED) warped.report(VpnStatus())
                }
            }
        }
    }

    fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val current =
            network.value.id.takeIf { it != 0L } ?: connectivity.activeNetwork?.networkHandle ?: 0L
        val request =
            when (intent?.action) {
                CONNECT -> Request.Manual(intent.getStringExtra(ID), current)
                DISCONNECT -> {
                    warped.log.addForProfile("STOPPED", reportedProfile())
                    Request.Pause(current)
                }
                APPLY,
                RESTORE -> Request.Auto
                BOOT -> Request.Boot
                VpnService.SERVICE_INTERFACE ->
                    if (vpn != null) Request.Default else return ignoreStart(startId)
                else -> return ignoreStart(startId)
            }
        val previous =
            PreviousStart(
                lastStart.getInt("boot", -1),
                lastStart.getInt("id", 0),
                lastStart.getLong("network", -1L).takeUnless { it == -1L },
                lastStart.getBoolean("paused", false),
            )
        val command =
            previous.resolve(
                request,
                boot,
                startId,
                redelivery = flags and Service.START_FLAG_REDELIVERY != 0,
                restore = intent.action == RESTORE,
            ) ?: return ignoreStart(startId)
        if (vpn != null && VpnService.prepare(vpn) != null) {
            failed(R.string.vpn_permission_required)
            return ignoreStart(startId)
        }
        val next = requests.value.next(command, startId, warped.status.value.phase)
        if (next.attempt == startId) {
            notice.value = null
            owner.startForeground(
                notificationId,
                notification(null, R.string.tunnel_state_starting),
            )
            if (command is Request.Manual) {
                warped.report(VpnStatus(command.profileId, Phase.STARTING))
            }
        }
        lastStart.edit {
            putInt("boot", boot)
            putInt("id", startId)
            putBoolean("paused", command is Request.Pause)
            when (command) {
                is Request.Pause -> putLong("network", command.network)
                is Request.Manual -> putLong("network", command.network)
                else -> remove("network")
            }
        }
        requests.value = next
        return Service.START_REDELIVER_INTENT
    }

    private fun ignoreStart(startId: Int): Int {
        owner.stopSelfResult(startId)
        return Service.START_NOT_STICKY
    }

    private fun finishAttempt(number: Int) {
        val latest = requests.value ?: return
        if (latest.attempt == number) owner.stopSelfResult(latest.startId)
    }

    private suspend fun serve(bridge: TunBridge?, route: Route, number: Int) {
        val profile = route.profile
        try {
            currentCoroutineContext().ensureActive()
            if (profile == null) {
                if (route.blockOutside) {
                    checkNotNull(bridge)
                        .establish(
                            getString(R.string.app_name),
                            emptyList(),
                            route,
                        )
                } else bridge?.close()
                currentCoroutineContext().ensureActive()
                warped.report(VpnStatus())
                if (!route.blockOutside && !route.monitor) {
                    finishAttempt(number)
                } else {
                    val label =
                        if (route.blockOutside) R.string.lockdown else R.string.auto_tunnel_running
                    notice.value = null to label
                }
                return
            }
            warped.error.value = null
            bridge?.establish(profile.name, profile.dnsAddresses(), route)
            currentCoroutineContext().ensureActive()
            if (route.missingServer) throw TunnelFailure(R.string.warped_select_server)
            if (route.uplink.type == Transport.NONE) {
                delay(500)
                currentCoroutineContext().ensureActive()
                warped.log.addForProfile("NETWORK_MISSING", profile)
                warped.report(VpnStatus(profile.id, Phase.RECONNECTING))
                notice.value = profile.id to R.string.no_network
                return
            }
            var last: Phase? = null
            TunnelSession(
                    route,
                    bridge,
                    File(warped.noBackupFilesDir, "identities"),
                    applicationInfo.nativeLibraryDir,
                    engine = engineFor(profile.carrier),
                    lookup = { port -> lookupExit(port, route.localProxy) },
                    entryEngine = { slot -> entryEngine(slot) },
                    log = warped.log,
                    isWifiAccessBlocked = { uplinks.isBlocked(route.uplink) },
                    awaitWifiAccess = { uplinks.awaitAccess(route.uplink) },
                ) { status ->
                    warped.report(status)
                    if (status.phase != last) {
                        last = status.phase
                        val label =
                            when (status.phase) {
                                Phase.CONNECTED ->
                                    if (vpn == null) R.string.warped_socks_running
                                    else R.string.tunnel_state_connected
                                Phase.RECONNECTING -> R.string.warped_reconnecting
                                else -> R.string.tunnel_state_starting
                            }
                        notice.value = profile.id to label
                    }
                }
                .run()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val label =
                when (e) {
                    is EntryException -> {
                        warped.log.addForProfile("ENTRY_" + e.reason.name, profile)
                        e.reason.messageId()
                    }
                    is TunnelFailure -> e.stringId
                    else -> R.string.warped_failed
                }
            handleFailure(bridge, route, label, number)
        } catch (_: LinkageError) {
            handleFailure(bridge, route, R.string.warped_failed, number)
        }
    }

    private suspend fun handleFailure(bridge: TunBridge?, route: Route, label: Int, number: Int) {
        currentCoroutineContext().ensureActive()
        if (route.blockOutside) {
            try {
                checkNotNull(bridge).ensureBlocked()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {}
        } else bridge?.close()
        currentCoroutineContext().ensureActive()
        if (route.blockOutside) warped.log.addForProfile("BLOCKED", route.profile)
        failed(label, route.profile)
        if (route.blockOutside || route.monitor) {
            notice.value = route.profile?.id to label
        } else finishAttempt(number)
    }

    private fun reportedProfile(): WarpProfile? {
        val id = warped.status.value.id ?: return null
        return warped.repository.data.value?.profiles?.firstOrNull { it.id == id }
    }

    private fun failed(label: Int, profile: WarpProfile? = null) {
        warped.log.addForProfile(
            when (label) {
                R.string.warped_proxy_failed -> "PROXY_FAILED"
                R.string.warped_handshake_failed -> "HANDSHAKE_FAILED"
                R.string.warped_entry_handoff_failed -> "ENTRY_HANDOFF_FAILED"
                R.string.warped_handoff_failed -> "HANDOFF_FAILED"
                R.string.warped_select_server -> "SERVER_MISSING"
                R.string.warped_unsupported_server -> "UNSUPPORTED_SERVER"
                R.string.vpn_permission_required -> "VPN_PERMISSION"
                R.string.warped_load_failed -> "LOAD_FAILED"
                R.string.config_error -> "CONFIG_ERROR"
                R.string.warped_manual_unavailable -> "MANUAL_UNAVAILABLE"
                else -> "FAILED"
            },
            profile,
        )
        warped.error.value = label
        warped.report(VpnStatus(profile?.id, Phase.FAILED))
    }

    private fun notification(name: String?, label: Int): Notification {
        val content =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val builder =
            NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.warped_notification)
                .setColor(ContextCompat.getColor(this, R.color.warped_meteor))
                .setContentTitle(name ?: getString(R.string.app_name))
                .setContentText(getString(label))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setContentIntent(content)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (name != null) {
            val stop =
                PendingIntent.getService(
                    this,
                    1,
                    Intent(this, owner.javaClass).setAction(DISCONNECT),
                    PendingIntent.FLAG_IMMUTABLE,
                )
            builder.addAction(R.drawable.warped_notification, getString(R.string.stop), stop)
        }
        return builder.build()
    }

    fun onRevoke() {
        warped.log.addForProfile("REVOKED", reportedProfile())
        scope.cancel()
        lastStart.edit { clear() }
        warped.error.value = R.string.vpn_permission_required
        if (warped.status.value.phase == Phase.IDLE) WarpWidget.refresh(this)
        else warped.report(VpnStatus())
        owner.stopSelf()
    }

    fun onDestroy() {
        warped.serviceStopped()
        scope.cancel()
        connectivity.unregisterNetworkCallback(callback)
        if (Build.VERSION.SDK_INT < 31) connectivity.unregisterNetworkCallback(legacyDefault)
    }
}

private fun NetworkCapabilities.uplink(network: Network): Uplink =
    Uplink(
        network.networkHandle,
        when {
            hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Transport.WIFI
            hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Transport.MOBILE
            else -> Transport.OTHER
        },
    )
