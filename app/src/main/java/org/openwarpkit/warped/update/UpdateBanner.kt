package org.openwarpkit.warped.update

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.openwarpkit.warped.BuildConfig
import org.openwarpkit.warped.R

internal data class UpdateState(
    val release: Release? = null,
    val progress: Float? = null,
    val apk: File? = null,
    val error: Int? = null,
    val autoInstall: Boolean = false,
)

@Suppress("DEPRECATION")
private fun Context.validateUpdate(file: File, release: Release) {
    val flags = PackageManager.GET_SIGNING_CERTIFICATES
    val apk = requireNotNull(packageManager.getPackageArchiveInfo(file.absolutePath, flags))
    val installed = packageManager.getPackageInfo(packageName, flags)
    require(apk.packageName == packageName && apk.longVersionCode > installed.longVersionCode)
    require(apk.versionName == release.version && apkVariant(file) == release.variant)
    val signers = requireNotNull(installed.signingInfo).apkContentsSigners.toSet()
    require(
        signers.isNotEmpty() &&
            signers == requireNotNull(apk.signingInfo).apkContentsSigners.toSet(),
    )
}

internal class UpdateModel(private val app: Application) : AndroidViewModel(app) {
    val state = MutableStateFlow(UpdateState())
    private var worker: Job? = null

    init {
        if (!BuildConfig.DEBUG)
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    val variant = apkVariant(File(app.applicationInfo.sourceDir))
                    val release = latestRelease(BuildConfig.VERSION_NAME, variant)
                    ensureActive()
                    if (release != null) state.value = UpdateState(release)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {}
            }
    }

    fun dismiss() {
        worker?.cancel()
        state.value = UpdateState()
    }

    fun download() {
        val release = state.value.release ?: return
        if (worker?.isActive == true) return
        state.value = UpdateState(release, progress = 0f)
        worker = viewModelScope.launch {
            try {
                val apk =
                    withContext(Dispatchers.IO) {
                        release.download(
                            app.cacheDir.resolve("updates"),
                            { app.validateUpdate(it, release) },
                        ) { fraction ->
                            state.update {
                                if (it.release == release) it.copy(progress = fraction) else it
                            }
                        }
                    }
                state.value = UpdateState(release, apk = apk, autoInstall = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                state.value = UpdateState(release, error = R.string.warped_download_failed)
            }
        }
    }

    fun install(open: (Intent) -> Unit) {
        val apk = state.value.apk ?: return
        state.update { it.copy(autoInstall = false, error = null) }
        if (!apk.isFile) {
            state.update { it.copy(apk = null, error = R.string.warped_download_failed) }
            return
        }
        try {
            val uri = FileProvider.getUriForFile(app, app.packageName + ".updates", apk)
            open(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
        } catch (_: Exception) {
            failed()
        }
    }

    fun failed() {
        state.update { it.copy(error = R.string.warped_install_failed, autoInstall = false) }
    }
}

@Composable
internal fun UpdateBanner() {
    if (BuildConfig.DEBUG) return
    val model = viewModel<UpdateModel>()
    val update by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val installer =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    val permissions =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (context.packageManager.canRequestPackageInstalls())
                model.install { installer.launch(it) }
            else model.failed()
        }
    val release = update.release ?: return
    fun install() {
        model.state.update { it.copy(autoInstall = false) }
        if (context.packageManager.canRequestPackageInstalls()) {
            model.install { installer.launch(it) }
        } else {
            try {
                permissions.launch(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        "package:${context.packageName}".toUri(),
                    ),
                )
            } catch (_: Exception) {
                model.failed()
            }
        }
    }
    LaunchedEffect(update.autoInstall, lifecycle) {
        if (update.autoInstall)
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                if (model.state.value.autoInstall) install()
            }
    }
    ElevatedCard(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.warped_update_available, release.version),
                    style = MaterialTheme.typography.titleSmall,
                )
                update.error?.let {
                    Text(
                        stringResource(it),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                update.progress?.let {
                    LinearProgressIndicator(
                        progress = { it },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                }
            }
            if (update.progress == null)
                TextButton(
                    onClick = {
                        if (update.apk == null) model.download() else install()
                    },
                ) {
                    Text(
                        stringResource(
                            if (update.apk == null) R.string.warped_download
                            else R.string.warped_install,
                        ),
                    )
                }
            IconButton(onClick = model::dismiss) {
                Icon(Icons.Outlined.Close, stringResource(R.string.warped_close))
            }
        }
    }
}
