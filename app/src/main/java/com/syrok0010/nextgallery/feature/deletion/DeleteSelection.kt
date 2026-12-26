package com.syrok0010.nextgallery.feature.deletion

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.syrok0010.nextgallery.R
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Which system MediaStore request is used for confirmed local copies. */
@Serializable
internal enum class PhoneDeletionMode { Trash, Permanent }

/**
 * Owns the system part of local deletion for both ordinary trash and permanent cleanup.
 * The queue, MANAGE_MEDIA offer, settings return, and pending request survive recreation here so
 * screens only provide targets and react to each confirmed request.
 */
@Composable
internal fun rememberPhoneDeletionAction(
    mode: PhoneDeletionMode,
    onConfirmed: (DeletionTargets) -> Unit,
    onStarted: () -> Unit,
): (List<DeletionTargets>) -> Unit {
    val context = LocalContext.current
    val confirm by rememberUpdatedState(onConfirmed)
    val started by rememberUpdatedState(onStarted)
    val preferences = remember(context) {
        context.getSharedPreferences(MEDIA_MANAGEMENT_PREFERENCES, Context.MODE_PRIVATE)
    }
    var pending by rememberSaveable(stateSaver = PendingDeletionSaver) {
        mutableStateOf<PendingDeletion?>(null)
    }

    fun currentTarget(request: PendingDeletion): DeletionTargets = request.targets[request.index]

    lateinit var openPhoneRequest: (PendingDeletion) -> Unit
    val phoneLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val request = pending
        if (request?.stage != DeletionStage.PhoneRequest) return@rememberLauncherForActivityResult
        if (result.resultCode != Activity.RESULT_OK) {
            pending = null
            return@rememberLauncherForActivityResult
        }
        confirm(currentTarget(request))
        started()
        val next = request.index + 1
        if (next >= request.targets.size) {
            pending = null
        } else {
            openPhoneRequest(request.copy(index = next))
        }
    }

    fun launchRequest(request: PendingDeletion) {
        val phoneRequest = request.copy(stage = DeletionStage.PhoneRequest)
        pending = phoneRequest
        if (!sendPhoneRequest(
                context = context,
                launcher = phoneLauncher,
                request = phoneRequest,
            )
        ) {
            pending = null
        }
    }

    openPhoneRequest = { request ->
        if (currentTarget(request).backups.isEmpty()) {
            launchRequest(request)
        } else {
            pending = request.copy(stage = DeletionStage.Checking)
        }
    }

    pending?.takeIf { it.stage == DeletionStage.Checking }?.let { request ->
        PhoneVerificationDialog(
            backups = currentTarget(request).backups,
            onVerified = { if (pending === request) launchRequest(request) },
            onCancel = { pending = null },
        )
    }

    val accessLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        val request = pending
        if (request?.stage == DeletionStage.Access) openPhoneRequest(request)
    }

    fun openAccessSettings(request: PendingDeletion) {
        pending = request.copy(stage = DeletionStage.Access)
        try {
            accessLauncher.launch(
                Intent(
                    Settings.ACTION_REQUEST_MANAGE_MEDIA,
                    Uri.parse("package:${context.packageName}"),
                ),
            )
        } catch (_: ActivityNotFoundException) {
            openPhoneRequest(request)
        }
    }

    val offer = pending?.takeIf { it.stage == DeletionStage.AccessOffer }
    if (offer != null) {
        MediaManagementAccessDialog(
            onDismiss = { pending = null },
            onOpenSettings = { openAccessSettings(offer) },
            onContinue = { openPhoneRequest(offer) },
        )
    }

    return action@{ targets ->
        if (pending != null) return@action
        if (targets.any { it.contentUris.size > MAX_MEDIASTORE_REQUEST }) {
            Toast
                .makeText(
                    context,
                    context.getString(R.string.delete_phone_limit, MAX_MEDIASTORE_REQUEST),
                    Toast.LENGTH_LONG,
                ).show()
            return@action
        }
        targets
            .filter { it.contentUris.isEmpty() }
            .forEach {
                confirm(it)
                started()
            }
        val queued = targets.filter { it.contentUris.isNotEmpty() }
        if (queued.isEmpty()) return@action
        val request = PendingDeletion(
            targets = queued,
            index = 0,
            mode = mode,
            stage = DeletionStage.PhoneRequest,
        )
        if (!MediaStore.canManageMedia(context) &&
            !preferences.getBoolean(MEDIA_MANAGEMENT_OFFERED, false)
        ) {
            preferences.edit().putBoolean(MEDIA_MANAGEMENT_OFFERED, true).apply()
            pending = request.copy(stage = DeletionStage.AccessOffer)
        } else {
            openPhoneRequest(request)
        }
    }
}

/** Existing media-selection action, backed by the shared phone deletion protocol. */
@Composable
internal fun rememberDeleteAction(
    onConfirmed: (DeletionTargets) -> Unit,
    onStarted: () -> Unit,
): (DeletionTargets) -> Unit {
    val action = rememberPhoneDeletionAction(
        mode = PhoneDeletionMode.Trash,
        onConfirmed = onConfirmed,
        onStarted = onStarted,
    )
    return { targets -> action(listOf(targets)) }
}

@Serializable
private data class PendingDeletion(
    val targets: List<DeletionTargets>,
    val index: Int,
    val mode: PhoneDeletionMode,
    val stage: DeletionStage,
)

