package org.openwarpkit.warped.ui

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Handshake as HandshakeIcon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.ProfileError
import org.openwarpkit.warped.model.WarpedState
import org.openwarpkit.warped.ui.common.banner.InfoNotice
import org.openwarpkit.warped.ui.common.banner.InfoTopic

private enum class HandshakeChoice(@StringRes val label: Int) {
    DIRECT(R.string.warped_direct),
    SERVER(R.string.warped_choose_server),
    PROXY(R.string.proxy),
}

@Composable
internal fun HandshakeFields(
    draft: ProfileDraft,
    state: WarpedState,
    error: ProfileError?,
    onChooseServer: () -> Unit,
) {
    val profile = draft.profile
    val choice =
        when (profile.handshake) {
            Handshake.DIRECT -> HandshakeChoice.DIRECT
            Handshake.PSIPHON,
            Handshake.SUBSCRIPTION -> HandshakeChoice.SERVER
            Handshake.PROXY -> HandshakeChoice.PROXY
        }
    val value =
        when (profile.handshake) {
            Handshake.PSIPHON -> "Psiphon"
            Handshake.SUBSCRIPTION ->
                profile.handshakeServerLabel(state) ?: stringResource(choice.label)
            else -> stringResource(choice.label)
        }
    var open by rememberSaveable { mutableStateOf(false) }
    LinkRow(
        title = R.string.warped_handshake,
        modifier = Modifier.testTag("handshake-choice"),
        icon = Icons.Outlined.HandshakeIcon,
        enabled = !draft.pending && !state.busy,
        supporting = { HandshakeValue(value, profile.psiphonCountry) },
    ) {
        open = true
    }
    if (open) {
        ChoiceDialog(
            title = R.string.warped_handshake,
            labels = HandshakeChoice.entries.map { stringResource(it.label) },
            selected = choice.ordinal,
            onDismiss = { open = false },
        ) { index ->
            open = false
            when (HandshakeChoice.entries[index]) {
                HandshakeChoice.DIRECT -> draft.selectHandshake(Handshake.DIRECT)
                HandshakeChoice.SERVER -> onChooseServer()
                HandshakeChoice.PROXY -> draft.selectHandshake(Handshake.PROXY)
            }
        }
    }
    if (error == ProfileError.HANDSHAKE) FormError(R.string.config_error)
    if (profile.handshake == Handshake.PROXY) {
        SensitiveField(
            label = R.string.warped_proxy_url,
            input = draft.proxy,
            modifier = Modifier.formField().testTag("handshake-proxy"),
            error = R.string.warped_invalid_proxy.takeIf { error == ProfileError.PROXY },
        )
    }
    if (error == ProfileError.SERVER || profile.missingServer(state)) {
        FormError(R.string.warped_select_server)
    }
    if (error == ProfileError.REGION) FormError(R.string.warped_invalid_region)
    if (profile.handshake != Handshake.DIRECT) {
        InfoNotice(InfoTopic.HANDSHAKE)
    }
}
