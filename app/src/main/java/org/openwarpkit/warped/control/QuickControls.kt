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
import kotlinx.coroutines.launch
import org.openwarpkit.warped.MainActivity
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.vpn.WarpVpnService
import org.openwarpkit.warped.warped

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED || VpnService.prepare(context) != null)
            return
        val done = goAsync()
        context.warped.scope.launch {
            try {
                val current = context.warped.repository.read().settings
                if (current.onBoot || current.killSwitch) {
                    WarpVpnService.boot(context)
                }
            } catch (_: Exception) {
                context.warped.error.value = R.string.warped_load_failed
            } finally {
                done.finish()
            }
        }
    }
}

private val Context.active: Boolean
    get() = warped.status.value.phase in setOf(Phase.STARTING, Phase.CONNECTED, Phase.RECONNECTING)

private fun Context.openActivity() =
    Intent(this, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

private fun Context.toggle() {
    if (active) WarpVpnService.disconnect(this) else WarpVpnService.connect(this)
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
            if (
                VpnService.prepare(context) == null &&
                    context.warped.repository.data.value?.defaultProfile != null
            ) {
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
        views.setTextViewText(R.id.widget_label, context.getString(label))
        views.setOnClickPendingIntent(R.id.widget_button, click)
        manager.updateAppWidget(ids, views)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == TOGGLE) {
            if (VpnService.prepare(context) == null) context.toggle() else refresh(context)
        } else super.onReceive(context, intent)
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

class WarpTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        if (isLocked) unlockAndRun(::toggleOrOpen) else toggleOrOpen()
    }

    private fun toggleOrOpen() {
        if (
            VpnService.prepare(this) != null ||
                warped.repository.data.value?.profiles?.isEmpty() == true
        ) {
            TileServiceCompat.startActivityAndCollapse(
                this,
                PendingIntentActivityWrapper(
                    this,
                    4,
                    openActivity(),
                    PendingIntent.FLAG_UPDATE_CURRENT,
                    false,
                ),
            )
        } else toggle()
    }

    companion object {
        fun refresh(context: Context) {
            requestListeningState(context, ComponentName(context, WarpTile::class.java))
        }
    }
}
