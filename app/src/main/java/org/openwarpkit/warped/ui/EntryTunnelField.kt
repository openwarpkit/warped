package org.openwarpkit.warped.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.model.WarpedActions
import org.openwarpkit.warped.model.WarpedState
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.subscription.Subscription
import org.openwarpkit.warped.ui.common.banner.InfoNotice
import org.openwarpkit.warped.ui.common.banner.InfoTopic
import org.openwarpkit.warped.vpn.EntryError
import org.openwarpkit.warped.vpn.EntryException
import org.openwarpkit.warped.vpn.entryPlan
import org.openwarpkit.warped.vpn.messageId

@Composable
internal fun EntryTunnelField(draft: ProfileDraft, state: WarpedState) {
    val profile = draft.profile
    val data = WarpData(state.profiles, state.subscriptions, state.settings)
    EntryChoice(
        tag = "profile-entry",
        selected = profile.entryProfileId,
        choices = state.profiles.filterNot { it.id == profile.id },
        enabled = !draft.pending && !state.busy,
        hint = InfoTopic.PROFILE_ENTRY,
        validate = { id -> data.entryPlan(profile.copy(entryProfileId = id)).error },
        onChange = { draft.profile = profile.copy(entryProfileId = it) },
    )
}

@Composable
internal fun SubscriptionEntryField(
    source: Subscription,
    state: WarpedState,
    actions: WarpedActions,
) {
    val data = WarpData(state.profiles, state.subscriptions, state.settings)
    EntryChoice(
        tag = "subscription-entry-" + source.id,
        selected = source.entryProfileId,
        choices = state.profiles,
        enabled = !state.busy,
        hint = InfoTopic.SUBSCRIPTION_ENTRY,
        validate = { id ->
            try {
                data.withSubscriptionEntry(source.id, id)
                null
            } catch (failure: EntryException) {
                failure.reason
            }
        },
        onChange = { actions.setSubscriptionEntry(source.id, it) },
    )
}

@Composable
internal fun PsiphonEntryField(region: String, state: WarpedState, actions: WarpedActions) {
    val data = WarpData(state.profiles, state.subscriptions, state.settings)
    EntryChoice(
        tag = "psiphon-entry-$region",
        selected = state.settings.psiphonEntries[region],
        choices = state.profiles,
        enabled = !state.busy,
        hint = null,
        validate = { id ->
            try {
                data.withPsiphonEntry(region, id)
                null
            } catch (e: EntryException) {
                e.reason
            }
        },
        onChange = { actions.setPsiphonEntry(region, it) },
    )
}

@Composable
private fun EntryChoice(
    tag: String,
    selected: String?,
    choices: List<WarpProfile>,
    enabled: Boolean,
    hint: InfoTopic?,
    validate: (String?) -> EntryError?,
    onChange: (String?) -> Unit,
) {
    val current = choices.find { it.id == selected }
    val none = stringResource(R.string.warped_no_entry)
    var open by rememberSaveable { mutableStateOf(false) }
    var problem by rememberSaveable(selected) { mutableStateOf<EntryError?>(null) }
    LinkRow(
        title = R.string.warped_entry,
        icon = Icons.Outlined.AccountTree,
        subtitle =
            current?.name ?: if (selected == null) none else stringResource(R.string.not_set),
        modifier = Modifier.testTag(tag),
        enabled = enabled && (choices.isNotEmpty() || selected != null),
    ) {
        open = true
    }
    if (open) {
        ChoiceDialog(
            title = R.string.warped_entry,
            labels = listOf(none) + choices.map { it.name },
            selected =
                if (selected == null) 0
                else if (current == null) -1 else choices.indexOf(current) + 1,
            onDismiss = { open = false },
        ) { index ->
            open = false
            val id = choices.getOrNull(index - 1)?.id
            problem = if (id == null) null else validate(id)
            if (problem == null && id != selected) onChange(id)
        }
    }
    val invalid = problem ?: if (selected != null && current == null) EntryError.MISSING else null
    if (invalid != null) {
        FormError(invalid.messageId())
    } else if (current != null && hint != null) InfoNotice(hint)
}
