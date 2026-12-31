package org.openwarpkit.warped

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.openwarpkit.warped.control.WarpWidget
import org.openwarpkit.warped.control.WidgetUpdates
import org.openwarpkit.warped.control.hasVpnConsent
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
import org.openwarpkit.warped.storage.WarpRepository
import org.openwarpkit.warped.ui.control
import org.openwarpkit.warped.ui.isRunning
import org.openwarpkit.warped.update.startPresetUpdates
import org.openwarpkit.warped.vpn.EntryException
import org.openwarpkit.warped.vpn.WarpVpnService
import org.openwarpkit.warped.vpn.messageId

internal sealed interface Approval {
    data class Connect(val id: String) : Approval

    data class Settings(val previous: WarpSettings, val value: WarpSettings) : Approval {
        val required: Boolean
            get() =
                !value.proxyMode &&
                    ((!previous.killSwitch && value.killSwitch) ||
                        (!previous.autoConnect && value.autoConnect) ||
                        (!previous.onBoot && value.onBoot) ||
                        (previous.proxyMode && (value.autoConnect || value.onBoot)))

        fun applyTo(current: WarpSettings): WarpSettings =
            current.copy(
                proxyMode =
                    if (previous.proxyMode != value.proxyMode) value.proxyMode
                    else current.proxyMode,
                killSwitch =
                    if (previous.killSwitch != value.killSwitch) value.killSwitch
                    else current.killSwitch,
                autoConnect =
                    if (previous.autoConnect != value.autoConnect) value.autoConnect
                    else current.autoConnect,
                onBoot = if (previous.onBoot != value.onBoot) value.onBoot else current.onBoot,
            )
    }
}

internal class PendingApproval {
    private var action: Approval? = null

    fun begin(next: Approval, state: WarpedState): Boolean {
        if (action != null || state.busy) return false
        when (next) {
            is Approval.Connect -> {
                val control =
                    state.profiles.find { it.id == next.id }?.control(state) ?: return false
                if (control.checked || !control.enabled) return false
            }
            is Approval.Settings ->
                if (!next.required || next.previous != state.settings) return false
        }
        action = next
        return true
    }

    fun take(): Approval? = action.also { action = null }
}

internal class VpnStartup {
    private val cold = AtomicBoolean(true)

    fun restore(
        settings: WarpSettings,
        running: Boolean,
        error: MutableStateFlow<Int?>,
        hasConsent: () -> Boolean,
        applySettings: () -> Unit,
    ) {
        val first = cold.getAndSet(false)
        val monitor = settings.autoConnect || settings.killSwitch
        if (!monitor && !settings.onBoot) return
        if (!settings.proxyMode && !hasConsent()) {
            if (first) error.compareAndSet(null, R.string.vpn_permission_required)
            return
        }
        if (monitor && !running) applySettings()
    }
}

private val vpnStartup = VpnStartup()

internal suspend fun WarpRepository.startupSettings(
    discoverCapabilities: suspend () -> Unit,
): WarpSettings {
    read()
    discoverCapabilities()
    return checkNotNull(data.value).settings
}

