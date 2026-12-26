package org.openwarpkit.warped

import android.Manifest
import android.app.Activity
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.edit
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.g00fy2.quickie.QRResult
import io.github.g00fy2.quickie.ScanQRCode
import org.openwarpkit.warped.model.WarpCommands
import org.openwarpkit.warped.model.WarpSettings
import org.openwarpkit.warped.model.WarpedActions
import org.openwarpkit.warped.ui.WarpedApp

class MainActivity : ComponentActivity() {
    private val model by viewModels<WarpedViewModel>()
    private val notifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private val consent =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == Activity.RESULT_OK && VpnService.prepare(this) == null)
                authorized()
            else model.denied()
        }
    private val scanner =
        registerForActivityResult(ScanQRCode()) { result ->
            when (result) {
                is QRResult.QRSuccess ->
                    result.content.rawValue?.let(model::importSubscription)
                        ?: model.fail(R.string.config_error)
                QRResult.QRMissingPermission -> model.fail(R.string.camera_permission_required)
                is QRResult.QRError -> model.fail(R.string.config_error)
                QRResult.QRUserCanceled -> Unit
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val actions =
            object : WarpedActions, WarpCommands by model {
                override fun connect(id: String) {
                    model.pending = Approval.Connect(id)
                    requestVpn()
                }

                override fun saveSettings(settings: WarpSettings) {
                    val old = model.state.value.settings
                    if (
                        (!old.killSwitch && settings.killSwitch) ||
                            (!old.autoConnect && settings.autoConnect) ||
                            (!old.onBoot && settings.onBoot)
                    ) {
                        model.pending = Approval.Settings(settings)
                        requestVpn()
                    } else model.saveSettings(settings)
                }

                override fun scanQr() = scanner.launch(null)
            }
        setContent { WarpedApp(model.state.collectAsStateWithLifecycle().value, actions) }
    }

    private fun requestVpn() {
        val request = VpnService.prepare(this)
        if (request == null) authorized() else consent.launch(request)
    }

    private fun authorized() {
        model.approved()
        if (
            Build.VERSION.SDK_INT >= 33 &&
                !getPreferences(MODE_PRIVATE).getBoolean("notified", false)
        ) {
            getPreferences(MODE_PRIVATE).edit { putBoolean("notified", true) }
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
