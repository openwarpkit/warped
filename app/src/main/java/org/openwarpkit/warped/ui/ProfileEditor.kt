package org.openwarpkit.warped.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Handshake as HandshakeIcon
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.openwarpkit.warped.R
import org.openwarpkit.warped.engine.ManualNoise
import org.openwarpkit.warped.model.Carrier
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.IpMode
import org.openwarpkit.warped.model.Noise
import org.openwarpkit.warped.model.ProfileError
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.Scan
import org.openwarpkit.warped.model.WarpedActions
import org.openwarpkit.warped.model.WarpedState
import org.openwarpkit.warped.model.validationError
import org.openwarpkit.warped.ui.common.banner.InfoNotice

private const val HANDSHAKE_SECTION = 1
private const val NOISE_SECTION = 2
private const val NETWORK_SECTION = 3
private const val ADVANCED_SECTION = 4

@Composable
internal fun ColumnScope.ProfileEditor(
    draft: ProfileDraft,
    state: WarpedState,
    actions: WarpedActions,
    onAddSource: () -> Unit,
    onServers: (String) -> Unit,
    onBack: () -> Unit,
) {
    val list =
        rememberLazyListState(
            initialFirstVisibleItemIndex =
                if (!draft.dnsOnly && draft.profile.missingServer(state)) HANDSHAKE_SECTION else 0,
        )
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val profile = draft.profile
    val error = if (draft.attempted) draft.error(state) else null
    if (profile.handshake == Handshake.PROXY || draft.advanced) ProtectEditorWindow()
    val back: () -> Unit = {
        if (!draft.pending) {
            if (draft.dirty) confirmDiscard = true else onBack()
        }
    }
    BackHandler(onBack = back)
    LaunchedEffect(state.profiles, state.errorRes, state.busy, draft.saving, draft.deleting) {
        when {
            draft.deleting && state.profiles.none { it.id == profile.id } -> onBack()
            draft.saving != null && draft.saving in state.profiles -> onBack()
            !state.busy && state.errorRes != null -> {
                draft.saving = null
                draft.deleting = false
            }
        }
    }

    val save: () -> Unit = {
        confirmDiscard = false
        focus.clearFocus()
        draft.attempted = true
        val problem = draft.error(state)
        if (problem != null) {
            val section =
                when (problem) {
                    ProfileError.NAME -> 0
                    ProfileError.ENDPOINT,
                    ProfileError.SAME_ENDPOINT,
                    ProfileError.DNS -> NETWORK_SECTION
                    ProfileError.NOISE,
                    ProfileError.SIZE -> NOISE_SECTION
                    ProfileError.NAT64,
                    ProfileError.NAT64_IPV6,
                    ProfileError.ADVANCED -> {
                        draft.advanced = true
                        ADVANCED_SECTION
                    }
                    else -> HANDSHAKE_SECTION
                }
            scope.launch { list.animateScrollToItem(if (draft.dnsOnly) 0 else section) }
        } else {
            val candidate = draft.candidate()
            if (candidate in state.profiles) onBack()
            else {
                actions.clearError()
                draft.saving = candidate
                actions.saveProfile(candidate)
            }
        }
    }
    Header(
        title =
            when {
                draft.dnsOnly -> R.string.dns_settings
                draft.isNew -> R.string.new_tunnel
                else -> R.string.edit_tunnel
            },
        onBack = back,
    ) {
        TextButton(
            enabled = !state.busy && !draft.pending,
            onClick = save,
        ) {
            Text(stringResource(R.string.save))
        }
    }

    LazyColumn(
        state = list,
        contentPadding = PaddingValues(bottom = 32.dp),
        modifier = Modifier.weight(1f).imePadding(),
    ) {
        if (draft.dnsOnly) {
            item {
                Text(
                    text = profile.name,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
                DnsField(draft, error)
                if (error != null && error != ProfileError.DNS) FormError(R.string.config_error)
            }
            return@LazyColumn
        }
        item {
            IdentityFields(draft, state, error)
            ChoiceRow(
                title = R.string.protocol,
                value = profile.protocol,
                options = Protocol.entries,
                label = { it.label },
                icon = Icons.Outlined.Tune,
                onChange = draft::selectProtocol,
            )
        }
        item {
            if (profile.protocol.supportsHandoff) {
                HandshakeFields(draft, state, error, onAddSource, onServers)
            } else if (profile.protocol == Protocol.MASQUE_H2) {
                ChoiceRow(
                    title = R.string.warped_carrier,
                    value = profile.carrier,
                    options = Carrier.entries,
                    icon = Icons.Outlined.HandshakeIcon,
                    label = {
                        when (it) {
                            Carrier.DIRECT -> stringResource(R.string.warped_direct)
                            Carrier.PSIPHON -> "Psiphon"
                            Carrier.TOR -> "Tor"
                        }
                    },
                ) {
                    draft.profile = profile.copy(carrier = it)
                }
                if (profile.carrier == Carrier.PSIPHON) {
                    PsiphonRegion(draft, error, optional = true)
                }
            }
        }
        item { NoiseFields(draft, state, actions, error) }
        item { NetworkFields(draft, error) }
        item { AdvancedFields(draft, error) }
        if (!draft.isNew) {
            item {
                Spacer(Modifier.height(16.dp))
                val active = profile.id == state.activeId && state.phase.isRunning
                TextButton(
                    onClick = { confirmDelete = true },
                    enabled = !draft.pending && !state.busy && !active,
                    modifier = Modifier.padding(horizontal = 12.dp),
                ) {
                    val color =
                        if (active) MaterialTheme.colorScheme.outline
                        else MaterialTheme.colorScheme.error
                    Icon(Icons.Outlined.DeleteOutline, null, tint = color)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.delete_tunnel), color = color)
                }
                if (active) {
                    Text(
                        stringResource(R.string.delete_active_message),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }
            }
        }
    }
    if (confirmDiscard) {
        SaveChangesDialog(
            enabled = !state.busy && !draft.pending,
            onDismiss = { confirmDiscard = false },
            onDiscard = onBack,
            onSave = save,
        )
    }
    if (confirmDelete) {
        ConfirmAction(
            title = R.string.delete_tunnel,
            action = R.string.delete,
            message = profile.name,
            onDismiss = { confirmDelete = false },
        ) {
            confirmDelete = false
            actions.clearError()
            draft.deleting = true
            actions.deleteProfile(profile.id)
        }
    }
}

