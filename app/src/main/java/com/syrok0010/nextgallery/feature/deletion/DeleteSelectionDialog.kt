package com.syrok0010.nextgallery.feature.deletion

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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.syrok0010.nextgallery.R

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
