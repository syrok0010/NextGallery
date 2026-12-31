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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.syrok0010.nextgallery.R
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import org.koin.compose.koinInject

internal enum class PhoneDeletionMode { Trash, Permanent }

internal const val MEDIA_MANAGEMENT_PREFERENCES = "deletion_permissions"
internal const val MEDIA_MANAGEMENT_OFFERED = "manage_media_offered"

@Composable
internal fun rememberPhoneDeletionAction(
    mode: PhoneDeletionMode,
    onConfirmed: (List<DeletionTarget>) -> Unit,
): (List<DeletionTarget>) -> Unit {
    val context = LocalContext.current
    val deletion = rememberPhoneDeletion(mode, onConfirmed)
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
                deletion.requestDeletion(batch) { targets ->
                    val request = context.mediaStoreRequest(mode, targets)
                    if (request == null) deletion.cancel() else mediaStore.launch(request)
                }
            }

            DeletionStep.WaitingForSettings, DeletionStep.WaitingForDeletion -> Unit
        }
    }

    return { targets -> deletion.start(targets) { context.offerMediaAccessOnce() } }
}

@Composable
private fun rememberPhoneDeletion(
    mode: PhoneDeletionMode,
    onConfirmed: (List<DeletionTarget>) -> Unit,
): PhoneDeletion {
    val context = LocalContext.current
    val confirm by rememberUpdatedState(onConfirmed)
    fun create(restored: PendingDeletion? = null) =
        PhoneDeletion(
            restored,
            onNotice = context::showDeletionNotice,
            onConfirmed = { confirm(it) },
        )

    val saver = Saver<PhoneDeletion, String>(
        save = { deletion -> deletion.state.value?.let { Json.encodeToString(it) } },
        restore = { create(Json.decodeFromString<PendingDeletion>(it)) },
    )
    return rememberSaveable(mode, saver = saver) { create() }
}

@Composable
private fun VerifyPhoneCopiesEffect(
    batch: PendingDeletion,
    deletion: PhoneDeletion,
    verification: PhoneCopyVerification = koinInject(),
) {
    val total = remember(batch) { batch.current.count { it.requiresVerification } }
    var progress by remember(batch) { mutableIntStateOf(1) }
    LaunchedEffect(batch) {
        val result = verification.verify(batch.current) { progress = it }
        ensureActive()
        deletion.onVerificationResult(batch, result)
    }
    PhoneVerificationDialog(progress, total, onCancel = deletion::cancel)
}

private fun Context.showDeletionNotice(notice: DeletionNotice) {
    val text = when (notice) {
        DeletionNotice.VerificationUnavailable -> getString(
            R.string.delete_verification_unavailable,
        )

        is DeletionNotice.Skipped -> skippedCopiesMessage(notice.copies)
    }
    Toast.makeText(this, text, Toast.LENGTH_LONG).show()
}

internal fun Context.skippedCopiesMessage(copies: SkippedCopies): String = with(copies) {
    when {
        redacted == total -> getString(R.string.delete_verification_redacted, total)
        redacted > 0 -> getString(R.string.delete_verification_mixed, total, redacted)
        different == total -> getString(R.string.delete_verification_different, total)
        unreadable == total -> getString(R.string.delete_verification_original_unavailable, total)
        else -> getString(R.string.delete_verification_skipped, total)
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
private fun PhoneVerificationDialog(current: Int, total: Int, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        icon = { CircularProgressIndicator() },
        title = { Text(stringResource(R.string.delete_verifying)) },
        text = { Text(stringResource(R.string.delete_verifying_count, current, total)) },
        confirmButton = {
            TextButton(onClick = onCancel) { Text(stringResource(android.R.string.cancel)) }
        },
    )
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
