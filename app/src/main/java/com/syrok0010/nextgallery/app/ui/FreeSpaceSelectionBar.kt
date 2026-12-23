package com.syrok0010.nextgallery.app.ui

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.stringResource
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.feature.collection.SelectionAction
import com.syrok0010.nextgallery.feature.collection.SelectionActionBar
import com.syrok0010.nextgallery.feature.deletion.FreeSpaceSelection

@Composable
internal fun BoxScope.FreeSpaceSelectionBar(
    selected: FreeSpaceSelection,
    onCancel: () -> Unit,
    onConfirm: (List<MediaItem>) -> Unit,
) {
    var confirming by rememberSaveable(selected) { mutableStateOf(false) }
    val size = selected.sizeBytes.formatBytes()
    val action = SelectionAction(
        icon = rememberVectorPainter(Icons.Default.Delete),
        label = stringResource(R.string.free_space_action, size),
        isPrimary = true,
        isDestructive = true,
    ) { _, _ -> confirming = true }
    SelectionActionBar(
        selectedCount = selected.count,
        onCancel = onCancel,
        actions = listOf(action),
        onPerform = { it.perform(selected.items, onCancel) },
        selectedItems = selected.items,
    )

    if (confirming && selected.count > 0) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.free_space_confirm_title, size)) },
            text = { Text(stringResource(R.string.free_space_confirm_message, selected.count)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (confirming) {
                            confirming = false
                            onConfirm(selected.items)
                        }
                    },
                ) {
                    Text(
                        stringResource(R.string.free_space_confirm),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }) {
                    Text(stringResource(R.string.album_add_cancel))
                }
            },
        )
    }
}