@Composable
private fun IdentityFields(draft: ProfileDraft, state: WarpedState, error: ProfileError?) {
    val profile = draft.profile
    var chooseGroup by rememberSaveable { mutableStateOf(false) }
    val groups =
        remember(state.profiles) {
            state.profiles.map { it.group }.filter(String::isNotBlank).distinct()
        }
    FormField(
        label = R.string.tunnel_name,
        modifier = Modifier.testTag("tunnel_name"),
        value = profile.name,
        clearable = true,
        error =
            when {
                error != ProfileError.NAME -> null
                profile.name.isBlank() -> R.string.name_error_empty
                draft.duplicate(state) -> R.string.tunnel_name_taken
                else -> R.string.config_error
            },
    ) {
        if (it.length <= 128) draft.profile = profile.copy(name = it)
    }
    OutlinedTextField(
        value = profile.group,
        onValueChange = { if (it.length <= 128) draft.profile = profile.copy(group = it) },
        label = { Text(stringResource(R.string.group_name)) },
        placeholder = { Text(stringResource(R.string.optional)) },
        modifier = Modifier.formField().testTag("group_name"),
        singleLine = true,
        leadingIcon = { Icon(Icons.Outlined.Folder, null) },
        trailingIcon = {
            if (groups.isNotEmpty()) {
                IconButton(onClick = { chooseGroup = true }) {
                    Icon(Icons.Outlined.ExpandMore, stringResource(R.string.move_to_group))
                }
            }
        },
    )
    if (chooseGroup) {
        ChoiceDialog(
            title = R.string.group_name,
            labels = listOf(stringResource(R.string.ungroup)) + groups,
            selected = if (profile.group.isEmpty()) 0 else groups.indexOf(profile.group) + 1,
            onDismiss = { chooseGroup = false },
        ) {
            draft.profile = profile.copy(group = groups.getOrNull(it - 1).orEmpty())
            chooseGroup = false
        }
    }
}