class WarpedViewModel(app: Application) : AndroidViewModel(app), WarpCommands {
    private val application = app.warped
    private val repo = application.repository
    private val ui = MutableStateFlow(WarpedState(busy = true))
    val state = ui.asStateFlow()
    private val pending = PendingApproval()
    private val widget = WidgetUpdates()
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
                        exit = status.exit,
                        connectedSeconds = status.connectedSeconds,
                    )
                }
            }
        }
        viewModelScope.launch {
            application.error.collect { error -> ui.update { it.copy(errorRes = error) } }
        }
        viewModelScope.launch { repo.data.filterNotNull().collect(::display) }
        operation(R.string.warped_load_failed, clearPrevious = false) {
            withContext(Dispatchers.IO) { startPresetUpdates(application, viewModelScope) }
            val settings = repo.startupSettings {
                val supported = withContext(Dispatchers.IO) { AetherEngine.supportsManualNoise() }
                ui.update { it.copy(manualAvailable = supported) }
            }
            application.syncSubscriptions(R.string.warped_load_failed)
            vpnStartup.restore(
                settings,
                application.serviceRunning,
                application.error,
                application::hasVpnConsent,
            ) {
                WarpVpnService.restore(application)
            }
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
        if (widget.changed(data, application.status.value.phase)) WarpWidget.refresh(application)
    }

    private fun operation(
        message: Int = R.string.warped_save_failed,
        clearPrevious: Boolean = true,
        job: suspend () -> Unit,
    ) {
        if (clearPrevious) clearError()
        requests++
        ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                job()
            } catch (e: CancellationException) {
                throw e
            } catch (failure: EntryException) {
                application.log.add("ENTRY_" + failure.reason.name)
                fail(failure.reason.messageId())
            } catch (_: Exception) {
                if (message == R.string.warped_save_failed) application.log.add("SAVE_FAILED")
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

    internal fun beginApproval(next: Approval): Boolean = pending.begin(next, ui.value)

    fun denied() {
        if (pending.take() != null) {
            application.log.add("VPN_PERMISSION")
            fail(R.string.vpn_permission_required)
        }
    }

    fun approved(): Boolean {
        val current = ui.value
        when (val action = pending.take() ?: return false) {
            is Approval.Connect -> {
                val profile = current.profiles.find { it.id == action.id } ?: return false
                val control = profile.control(current)
                if (control.checked || !control.enabled) return false
                connect(action.id)
            }
            is Approval.Settings -> {
                val next = action.applyTo(current.settings)
                if ((next.autoConnect || next.onBoot) && current.profiles.isEmpty()) return false
                WarpWidget.refresh(application)
                saveSettings(next)
            }
        }
        return true
    }

    override fun connect(id: String) {
        clearError()
        WarpVpnService.connect(application, id)
    }

    override fun disconnect() {
        pending.take()
        WarpVpnService.disconnect(application)
    }

    override fun saveProfile(profile: WarpProfile) = operation {
        if (
            repo.read().profiles.any {
                it.id != profile.id && it.name.equals(profile.name.trim(), true)
            }
        ) {
            fail(R.string.tunnel_name_taken)
        } else repo.change { it.save(profile) }
    }

    override fun deleteProfile(id: String) = deleteProfiles(setOf(id))

    override fun deleteProfiles(ids: Set<String>) = operation {
        val status = application.status.value
        if (status.phase.isRunning && status.id in ids) {
            fail(R.string.delete_active_message)
            return@operation
        }
        if (ids.any(repo.read()::usesEntry)) {
            fail(R.string.warped_entry_in_use)
            return@operation
        }
        repo.change { data ->
            val now = application.status.value
            require(!now.phase.isRunning || now.id !in ids)
            data.removeProfiles(ids)
        }
        withContext(Dispatchers.IO) {
            val root = application.noBackupFilesDir.resolve("identities").canonicalFile
            for (id in ids) {
                val directory = root.resolve(id).canonicalFile
                if (
                    directory.parentFile == root &&
                        directory.exists() &&
                        !directory.deleteRecursively()
                ) {
                    fail(R.string.warped_save_failed)
                }
            }
        }
    }

    override fun groupProfiles(ids: Set<String>, group: String) = operation {
        repo.change { it.groupProfiles(ids, group) }
    }

    override fun moveProfile(id: String, targetId: String) = operation {
        repo.change { it.moveProfile(id, targetId) }
    }

    override fun setPsiphonEntry(region: String, profileId: String?) = operation {
        repo.change { it.withPsiphonEntry(region, profileId) }
    }

    override fun saveSettings(settings: WarpSettings) = operation {
        val old = repo.read().settings
        val modeChanged = settings.proxyMode != old.proxyMode
        if (
            (modeChanged || old.localProxy != settings.localProxy) &&
                application.status.value.phase.isRunning
        ) {
            fail(R.string.warped_socks_busy)
            return@operation
        }
        repo.change { it.copy(settings = settings) }
        if (modeChanged) WarpWidget.refresh(application)
        if (old.refreshSubscriptions != settings.refreshSubscriptions) {
            application.syncSubscriptions(R.string.warped_save_failed)
        }
        if (
            application.status.value.phase in setOf(Phase.IDLE, Phase.FAILED) &&
                (modeChanged && settings.autoConnect ||
                    settings.autoConnect != old.autoConnect ||
                    settings.killSwitch != old.killSwitch ||
                    settings.autoConnect &&
                        (settings.onWifi != old.onWifi || settings.onMobile != old.onMobile)) &&
                (settings.proxyMode || application.hasVpnConsent())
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

    override fun importSubscription(input: String) = addSource(input, false)

    override fun addPresetSubscription(url: String) = addSource(url, true)

    private fun addSource(input: String, preset: Boolean) =
        operation(R.string.warped_add_subscription_failed) {
            val id = repo.add(input, preset)
            ui.first { it.subscriptions == repo.data.value?.subscriptions }
            ui.update {
                it.copy(lastImported = ImportedSource(id, (it.lastImported?.serial ?: 0L) + 1))
            }
        }

    override fun refreshSubscription(id: String) =
        operation(R.string.warped_subscription_failed) { repo.refresh(id) }

    override fun deleteSubscription(id: String) = operation {
        repo.change { it.removeSource(id) }
    }

    override fun toggleFavorite(subscriptionId: String, serverId: String) {
        viewModelScope.launch {
            try {
                repo.change { data ->
                    val source = data.subscriptions.first { it.id == subscriptionId }
                    data.put(source.toggleFavorite(serverId))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                fail(R.string.warped_save_failed)
            }
        }
    }

    override fun setSubscriptionEntry(subscriptionId: String, profileId: String?) = operation {
        repo.change { it.withSubscriptionEntry(subscriptionId, profileId) }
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
                    val launchable =
                        listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER)
                            .flatMap { category ->
                                manager.queryIntentActivities(
                                    Intent(Intent.ACTION_MAIN).addCategory(category),
                                    0,
                                )
                            }
                            .mapTo(hashSetOf()) { it.activityInfo.packageName }
                    @Suppress("DEPRECATION")
                    manager
                        .getInstalledApplications(0)
                        .asSequence()
                        .filter {
                            it.packageName != application.packageName &&
                                it.flags and ApplicationInfo.FLAG_INSTALLED != 0
                        }
                        .map { AppEntry(it.packageName, it.loadLabel(manager).toString()) }
                        .sortedWith(
                            compareBy({ it.packageName !in launchable }, { it.label.lowercase() }),
                        )
                        .toList()
                }
            ui.update { it.copy(apps = list) }
        }
}
