package org.openwarpkit.warped.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.openwarpkit.warped.R
import org.openwarpkit.warped.engine.QuicInitial
import org.openwarpkit.warped.model.ProfileGenerator

@Composable
internal fun I1Actions(draft: ProfileDraft) {
    var open by rememberSaveable { mutableStateOf(false) }
    fun update(value: String) {
        val current = draft.profile
        draft.profile = current.copy(manual = current.manual.copy(i1 = value))
        draft.preset = null
    }
    Row {
        IconButton(onClick = { update(ProfileGenerator.signature(draft.profile.manual.i1)) }) {
            Icon(Icons.Outlined.Refresh, stringResource(R.string.warped_change_i1))
        }
        IconButton(onClick = { open = true }) {
            Icon(Icons.Outlined.Add, stringResource(R.string.warped_generate_i1))
        }
    }
    if (!open) return
    var domain by rememberSaveable { mutableStateOf(ProfileGenerator.domain()) }
    var failed by remember { mutableStateOf(false) }
    var generating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val valid = QuicInitial.domain(domain) != null
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.warped_generate_i1)) },
        text = {
            Column {
                Text(stringResource(R.string.warped_domain_help))
                OutlinedTextField(
                    modifier = Modifier.testTag("i1-domain"),
                    value = domain,
                    onValueChange = {
                        domain = it
                        failed = false
                    },
                    singleLine = true,
                    enabled = !generating,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    label = { Text(stringResource(R.string.warped_domain)) },
                    isError = !valid,
                    trailingIcon = {
                        IconButton(
                            enabled = !generating,
                            onClick = {
                                domain = ProfileGenerator.domain(domain)
                                failed = false
                            },
                        ) {
                            Icon(
                                Icons.Outlined.Refresh,
                                stringResource(R.string.warped_change_domain),
                            )
                        }
                    },
                )
                if (!valid) FormError(R.string.warped_invalid_domain)
                if (failed) FormError(R.string.warped_invalid_noise)
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid && !generating,
                onClick = {
                    generating = true
                    val host = domain
                    scope.launch {
                        try {
                            update(withContext(Dispatchers.Default) { QuicInitial.generate(host) })
                            open = false
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            failed = true
                        } finally {
                            generating = false
                        }
                    }
                },
            ) {
                Text(stringResource(R.string.warped_generate))
            }
        },
        dismissButton = {
            TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) }
        },
    )
}