@Composable
private fun NetworkFields(draft: ProfileDraft, error: ProfileError?) {
    val profile = draft.profile
    val outerError =
        error == ProfileError.ENDPOINT &&
            draft.candidate().copy(innerEndpoint = "").validationError() == ProfileError.ENDPOINT
    val innerError =
        error == ProfileError.ENDPOINT &&
            (!outerError ||
                draft.candidate().copy(endpoint = "").validationError() == ProfileError.ENDPOINT)
    Section(R.string.network)
    ChoiceRow(
        title = R.string.warped_ip_mode,
        value = profile.ip,
        options = IpMode.entries,
        label = {
            when (it) {
                IpMode.IPV4 -> "IPv4"
                IpMode.IPV6 -> "IPv6"
                IpMode.DUAL -> stringResource(R.string.dual_stack)
            }
        },
        icon = Icons.Outlined.Language,
        enabled = profile.handshake == Handshake.DIRECT,
    ) {
        draft.profile = profile.copy(ip = it)
    }
    FormField(
        label = if (profile.protocol.multihop) R.string.warped_outer_server else R.string.endpoint,
        modifier = Modifier.testTag("endpoint"),
        value = profile.endpoint,
        error = R.string.config_error.takeIf { outerError },
        hint = stringResource(R.string.automatic),
        helper = R.string.warped_ip_hint,
        keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri),
    ) {
        draft.profile = profile.copy(endpoint = it)
    }
    if (profile.protocol.multihop) {
        FormField(
            label = R.string.warped_inner_server,
            modifier = Modifier.testTag("inner_endpoint"),
            value = profile.innerEndpoint,
            hint = stringResource(R.string.automatic),
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri),
            error =
                when {
                    error == ProfileError.SAME_ENDPOINT -> R.string.warped_distinct_servers
                    innerError -> R.string.config_error
                    else -> null
                },
        ) {
            draft.profile = profile.copy(innerEndpoint = it)
        }
    }
    if (profile.endpoint.isBlank()) {
        ChoiceRow(
            title = R.string.warped_scan,
            value = profile.scan,
            options = Scan.entries,
            label = { it.name.lowercase() },
            icon = Icons.AutoMirrored.Outlined.ManageSearch,
        ) {
            draft.profile = profile.copy(scan = it)
        }
    }
    DnsField(draft, error)
}

@Composable
private fun DnsField(draft: ProfileDraft, error: ProfileError?) {
    FormField(
        label = R.string.dns_servers,
        value = draft.profile.dns,
        error = R.string.dns_error_invalid_ip_or_host.takeIf { error == ProfileError.DNS },
        hint = stringResource(R.string.comma_separated),
        keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri),
    ) {
        draft.profile = draft.profile.copy(dns = it)
    }
}

@Composable
private fun HandshakeFields(
    draft: ProfileDraft,
    state: WarpedState,
    error: ProfileError?,
    onAddSource: () -> Unit,
    onServers: (String) -> Unit,
) {
    val profile = draft.profile
    ChoiceRow(
        title = R.string.warped_handshake,
        value = profile.handshake,
        options = Handshake.entries,
        icon = Icons.Outlined.HandshakeIcon,
        label = {
            when (it) {
                Handshake.DIRECT -> stringResource(R.string.warped_direct)
                Handshake.PSIPHON -> "Psiphon"
                Handshake.PROXY -> stringResource(R.string.proxy)
                Handshake.SUBSCRIPTION -> stringResource(R.string.warped_subscriptions)
            }
        },
        onChange = draft::selectHandshake,
    )
    if (error == ProfileError.HANDSHAKE) FormError(R.string.config_error)
    when (profile.handshake) {
        Handshake.DIRECT -> Unit
        Handshake.PSIPHON -> PsiphonRegion(draft, error, optional = false)
        Handshake.PROXY ->
            SensitiveField(
                label = R.string.warped_proxy_url,
                input = draft.proxy,
                modifier = Modifier.formField(),
                error = R.string.warped_invalid_proxy.takeIf { error == ProfileError.PROXY },
            )
        Handshake.SUBSCRIPTION -> {
            val selected = state.subscriptions.find { it.id == profile.subscriptionId }
            if (state.subscriptions.isNotEmpty()) {
                ChoiceRow(
                    title = R.string.warped_subscriptions,
                    value = selected,
                    options = state.subscriptions,
                    label = { it.publicName() },
                    onChange = draft::selectSubscription,
                )
            }
            if (selected != null) {
                LinkRow(
                    title = R.string.warped_server,
                    subtitle =
                        selected.servers.find { it.id == profile.serverId }?.publicName()
                            ?: stringResource(R.string.not_set),
                    enabled = !state.busy && selected.servers.isNotEmpty(),
                ) {
                    onServers(selected.id)
                }
            }
            if (
                error == ProfileError.SERVER ||
                    (profile.serverId != null && profile.missingServer(state))
            )
                FormError(R.string.warped_select_server)
            TextButton(onClick = onAddSource, modifier = Modifier.padding(horizontal = 12.dp)) {
                Icon(Icons.Outlined.Add, null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.warped_add_subscription))
            }
        }
    }
    if (profile.handshake != Handshake.DIRECT) {
        InfoNotice(title = stringResource(R.string.warped_handshake_only))
    }
}

