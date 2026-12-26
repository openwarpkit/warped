package org.openwarpkit.warped.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import org.openwarpkit.warped.MainActivity
import org.openwarpkit.warped.R
import org.openwarpkit.warped.VpnStatus
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.dnsAddresses
import org.openwarpkit.warped.subscription.SubscriptionException
import org.openwarpkit.warped.warped

class WarpVpnService : VpnService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val requests = MutableStateFlow<Pair<Int, Request>?>(null)
    private val network = MutableStateFlow(Uplink(0, Transport.NONE))
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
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

    override fun onCreate() {
        super.onCreate()
        warped.serviceRunning = true
        notifications.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                getString(R.string.tunnel_control),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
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
                val bridge = TunBridge(this@WarpVpnService)
                try {
                    val repository = warped.repository
                    repository.read()
                    combine(
                            requests.filterNotNull(),
                            repository.data.filterNotNull(),
                            network,
                        ) { (number, request), data, net ->
                            number to data.route(request, net)
                        }
                        .distinctUntilChanged()
                        .collectLatest { (number, route) -> serve(bridge, route, number) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed(R.string.warped_load_failed)
                    stopSelf()
                } finally {
                    bridge.close()
                    if (warped.status.value.phase != Phase.FAILED) warped.report(VpnStatus())
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (prepare(this) != null) {
            failed(R.string.vpn_permission_required)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION, notification(null, R.string.tunnel_state_starting))
        val current =
            network.value.id.takeIf { it != 0L } ?: connectivity.activeNetwork?.networkHandle ?: 0L
        val command =
            when (intent?.action) {
                CONNECT ->
                    intent.getStringExtra(ID)?.let { Request.Manual(it, current) }
                        ?: Request.Default
                DISCONNECT -> Request.Pause(current)
                APPLY -> Request.Auto
                BOOT -> Request.Boot
                else -> Request.Default
            }
        requests.value = startId to command
        return START_REDELIVER_INTENT
    }

    private suspend fun serve(bridge: TunBridge, route: Route, number: Int) {
        val profile = route.profile
        try {
            if (profile == null) {
                if (route.blockOutside) {
                    bridge.establish(
                        getString(R.string.app_name),
                        listOf("1.1.1.1"),
                        route.excludedApps,
                    )
                } else bridge.close()
                warped.report(VpnStatus())
                if (!route.blockOutside && !route.monitor) {
                    stopSelfResult(number)
                } else {
                    val label =
                        if (route.blockOutside) R.string.lockdown else R.string.auto_tunnel_running
                    notifications.notify(NOTIFICATION, notification(null, label))
                }
                return
            }
            warped.error.value = null
            bridge.establish(profile.name, profile.dnsAddresses(), route.excludedApps)
            if (route.uplink.type == Transport.NONE) {
                warped.report(VpnStatus(profile.id, Phase.RECONNECTING))
                notifications.notify(NOTIFICATION, notification(profile.name, R.string.no_network))
                return
            }
            var last: Phase? = null
            TunnelSession(
                    route,
                    bridge,
                    File(noBackupFilesDir, "identities"),
                    applicationInfo.nativeLibraryDir,
                ) { status ->
                    warped.report(status)
                    if (status.phase != last) {
                        last = status.phase
                        val label =
                            when (status.phase) {
                                Phase.CONNECTED -> R.string.tunnel_state_connected
                                Phase.RECONNECTING -> R.string.warped_reconnecting
                                else -> R.string.tunnel_state_starting
                            }
                        notifications.notify(NOTIFICATION, notification(profile.name, label))
                    }
                }
                .run()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val label =
                when (e) {
                    is TunnelFailure -> e.stringId
                    is SubscriptionException -> R.string.warped_proxy_failed
                    else -> R.string.warped_failed
                }
            handleFailure(bridge, route, label, number)
        } catch (_: LinkageError) {
            handleFailure(bridge, route, R.string.warped_failed, number)
        }
    }

    private fun handleFailure(bridge: TunBridge, route: Route, label: Int, number: Int) {
        if (!route.blockOutside) bridge.close()
        failed(label, route.profile?.id)
        if (route.blockOutside || route.monitor) {
            notifications.notify(NOTIFICATION, notification(route.profile?.name, label))
        } else stopSelfResult(number)
    }

    private fun failed(label: Int, id: String? = null) {
        warped.error.value = label
        warped.report(VpnStatus(id, Phase.FAILED))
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
                    intent(this, DISCONNECT),
                    PendingIntent.FLAG_IMMUTABLE,
                )
            builder.addAction(R.drawable.warped_notification, getString(R.string.stop), stop)
        }
        return builder.build()
    }

    override fun onRevoke() {
        scope.cancel()
        stopSelf()
    }

    override fun onDestroy() {
        warped.serviceRunning = false
        scope.cancel()
        connectivity.unregisterNetworkCallback(callback)
        if (Build.VERSION.SDK_INT < 31) connectivity.unregisterNetworkCallback(legacyDefault)
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION = 221
        private const val CHANNEL = "warped.vpn"
        private const val CONNECT = "org.openwarpkit.warped.CONNECT"
        private const val DISCONNECT = "org.openwarpkit.warped.DISCONNECT"
        private const val APPLY = "org.openwarpkit.warped.APPLY"
        private const val BOOT = "org.openwarpkit.warped.BOOT"
        private const val ID = "profileId"

        private fun intent(context: Context, action: String) =
            Intent(context, WarpVpnService::class.java).setAction(action)

        fun connect(context: Context, id: String? = null) =
            send(context, intent(context, CONNECT).putExtra(ID, id))

        fun disconnect(context: Context) = send(context, intent(context, DISCONNECT))

        fun apply(context: Context) = send(context, intent(context, APPLY))

        fun boot(context: Context) = send(context, intent(context, BOOT))

        private fun send(context: Context, intent: Intent) {
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: IllegalStateException) {
                context.warped.error.value = R.string.warped_failed
            } catch (_: SecurityException) {
                context.warped.error.value = R.string.vpn_permission_required
            }
        }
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
