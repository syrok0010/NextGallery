package com.syrok0010.nextgallery.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.feature.collection.MediaGridPanel
import com.syrok0010.nextgallery.feature.collection.StandaloneGridHost
import com.syrok0010.nextgallery.feature.collection.MediaGridGrouping
import com.syrok0010.nextgallery.feature.collection.MediaGridGroupingPolicy
import com.syrok0010.nextgallery.feature.collection.MediaGridPresentation
import com.syrok0010.nextgallery.feature.collection.MediaGridZoomRange
import com.syrok0010.nextgallery.feature.collection.MediaTileContent
import com.syrok0010.nextgallery.feature.collection.MediaTileContentFactory
import com.syrok0010.nextgallery.feature.collection.MediaTileMode
import com.syrok0010.nextgallery.feature.collection.MediaSlot
import com.syrok0010.nextgallery.feature.collection.MediaSlotKey
import com.syrok0010.nextgallery.feature.collection.SelectionAction
import com.syrok0010.nextgallery.feature.collection.SelectionActionBar
import com.syrok0010.nextgallery.feature.collection.rememberMediaSelection
import com.syrok0010.nextgallery.feature.deletion.FreeSpaceSelection
import com.syrok0010.nextgallery.feature.deletion.FreeSpaceSort
import com.syrok0010.nextgallery.feature.deletion.MediaDeletionRepository
import com.syrok0010.nextgallery.feature.deletion.freeSpaceDateEpochSeconds
import com.syrok0010.nextgallery.feature.deletion.freeSpaceDeleteChunks
import com.syrok0010.nextgallery.feature.deletion.PhoneDeletionMode
import com.syrok0010.nextgallery.feature.deletion.rememberPhoneDeletionAction
import com.syrok0010.nextgallery.feature.deletion.sortFreeSpaceCandidates
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.core.ui.rememberDateFormatter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.koin.compose.koinInject

@Composable
internal fun FreeSpaceScreen(
    onRefresh: () -> Unit,
    library: MediaLibraryIndex = koinInject(),
    deletion: MediaDeletionRepository = koinInject(),
) {
    val items by library.state.collectAsStateWithLifecycle()
    var sort by rememberSaveable { mutableStateOf(FreeSpaceSort.SizeDescending) }
    val candidates = remember(items, sort) { sortFreeSpaceCandidates(items.values, sort) }
    val totalBytes = remember(candidates) { candidates.sumOf { it.localCopy?.sizeBytes ?: 0L } }
    val slots = remember(candidates) { candidates.toFreeSpaceSlots() }
    val selection = rememberMediaSelection()
    val selectedItems = remember(candidates, selection.selectedIds) {
        candidates.filter { it.mediaId in selection.selectedIds }
    }
    val selected = remember(selectedItems) { FreeSpaceSelection(selectedItems) }
    val delete = rememberPhoneDeletionAction(
        mode = PhoneDeletionMode.Permanent,
        onConfirmed = { targets ->
            deletion.deleteLocalCopies(targets)
            selection.remove(targets.mediaIds.map(::MediaId).toSet())
        },
        onStarted = {},
    )
    val deleteAction = SelectionAction(
        icon = rememberVectorPainter(Icons.Default.Delete),
        label = stringResource(R.string.free_space_action, selected.sizeBytes.formatBytes()),
        isPrimary = true,
        isDestructive = true,
    ) { selectedForDelete, _ ->
        delete(freeSpaceDeleteChunks(selectedForDelete))
    }
    val dateFormatter = rememberDateFormatter(R.string.free_space_date_pattern)
    val presentation = remember(dateFormatter, sort) {
        val grouping = if (sort == FreeSpaceSort.SizeDescending) {
            MediaGridGrouping.None
        } else {
            MediaGridGrouping.Days
        }
        MediaGridPresentation(
            zoomRange = MediaGridZoomRange.UpToFourColumns,
            groupingPolicy = MediaGridGroupingPolicy { grouping },
            tileContentFactory = FreeSpaceTileContentFactory(
                dateFormatter = dateFormatter,
                showDateOnTile = sort == FreeSpaceSort.SizeDescending,
            ),
        )
    }
    val allSelected = candidates.isNotEmpty() && candidates.all { selection.isSelected(it.mediaId) }

    LibraryScreenScaffold(
        destination = TopLevelDestination.Photos,
        isSubscreen = true,
        title = stringResource(R.string.free_space_title),
        onRefresh = onRefresh,
        titleAction = if (candidates.isNotEmpty()) {
            {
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
                        host = remember(selection) { StandaloneGridHost(selection) },
                        presentation = presentation,
                    )
                }
            }
            if (selection.active) {
                SelectionActionBar(
                    selectedCount = selectedItems.size,
                    onCancel = selection::clear,
                    actions = listOf(deleteAction),
                    onPerform = { it.perform(selectedItems, selection::clear) },
                    selectedItems = selectedItems,
                )
            }
        }
    }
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
            Text(stringResource(R.string.free_space_empty_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.size(4.dp))
            Text(
                stringResource(R.string.free_space_empty_message),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

private class FreeSpaceTileContentFactory(
    private val dateFormatter: DateTimeFormatter,
    private val showDateOnTile: Boolean,
) : MediaTileContentFactory {
    override fun create(item: MediaItem, mode: MediaTileMode): MediaTileContent {
        val local = item.localCopy ?: return MediaTileContent()
        return MediaTileContent(
            primaryText = local.sizeBytes.formatBytes(),
            secondaryText = item.freeSpaceDateEpochSeconds()
                .formatDate(dateFormatter)
                .takeIf { showDateOnTile },
        )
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

private fun Long?.formatDate(formatter: DateTimeFormatter): String =
    this?.let {
        Instant.ofEpochSecond(it).atZone(ZoneId.systemDefault()).toLocalDate().format(formatter)
    } ?: "—"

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