@Composable
private fun PsiphonRegion(draft: ProfileDraft, error: ProfileError?, optional: Boolean) {
    FormField(
        label = R.string.warped_region,
        modifier = Modifier.testTag("region"),
        value = draft.profile.region,
        error = R.string.warped_invalid_region.takeIf { error == ProfileError.REGION },
        hint = if (optional) stringResource(R.string.automatic) else null,
        clearable = optional,
        keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
    ) {
        draft.profile = draft.profile.copy(region = it.uppercase())
    }
}

@Composable
private fun NoiseFields(
    draft: ProfileDraft,
    state: WarpedState,
    actions: WarpedActions,
    error: ProfileError?,
) {
    val profile = draft.profile
    val canEdit = state.manualAvailable && profile.protocol.allowsManual
    ChoiceRow(
        title = R.string.warped_obfuscation,
        value = profile.noise,
        options = Noise.entries.filter { it != Noise.MANUAL || canEdit },
        icon = Icons.Outlined.Shield,
        label = {
            if (it == Noise.MANUAL) stringResource(R.string.warped_manual) else it.name.lowercase()
        },
    ) {
        draft.profile = profile.copy(noise = it)
    }
    if (!canEdit) {
        if (profile.protocol.allowsManual) {
            Text(
                stringResource(R.string.warped_manual_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }
        return
    }
    if (profile.noise != Noise.MANUAL) return
    PresetControls(draft, state, actions)
    val invalid = error == ProfileError.NOISE
    if (invalid) FormError(R.string.warped_invalid_noise)
    val sizeError = error == ProfileError.SIZE
    val numbers = KeyboardOptions(keyboardType = KeyboardType.Number)
    FormField(
        label = R.string.jc,
        value = draft.count,
        hint = stringResource(R.string.range_hint, 0, ManualNoise.MAX_COUNT),
        keyboard = numbers,
        error =
            R.string.config_error.takeIf {
                invalid && !draft.count.validNumber(ManualNoise.MAX_COUNT)
            },
    ) {
        draft.count = it
    }
    FormField(
        label = R.string.jmin,
        value = draft.minimum,
        hint = stringResource(R.string.range_hint, 0, ManualNoise.MAX_PACKET),
        keyboard = numbers,
        error =
            R.string.config_error.takeIf {
                invalid && !draft.minimum.validNumber(ManualNoise.MAX_PACKET)
            },
    ) {
        draft.minimum = it
    }
    FormField(
        label = R.string.jmax,
        value = draft.maximum,
        hint = stringResource(R.string.range_hint, 0, ManualNoise.MAX_PACKET),
        keyboard = numbers,
        error =
            when {
                sizeError -> R.string.warped_invalid_sizes
                invalid && !draft.maximum.validNumber(ManualNoise.MAX_PACKET) ->
                    R.string.config_error
                else -> null
            },
    ) {
        draft.maximum = it
    }
    val manual = profile.manual
    val fields = listOf(manual.i1, manual.i2, manual.i3, manual.i4, manual.i5)
    val labels = listOf(R.string.i1, R.string.i2, R.string.i3, R.string.i4, R.string.i5)
    fields.forEachIndexed { index, value ->
        FormField(
            label = labels[index],
            value = value,
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Ascii),
            error =
                R.string.config_error.takeIf {
                    invalid && !ManualNoise(0, 0, 0, i1 = value).isValid()
                },
        ) {
            val next =
                when (index) {
                    0 -> manual.copy(i1 = it)
                    1 -> manual.copy(i2 = it)
                    2 -> manual.copy(i3 = it)
                    3 -> manual.copy(i4 = it)
                    else -> manual.copy(i5 = it)
                }
            draft.profile = profile.copy(manual = next)
        }
    }
}

private fun String.validNumber(max: Int) = toIntOrNull()?.let { it in 0..max } == true

internal fun Modifier.formField() = fillMaxWidth().padding(horizontal = 20.dp, vertical = 5.dp)

@Composable
internal fun FormField(
    @StringRes label: Int,
    value: String,
    modifier: Modifier = Modifier,
    @StringRes error: Int? = null,
    @StringRes helper: Int? = null,
    hint: String? = null,
    clearable: Boolean = false,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(label)) },
        modifier = modifier.formField(),
        singleLine = true,
        isError = error != null,
        keyboardOptions = keyboard,
        supportingText = (error ?: helper)?.let { { Text(stringResource(it)) } },
        placeholder = hint?.let { { Text(it) } },
        trailingIcon =
            if (clearable && value.isNotEmpty()) {
                {
                    IconButton(onClick = { onChange("") }) {
                        Icon(Icons.Outlined.Clear, stringResource(R.string.clear))
                    }
                }
            } else null,
    )
}

@Composable
internal fun FormError(@StringRes message: Int) {
    Text(
        text = stringResource(message),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
    )
}
