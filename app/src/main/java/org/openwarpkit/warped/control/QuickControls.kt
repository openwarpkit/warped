package org.openwarpkit.warped.control

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.openwarpkit.warped.MainActivity
import org.openwarpkit.warped.R
import org.openwarpkit.warped.VpnStatus
import org.openwarpkit.warped.model.ExitLocation
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.ui.isRunning
import org.openwarpkit.warped.vpn.WarpVpnService
import org.openwarpkit.warped.warped

internal fun Context.hasVpnConsent(): Boolean =
    try {
        VpnService.prepare(this) == null
    } catch (_: SecurityException) {
        false
    }

private fun Context.hasTunnelAccess(): Boolean =
    warped.repository.data.value?.settings?.proxyMode == true || hasVpnConsent()

internal sealed interface QuickAction {
    data object Open : QuickAction

    data class Connect(val profileId: String) : QuickAction

    data object Disconnect : QuickAction
}

private fun WarpData.quickConnectId(): String? {
    val profile = defaultProfile ?: return null
    if (profile.handshake == Handshake.SUBSCRIPTION && server(profile) == null) return null
    return profile.id
}

internal fun quickAction(authorized: Boolean, phase: Phase, data: WarpData?): QuickAction {
    if (!authorized) return QuickAction.Open
    if (phase.isRunning) return QuickAction.Disconnect
    val id = data?.quickConnectId() ?: return QuickAction.Open
    return QuickAction.Connect(id)
}

internal class WidgetUpdates {
    private var canConnect: Boolean? = null

    fun changed(data: WarpData, phase: Phase): Boolean {
        val previous = canConnect
        canConnect = data.quickConnectId() != null
        return previous == null || (!phase.isRunning && previous != canConnect)
    }
}

private suspend fun Context.readControls(): WarpData? =
    try {
        warped.repository.read()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        warped.error.value = R.string.warped_load_failed
        null
    }

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val done = goAsync()
        context.warped.scope.launch {
            try {
                val current = context.readControls()?.settings ?: return@launch
                if ((current.onBoot || current.killSwitch) && context.hasTunnelAccess()) {
                    WarpVpnService.boot(context)
                }
            } finally {
                done.finish()
            }
        }
    }
}

private val Context.active: Boolean
    get() = warped.status.value.phase.isRunning

private fun Context.openActivity() =
    Intent(this, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

private fun Context.action() =
    quickAction(hasTunnelAccess(), warped.status.value.phase, warped.repository.data.value)

private suspend fun Context.toggleOrOpen(open: () -> Unit) {
    if (!active && warped.repository.data.value == null) readControls()
    when (val target = action()) {
        QuickAction.Open -> open()
        is QuickAction.Connect -> WarpVpnService.connect(this, target.profileId)
        QuickAction.Disconnect -> WarpVpnService.disconnect(this)
    }
}

class WarpWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val label =
            when (context.warped.status.value.phase) {
                Phase.CONNECTED -> R.string.tunnel_state_connected
                Phase.RECONNECTING -> R.string.warped_reconnecting
                Phase.FAILED -> R.string.warped_failed
                Phase.STARTING -> R.string.tunnel_state_starting
                Phase.IDLE -> R.string.app_name
            }
        val click =
            if (context.action() != QuickAction.Open) {
                val toggle = Intent(context, WarpWidget::class.java).setAction(TOGGLE)
                PendingIntent.getBroadcast(context, 2, toggle, PendingIntent.FLAG_IMMUTABLE)
            } else
                PendingIntent.getActivity(
                    context,
                    3,
                    context.openActivity(),
                    PendingIntent.FLAG_IMMUTABLE,
                )
        val views = RemoteViews(context.packageName, R.layout.warp_widget)
        views.setInt(R.id.widget_icon, "setColorFilter", context.getColor(R.color.warped_meteor))
        views.setTextViewText(R.id.widget_label, context.getString(label))
        views.setOnClickPendingIntent(R.id.widget_button, click)
        manager.updateAppWidget(ids, views)
    }

    override fun onReceive(context: Context, intent: Intent) {
        val toggle = intent.action == TOGGLE
        val coldUpdate =
            intent.action == AppWidgetManager.ACTION_APPWIDGET_UPDATE &&
                context.warped.repository.data.value == null
        if (!toggle && !coldUpdate) {
            super.onReceive(context, intent)
            return
        }
        val done = goAsync()
        context.warped.scope.launch {
            try {
                if (toggle) context.toggleOrOpen { refresh(context) }
                else {
                    context.readControls()
                    refresh(context)
                }
            } finally {
                done?.finish()
            }
        }
    }

    companion object {
        private const val TOGGLE = "org.openwarpkit.warped.WIDGET_TOGGLE"

        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, WarpWidget::class.java))
            if (ids.isNotEmpty()) WarpWidget().onUpdate(context, manager, ids)
        }
    }
}

internal data class TileLabel(val name: String, val subtitle: String? = null)

internal data class TileStatus(
    val phase: Phase,
    val profileId: String?,
    val country: String?,
    val colo: String?,
) {
    fun label(data: WarpData?): TileLabel? {
        val name = data?.profiles?.find { it.id == profileId }?.name ?: return null
        val flag =
            country
                ?.takeIf { code -> code.length == 2 && code.all { it in 'A'..'Z' } }
                ?.let { code ->
                    buildString { code.forEach { appendCodePoint(0x1f1e6 + (it - 'A')) } }
                }
        val details = listOfNotNull(flag, colo?.takeIf { it.isNotBlank() }).joinToString(" · ")
        return TileLabel(name, details.ifEmpty { null })
    }
}

internal fun VpnStatus.tileStatus(): TileStatus {
    val location = if (phase == Phase.CONNECTED) exit as? ExitLocation.Known else null
    return TileStatus(phase, id.takeIf { phase.isRunning }, location?.country, location?.colo)
}

class WarpTile : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var click: Job? = null

    private var listening: Job? = null

    override fun onTileAdded() {
        super.onTileAdded()
        refresh(this)
    }

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = scope.launch {
            val statuses = warped.status.map { it.tileStatus() }.distinctUntilChanged()
            combine(statuses, warped.repository.data) { status, data ->
                    status.phase to status.label(data)
                }
                .distinctUntilChanged()
                .collect { (phase, text) -> render(phase, text) }
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
        super.onStopListening()
    }

    private fun render(phase: Phase, profileLabel: TileLabel?) {
        val enabled = phase.isRunning && hasTunnelAccess()
        val profile = profileLabel?.takeIf { enabled }
        qsTile?.apply {
            state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            label = profile?.name ?: getString(R.string.app_name)
            subtitle = profile?.subtitle
            contentDescription = listOfNotNull(label, subtitle).joinToString("\n")
            updateTile()
        }
    }

    override fun onClick() {
        if (isLocked) unlockAndRun(::toggleTile) else toggleTile()
    }

    private fun toggleTile() {
        if (click?.isActive == true) return
        click = scope.launch {
            toggleOrOpen {
                TileServiceCompat.startActivityAndCollapse(
                    this@WarpTile,
                    PendingIntentActivityWrapper(
                        this@WarpTile,
                        4,
                        openActivity(),
                        PendingIntent.FLAG_UPDATE_CURRENT,
                        false,
                    ),
                )
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        fun refresh(context: Context) {
            try {
                requestListeningState(context, ComponentName(context, WarpTile::class.java))
            } catch (_: SecurityException) {}
        }
    }
}
