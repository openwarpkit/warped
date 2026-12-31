package org.openwarpkit.warped

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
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
import org.openwarpkit.warped.control.hasVpnConsent
import org.openwarpkit.warped.model.WarpCommands
import org.openwarpkit.warped.model.WarpSettings
import org.openwarpkit.warped.model.WarpedActions
import org.openwarpkit.warped.ui.WarpedApp
import org.openwarpkit.warped.ui.WarpedNavigation

class MainActivity : ComponentActivity() {
    private val model by viewModels<WarpedViewModel>()
    private val navigation by viewModels<WarpedNavigation>()
    private val notifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private val consent =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == Activity.RESULT_OK && hasVpnConsent()) authorized()
            else model.denied()
        }
    private val camera =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted && navigation.acceptsScan()) openScanner()
            else if (navigation.finishScan() != null)
                model.fail(R.string.camera_permission_required)
        }
    private val scanner =
        registerForActivityResult(ScanQRCode()) { result ->
            val draft = navigation.finishScan() ?: return@registerForActivityResult
            when (result) {
                is QRResult.QRSuccess -> {
                    val input = result.content.rawValue
                    if (input.isNullOrBlank()) model.fail(R.string.config_error)
                    else {
                        draft.begin(model.state.value.lastImported)
                        model.importSubscription(input)
                    }
                }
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
                    requestVpn(Approval.Connect(id))
                }

                override fun saveSettings(settings: WarpSettings) {
                    val request = Approval.Settings(model.state.value.settings, settings)
                    if (request.required) requestVpn(request) else model.saveSettings(settings)
                }

                override fun scanQr() {
                    if (model.state.value.busy || !navigation.startScan()) return
                    model.clearError()
                    if (
                        checkSelfPermission(Manifest.permission.CAMERA) ==
                            PackageManager.PERMISSION_GRANTED
                    )
                        openScanner()
                    else
                        launchSafely(::cameraUnavailable) {
                            camera.launch(Manifest.permission.CAMERA)
                        }
                }
            }
        setContent { WarpedApp(model.state.collectAsStateWithLifecycle().value, actions) }
    }

    private fun openScanner() = launchSafely(::cameraUnavailable) { scanner.launch(null) }

    private fun cameraUnavailable() {
        if (navigation.finishScan() != null) model.fail(R.string.camera_permission_required)
    }

    private inline fun launchSafely(onFailure: () -> Unit, launch: () -> Unit) {
        try {
            launch()
        } catch (_: SecurityException) {
            onFailure()
        } catch (_: ActivityNotFoundException) {
            onFailure()
        }
    }

    private fun requestVpn(action: Approval) {
        if (!model.beginApproval(action)) return
        launchSafely(model::denied) {
            val request =
                if (action is Approval.Connect && model.state.value.settings.proxyMode) null
                else VpnService.prepare(this)
            if (request == null) authorized() else consent.launch(request)
        }
    }

    private fun authorized() {
        if (!model.approved()) return
        if (
            Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED &&
                !getPreferences(MODE_PRIVATE).getBoolean("notified", false)
        ) {
            launchSafely({ model.fail(R.string.unknown_error) }) {
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                getPreferences(MODE_PRIVATE).edit { putBoolean("notified", true) }
            }
        }
    }
}
