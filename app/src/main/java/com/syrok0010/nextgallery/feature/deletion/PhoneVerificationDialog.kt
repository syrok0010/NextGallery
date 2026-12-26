package com.syrok0010.nextgallery.feature.deletion

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.syrok0010.nextgallery.R
import kotlinx.coroutines.ensureActive
import org.koin.compose.koinInject

@Composable
internal fun PhoneVerificationDialog(
    backups: Map<String, Long>,
    onVerified: () -> Unit,
    onCancel: () -> Unit,
    verification: PhoneCopyVerification = koinInject(),
) {
    var current by rememberSaveable(backups) { mutableIntStateOf(1) }
    var failure by rememberSaveable(backups) { mutableStateOf<VerificationFailure?>(null) }
    val verified by rememberUpdatedState(onVerified)
    val blocked = failure
    if (blocked == null) {
        LaunchedEffect(backups) {
            val result = verification.check(backups) { current = it }
            ensureActive()
            if (result == null) {
                verified()
            } else {
                current = result.index
                failure = result.reason
            }
        }
        AlertDialog(
            onDismissRequest = onCancel,
            icon = { CircularProgressIndicator() },
            title = { Text(stringResource(R.string.delete_verifying)) },
            text = { Text(stringResource(R.string.delete_verifying_count, current, backups.size)) },
            confirmButton = {
                TextButton(onClick = onCancel) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    } else {
        val message = when (blocked) {
            VerificationFailure.Different -> R.string.delete_verification_different
            VerificationFailure.Changed -> R.string.delete_verification_changed
            VerificationFailure.Unavailable -> R.string.delete_verification_unavailable
        }
        AlertDialog(
            onDismissRequest = onCancel,
            title = { Text(stringResource(R.string.delete_verification_blocked)) },
            text = { Text(stringResource(message, current, backups.size)) },
            confirmButton = {
                TextButton(onClick = onCancel) { Text(stringResource(android.R.string.ok)) }
            },
        )
    }
}
