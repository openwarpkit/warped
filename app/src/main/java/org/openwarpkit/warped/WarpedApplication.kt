package org.openwarpkit.warped

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import org.openwarpkit.warped.control.ConnectionLog
import org.openwarpkit.warped.control.SubscriptionRefresh
import org.openwarpkit.warped.control.SubscriptionSchedule
import org.openwarpkit.warped.control.WarpTile
import org.openwarpkit.warped.control.WarpWidget
import org.openwarpkit.warped.control.tileStatus
import org.openwarpkit.warped.model.ExitLocation
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.storage.NoticeDismissals
import org.openwarpkit.warped.storage.WarpRepository

data class VpnStatus(
    val id: String? = null,
    val phase: Phase = Phase.IDLE,
    val uploaded: Long = 0,
    val downloaded: Long = 0,
    val exit: ExitLocation? = null,
    val connectedSeconds: Long = 0,
)

internal inline fun MutableStateFlow<VpnStatus>.publish(
    next: VpnStatus,
    refreshTile: () -> Unit,
    refreshWidget: () -> Unit,
) {
    val before = getAndUpdate { next }
    if (before.tileStatus() != next.tileStatus()) refreshTile()
    if (before.phase != next.phase) refreshWidget()
}

open class WarpedApplication : Application() {
    val log = ConnectionLog()
    internal val dismissedNotices by lazy {
        NoticeDismissals(getSharedPreferences(NoticeDismissals.FILE, MODE_PRIVATE))
    }
    val repository by lazy { WarpRepository(this) }
    internal val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    internal val serviceLock = Mutex()
    private val subscriptions = SubscriptionSchedule { SubscriptionRefresh.schedule(this, it) }
    private val current = MutableStateFlow(VpnStatus())
    val status = current.asStateFlow()
    val error = MutableStateFlow<Int?>(null)
    @Volatile private var services = 0
    internal val serviceRunning
        get() = services > 0

    internal fun serviceStarted() {
        services++
    }

    internal fun serviceStopped() {
        services--
    }

    fun report(next: VpnStatus) {
        current.publish(next, { WarpTile.refresh(this) }, { WarpWidget.refresh(this) })
    }

    internal fun syncSubscriptions(failure: Int) {
        scope.launch {
            subscriptions.sync(
                enabled = { checkNotNull(repository.data.value).settings.refreshSubscriptions },
                onFailure = { error.compareAndSet(null, failure) },
            )
        }
    }
}

val Context.warped: WarpedApplication
    get() = applicationContext as WarpedApplication
