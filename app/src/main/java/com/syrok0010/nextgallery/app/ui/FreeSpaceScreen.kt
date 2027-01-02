package com.syrok0010.nextgallery.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.core.ui.rememberDateFormatter
import com.syrok0010.nextgallery.feature.collection.MediaGridConfig
import com.syrok0010.nextgallery.feature.collection.MediaGridPanel
import com.syrok0010.nextgallery.feature.collection.MediaGridZoomRange
import com.syrok0010.nextgallery.feature.collection.MediaSelection
import com.syrok0010.nextgallery.feature.collection.MediaSlot
import com.syrok0010.nextgallery.feature.collection.MediaSlotKey
import com.syrok0010.nextgallery.feature.collection.MediaTileFooterText
import com.syrok0010.nextgallery.feature.collection.rememberMediaSelection
import com.syrok0010.nextgallery.feature.deletion.FreeSpaceSelection
import com.syrok0010.nextgallery.feature.deletion.FreeSpaceSort
import com.syrok0010.nextgallery.feature.deletion.MediaDeletionRepository
import com.syrok0010.nextgallery.feature.deletion.PhoneDeletionMode
import com.syrok0010.nextgallery.feature.deletion.freeSpaceDeletionTargets
import com.syrok0010.nextgallery.feature.deletion.mediaIds
import com.syrok0010.nextgallery.feature.deletion.rememberPhoneDeletionAction
import com.syrok0010.nextgallery.feature.deletion.sortFreeSpaceCandidates
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import java.util.Locale
import org.koin.compose.koinInject

@Composable
internal fun FreeSpaceScreen(
    onRefresh: () -> Unit,
    library: MediaLibraryIndex = koinInject(),
    deletion: MediaDeletionRepository = koinInject(),
) {
    val localItems by library.localItems.collectAsStateWithLifecycle(library.current.localItems)
    var sort by rememberSaveable { mutableStateOf(FreeSpaceSort.SizeDescending) }
    val candidates = remember(localItems, sort) { sortFreeSpaceCandidates(localItems, sort) }
    val totalBytes = remember(candidates) { candidates.sumOf { it.localCopy?.sizeBytes ?: 0L } }
    val slots = remember(candidates) { candidates.toFreeSpaceSlots() }
    val selection = rememberMediaSelection()
    val delete = rememberPhoneDeletionAction(PhoneDeletionMode.Permanent) { targets ->
        deletion.deleteLocalCopies(targets)
        selection.remove(targets.mediaIds.toSet())
    }
    val dateFormatter = rememberDateFormatter(R.string.free_space_date_pattern)
    val gridConfig = remember(dateFormatter, sort) {
        val showDateOnTile = sort == FreeSpaceSort.SizeDescending
        MediaGridConfig(
            zoomRange = MediaGridZoomRange.UpToFourColumns,
            grouped = !showDateOnTile,
            showCopyBadges = false,
            showVideoBadge = true,
            tileFooter = { item ->
                item.localCopy?.let { local ->
                    MediaTileFooterText(
                        primary = local.sizeBytes.formatBytes(),
                        secondary = if (showDateOnTile) item.day.format(dateFormatter) else null,
                    )
                }
            },
        )
    }

    LibraryScreenScaffold(
        destination = TopLevelDestination.Photos,
        isSubscreen = true,
        title = stringResource(R.string.free_space_title),
        onRefresh = onRefresh,
        titleAction = if (candidates.isNotEmpty()) {
            { FreeSpaceSelectAllAction(candidates = candidates, selection = selection) }
        } else {
            null
        },
    ) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                if (candidates.isNotEmpty()) {
                    FreeSpaceSummary(
                        sizeBytes = totalBytes,
                        count = candidates.size,
                        sort = sort,
                        onSort = { sort = it },
                    )
                }
                Box(Modifier.weight(1f)) {
                    MediaGridPanel(
                        slots = slots,
                        emptyContent = { FreeSpaceEmptyState() },
                        selection = selection,
                        config = gridConfig,
                    )
                }
            }
            FreeSpaceSelectionOverlay(
                candidates = candidates,
                selection = selection,
                onConfirm = { delete(freeSpaceDeletionTargets(it)) },
            )
        }
    }
}

@Composable
private fun FreeSpaceSelectAllAction(candidates: List<MediaItem>, selection: MediaSelection) {
    val allSelected by remember(candidates, selection) {
        derivedStateOf {
            candidates.isNotEmpty() && candidates.all { selection.isSelected(it.mediaId) }
        }
    }
    TextButton(
        onClick = {
            if (allSelected) {
                selection.clear()
            } else {
                selection.replace(candidates.mapTo(linkedSetOf(), MediaItem::mediaId))
            }
        },
        contentPadding = PaddingValues(horizontal = 8.dp),
    ) {
        Text(
            stringResource(
                if (allSelected) R.string.free_space_clear_all else R.string.free_space_select_all,
            ),
        )
    }
}

@Composable
private fun BoxScope.FreeSpaceSelectionOverlay(
    candidates: List<MediaItem>,
    selection: MediaSelection,
    onConfirm: (List<MediaItem>) -> Unit,
) {
    if (!selection.active) return
    val selected by remember(candidates, selection) {
        derivedStateOf {
            FreeSpaceSelection(candidates.filter { selection.isSelected(it.mediaId) })
        }
    }
    FreeSpaceSelectionBar(
        selected = selected,
        onCancel = selection::clear,
        onConfirm = onConfirm,
    )
}

@Composable
private fun FreeSpaceEmptyState() {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                Icons.Default.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(34.dp),
            )
            Spacer(Modifier.size(10.dp))
            Text(
                stringResource(R.string.free_space_empty_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.size(4.dp))
            Text(
                stringResource(R.string.free_space_empty_message),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

private fun List<MediaItem>.toFreeSpaceSlots(): List<MediaSlot> {
    val counts = mutableMapOf<Int, Int>()
    return map { item ->
        val index = counts.getOrDefault(item.dayId, 0)
        counts[item.dayId] = index + 1
        MediaSlot(MediaSlotKey(item.dayId, index), item.dayId, index, item)
    }
}

internal fun Long.formatBytes(): String {
    if (this < 1_000L) return "$this B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = toDouble()
    var unit = 0
    while (value >= 1_000 && unit < units.lastIndex) {
        value /= 1_000
        unit++
    }
    return String.format(Locale.getDefault(), "%.1f %s", value, units[unit])
}
