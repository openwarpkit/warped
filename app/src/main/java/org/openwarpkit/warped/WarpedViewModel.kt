package org.openwarpkit.warped

import android.app.Application
import android.content.pm.ApplicationInfo
import android.net.VpnService
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.openwarpkit.warped.control.SubscriptionRefresh
import org.openwarpkit.warped.control.WarpWidget
import org.openwarpkit.warped.engine.AetherEngine
import org.openwarpkit.warped.model.AppEntry
import org.openwarpkit.warped.model.ImportedSource
import org.openwarpkit.warped.model.ManualSettings
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.WarpCommands
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.WarpSettings
import org.openwarpkit.warped.model.WarpedState
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.vpn.WarpVpnService

internal sealed interface Approval {
    data class Connect(val id: String) : Approval

    data class Settings(val value: WarpSettings) : Approval
}

class WarpedViewModel(app: Application) : AndroidViewModel(app), WarpCommands {
    private val application = app.warped
    private val repo = application.repository
    private val ui = MutableStateFlow(WarpedState(busy = true))
    val state = ui.asStateFlow()
    internal var pending: Approval? = null
    private var requests = 0

    init {
        viewModelScope.launch {
            application.status.collect { status ->
                ui.update {
                    it.copy(
                        activeId = status.id,
                        phase = status.phase,
                        uploaded = status.uploaded,
                        downloaded = status.downloaded,
                    )
                }
            }
        }
        viewModelScope.launch {
            application.error.collect { error -> ui.update { it.copy(errorRes = error) } }
        }
        viewModelScope.launch { repo.data.filterNotNull().collect(::display) }
        operation(R.string.warped_load_failed) {
            val saved = repo.read()
            val supportsManual = withContext(Dispatchers.IO) { AetherEngine.supportsManualNoise() }
            ui.update { it.copy(manualAvailable = supportsManual) }
            display(saved)
            SubscriptionRefresh.schedule(application, saved.settings.refreshSubscriptions)
            if (
                (saved.settings.autoConnect || saved.settings.killSwitch) &&
                    !application.serviceRunning &&
                    VpnService.prepare(application) == null
            )
                WarpVpnService.apply(application)
        }
    }

    private fun display(data: WarpData) {
        ui.update {
            it.copy(
                profiles = data.profiles,
                subscriptions = data.subscriptions,
                settings = data.settings,
                presets = data.presets,
            )
        }
        WarpWidget.refresh(application)
    }

    private fun operation(message: Int = R.string.warped_save_failed, job: suspend () -> Unit) {
        clearError()
        requests++
        ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                job()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail(message)
            } finally {
                requests--
                ui.update { it.copy(busy = requests > 0) }
            }
        }
    }

    fun fail(message: Int) {
        application.error.value = message
    }

    fun denied() {
        pending = null
        fail(R.string.vpn_permission_required)
    }

    fun approved() {
        val action = pending
        pending = null
        when (action) {
            is Approval.Connect -> connect(action.id)
            is Approval.Settings -> saveSettings(action.value)
            null -> Unit
        }
    }

    override fun connect(id: String) {
        clearError()
        WarpVpnService.connect(application, id)
    }

    override fun disconnect() = WarpVpnService.disconnect(application)

    override fun saveProfile(profile: WarpProfile) = operation {
        if (
            repo.read().profiles.any {
                it.id != profile.id && it.name.equals(profile.name.trim(), true)
            }
        ) {
            fail(R.string.tunnel_name_taken)
        } else repo.change { it.save(profile) }
    }

    override fun deleteProfile(id: String) = operation {
        require(repo.read().profiles.any { it.id == id })
        repo.change { it.removeProfile(id) }
        withContext(Dispatchers.IO) {
            val root = application.noBackupFilesDir.resolve("identities").canonicalFile
            val directory = root.resolve(id).canonicalFile
            if (
                directory.parentFile == root && directory.exists() && !directory.deleteRecursively()
            ) {
                fail(R.string.warped_save_failed)
            }
        }
    }

    override fun saveSettings(settings: WarpSettings) = operation {
        val old = repo.read().settings
        repo.change { it.copy(settings = settings) }
        if (old.refreshSubscriptions != settings.refreshSubscriptions) {
            SubscriptionRefresh.schedule(application, settings.refreshSubscriptions)
        }
        if (
            application.status.value.phase in setOf(Phase.IDLE, Phase.FAILED) &&
                (settings.autoConnect != old.autoConnect ||
                    settings.killSwitch != old.killSwitch ||
                    settings.autoConnect &&
                        (settings.onWifi != old.onWifi || settings.onMobile != old.onMobile))
        )
            WarpVpnService.apply(application)
    }

    override fun savePreset(name: String, manual: ManualSettings) = operation {
        require(name.isNotBlank() && name.length <= 128 && manual.toNoise().isValid())
        repo.change { it.copy(presets = it.presets + (name.trim() to manual)) }
    }

    override fun deletePreset(name: String) = operation {
        repo.change { it.copy(presets = it.presets - name) }
    }

    override fun importSubscription(input: String) =
        operation(R.string.warped_add_subscription_failed) {
            val id = repo.add(input)
            display(repo.read())
            ui.update {
                it.copy(lastImported = ImportedSource(id, (it.lastImported?.serial ?: 0L) + 1))
            }
        }

    override fun refreshSubscription(id: String) =
        operation(R.string.warped_subscription_failed) { repo.refresh(id) }

    override fun deleteSubscription(id: String) = operation {
        repo.change { it.removeSource(id) }
    }

    override fun selectServer(subscriptionId: String, serverId: String) = operation {
        repo.change { data ->
            data.put(data.subscriptions.first { it.id == subscriptionId }.select(serverId))
        }
    }

    override fun clearError() {
        application.error.value = null
    }

    override fun loadApps() =
        operation(R.string.unknown_error) {
            val list =
                withContext(Dispatchers.IO) {
                    val manager = application.packageManager
                    @Suppress("DEPRECATION")
                    manager
                        .getInstalledApplications(0)
                        .asSequence()
                        .filter {
                            it.packageName != application.packageName &&
                                it.flags and ApplicationInfo.FLAG_INSTALLED != 0
                        }
                        .map { AppEntry(it.packageName, it.loadLabel(manager).toString()) }
                        .sortedBy { it.label.lowercase() }
                        .toList()
                }
            ui.update { it.copy(apps = list) }
        }
}