private val PendingDeletionSaver = Saver<PendingDeletion?, String>(
    save = { pending -> pending?.let { Json.encodeToString(it) } },
    restore = { Json.decodeFromString<PendingDeletion>(it) },
)

private enum class DeletionStage { AccessOffer, Access, Checking, PhoneRequest }

internal const val MEDIA_MANAGEMENT_PREFERENCES = "deletion_permissions"
internal const val MEDIA_MANAGEMENT_OFFERED = "manage_media_offered"

private fun sendPhoneRequest(
    context: Context,
    launcher: androidx.activity.result.ActivityResultLauncher<IntentSenderRequest>,
    request: PendingDeletion,
): Boolean {
    val target = request.targets[request.index]
    val intent = try {
        when (request.mode) {
            PhoneDeletionMode.Trash -> MediaStore.createTrashRequest(
                context.contentResolver,
                target.contentUris.map(Uri::parse),
                true,
            )

            PhoneDeletionMode.Permanent -> MediaStore.createDeleteRequest(
                context.contentResolver,
                target.contentUris.map(Uri::parse),
            )
        }
    } catch (_: IllegalArgumentException) {
        Toast
            .makeText(
                context,
                if (request.mode == PhoneDeletionMode.Permanent) {
                    R.string.free_space_delete_failed
                } else {
                    R.string.delete_phone_failed
                },
                Toast.LENGTH_LONG,
            ).show()
        return false
    }
    launcher.launch(IntentSenderRequest.Builder(intent.intentSender).build())
    return true
}

@Composable
private fun MediaManagementAccessDialog(
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
    onContinue: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.delete_media_access_title)) },
        text = { Text(stringResource(R.string.delete_media_access_message)) },
        confirmButton = {
            TextButton(onClick = onOpenSettings) {
                Text(stringResource(R.string.delete_media_access_settings))
            }
        },
        dismissButton = {
            TextButton(onClick = onContinue) {
                Text(stringResource(R.string.delete_media_access_continue))
            }
        },
    )
}

/**
 * Confirms what goes where; the scope choice appears only when some objects have both copies.
 * Confirming before the server answered about its trash deletes only phone copies.
 */
@Composable
internal fun DeleteSelectionDialog(
    plan: DeletionPlan,
    cloudTrash: CloudTrashStatus,
    onDismiss: () -> Unit,
    onConfirm: (DeletionScope) -> Unit,
) {
    var scope by rememberSaveable { mutableStateOf(DeletionScope.Everywhere) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pluralStringResource(R.plurals.delete_title, plan.total, plan.total)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (plan.phoneOnly > 0) {
                    Text(stringResource(R.string.delete_phone_only, plan.phoneOnly))
                }
                if (plan.cloudOnly > 0) {
                    Text(stringResource(R.string.delete_cloud_only, plan.cloudOnly))
                }
                if (plan.merged > 0) {
                    Text(stringResource(R.string.delete_merged, plan.merged))
                    Column(Modifier.selectableGroup()) {
                        DeletionScope.entries.forEach { option ->
                            ScopeOption(
                                label = stringResource(option.label),
                                selected = option == scope,
                                onSelect = { scope = option },
                            )
                        }
                    }
                }
                if (plan.touchesPhone(scope)) {
                    Note(stringResource(R.string.delete_phone_trash_note)) {
                        Icon(painterResource(R.drawable.ic_phone), contentDescription = null)
                    }
                }
                if (plan.touchesCloud(scope)) {
                    CloudTrashNote(cloudTrash)
                    Note(stringResource(R.string.delete_album_note)) {}
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(scope) },
                enabled = plan.touchesPhone(scope) ||
                    (plan.touchesCloud(scope) && cloudTrash.allowsCloud),
            ) { Text(stringResource(R.string.delete_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.album_add_cancel)) }
        },
    )
}

@Composable
private fun CloudTrashNote(status: CloudTrashStatus) {
    val warning = status == CloudTrashStatus.Missing || status == CloudTrashStatus.Unreachable
    Note(
        text = stringResource(status.note),
        color = if (warning) MaterialTheme.colorScheme.error else Color.Unspecified,
    ) {
        when (status) {
            CloudTrashStatus.Checking -> CircularProgressIndicator(strokeWidth = 2.dp)

            CloudTrashStatus.Available ->
                Icon(painterResource(R.drawable.ic_cloud), contentDescription = null)

            CloudTrashStatus.Missing, CloudTrashStatus.Unreachable -> Icon(
                Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun Note(text: String, color: Color = Color.Unspecified, icon: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) { icon() }
        Text(
            text,
            modifier = Modifier.padding(start = 8.dp),
            color = color,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun ScopeOption(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = selected, onClick = onSelect, role = Role.RadioButton),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, modifier = Modifier.padding(start = 8.dp))
    }
}

private val CloudTrashStatus.note: Int
    get() = when (this) {
        CloudTrashStatus.Checking -> R.string.delete_cloud_checking_note
        CloudTrashStatus.Available -> R.string.delete_cloud_trash_note
        CloudTrashStatus.Missing -> R.string.delete_cloud_permanent_note
        CloudTrashStatus.Unreachable -> R.string.delete_cloud_unreachable_note
    }

private val DeletionScope.label: Int
    get() = when (this) {
        DeletionScope.Everywhere -> R.string.delete_scope_everywhere
        DeletionScope.PhoneOnly -> R.string.delete_scope_phone
        DeletionScope.CloudOnly -> R.string.delete_scope_cloud
    }
