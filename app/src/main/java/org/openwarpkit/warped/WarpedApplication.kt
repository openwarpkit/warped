package org.openwarpkit.warped

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import org.openwarpkit.warped.control.WarpTile
import org.openwarpkit.warped.control.WarpWidget
import org.openwarpkit.warped.model.ExitLocation
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.storage.WarpRepository

data class VpnStatus(
    val id: String? = null,
    val phase: Phase = Phase.IDLE,
    val uploaded: Long = 0,
    val downloaded: Long = 0,
    val exit: ExitLocation? = null,
)

class WarpedApplication : Application() {
    val repository by lazy { WarpRepository(this) }
    internal val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    internal val serviceLock = Mutex()
    private val current = MutableStateFlow(VpnStatus())
    val status = current.asStateFlow()
    val error = MutableStateFlow<Int?>(null)
    @Volatile internal var serviceRunning = false

    fun report(next: VpnStatus) {
        val before = current.value
        current.value = next
        if (before.phase != next.phase || before.id != next.id) {
            WarpTile.refresh(this)
            WarpWidget.refresh(this)
        }
    }
}

val Context.warped: WarpedApplication
    get() = applicationContext as WarpedApplication
