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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.syrok0010.nextgallery.R
import java.util.UUID
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import org.koin.compose.koinInject

internal const val MEDIA_MANAGEMENT_PREFERENCES = "deletion_permissions"
internal const val MEDIA_MANAGEMENT_OFFERED = "manage_media_offered"

@Composable
internal fun rememberPhoneDeletionAction(
    mode: PhoneDeletionMode,
    deletion: PhoneDeletion = koinInject(),
    onApplied: (List<DeletionTarget>) -> Unit,
): (List<DeletionTarget>) -> Unit {
    val context = LocalContext.current
    val origin = rememberSaveable { UUID.randomUUID().toString() }
    val apply by rememberUpdatedState(onApplied)
    DisposableEffect(deletion, origin) {
        onDispose(deletion.observe(origin) { apply(it) })
    }
    return { targets ->
        if (targets.isNotEmpty() && !deletion.start(targets, mode, origin) { context.offerMediaAccessOnce() }) {
            Toast.makeText(context, R.string.copy_busy, Toast.LENGTH_LONG).show()
        }
    }
}

/** Activity results belong to the session, even when the originating route has been popped. */
@Composable
internal fun PhoneDeletionHost(deletion: PhoneDeletion = koinInject()) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    rememberSaveable(saver = Saver<PhoneDeletion, String>(
        save = { it.state.value?.let { batch -> Json.encodeToString(batch) } },
        restore = { deletion.apply { restore(Json.decodeFromString<PendingDeletion>(it)) } },
    )) { deletion }
    val pending by deletion.state.collectAsState()
    val settings =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            deletion.continueAfterAccess()
        }
    val mediaStore =
        rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            deletion.onDeletionResult(confirmed = it.resultCode == Activity.RESULT_OK)
        }

    pending?.let { batch ->
        when (batch.step) {
            DeletionStep.OfferAccess -> MediaManagementAccessDialog(
                onDismiss = deletion::cancel,
                onOpenSettings = {
                    deletion.openSettings()
                    try {
                        settings.launch(context.mediaAccessIntent())
                    } catch (_: ActivityNotFoundException) {
                        deletion.continueAfterAccess()
                    }
                },
                onContinue = deletion::continueAfterAccess,
            )

            DeletionStep.Verify -> VerifyPhoneCopiesEffect(batch, deletion)

            DeletionStep.RequestDeletion -> LaunchedEffect(batch) {
                deletion.requestDeletion(
                    batch,
                    foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
                    canManage = MediaStore.canManageMedia(context),
                ) { targets ->
                    val request = context.mediaStoreRequest(batch.mode, targets)
                    if (request == null) deletion.cancel() else mediaStore.launch(request)
                }
            }

            DeletionStep.AwaitConfirmation, DeletionStep.WaitingForSettings, DeletionStep.WaitingForDeletion -> Unit
        }
    }
}

@Composable
private fun VerifyPhoneCopiesEffect(
    batch: PendingDeletion,
    deletion: PhoneDeletion,
    verification: PhoneCopyVerification = koinInject(),
) {
    LaunchedEffect(batch) {
        val result = verification.verify(batch.current, batch.verified, batch::report)
        ensureActive()
        deletion.onVerificationResult(batch, result)
    }
}

private fun Context.offerMediaAccessOnce(): Boolean {
    if (MediaStore.canManageMedia(this)) return false
    val preferences = getSharedPreferences(MEDIA_MANAGEMENT_PREFERENCES, Context.MODE_PRIVATE)
    if (preferences.getBoolean(MEDIA_MANAGEMENT_OFFERED, false)) return false
    preferences.edit().putBoolean(MEDIA_MANAGEMENT_OFFERED, true).apply()
    return true
}

private fun Context.mediaAccessIntent() =
    Intent(
        Settings.ACTION_REQUEST_MANAGE_MEDIA,
        Uri.parse("package:$packageName"),
    )

private fun Context.mediaStoreRequest(
    mode: PhoneDeletionMode,
    targets: List<DeletionTarget>,
): IntentSenderRequest? {
    val uris = targets.requestUris.map(Uri::parse)
    val intent = try {
        when (mode) {
            PhoneDeletionMode.Trash -> MediaStore.createTrashRequest(contentResolver, uris, true)
            PhoneDeletionMode.Permanent -> MediaStore.createDeleteRequest(contentResolver, uris)
        }
    } catch (_: IllegalArgumentException) {
        val text = when (mode) {
            PhoneDeletionMode.Trash -> R.string.delete_phone_failed
            PhoneDeletionMode.Permanent -> R.string.free_space_delete_failed
        }
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
        return null
    }
    return IntentSenderRequest.Builder(intent.intentSender).build()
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
