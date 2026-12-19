package com.syrok0010.nextgallery.app.ui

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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.feature.collection.MediaGridPanel
import com.syrok0010.nextgallery.feature.collection.MediaGridGrouping
import com.syrok0010.nextgallery.feature.collection.MediaGridTileStyle
import com.syrok0010.nextgallery.feature.collection.MediaGridZoomLevel
import com.syrok0010.nextgallery.feature.collection.MediaSlot
import com.syrok0010.nextgallery.feature.collection.MediaSlotKey
import com.syrok0010.nextgallery.feature.collection.SelectionAction
import com.syrok0010.nextgallery.feature.collection.SelectionActionBar
import com.syrok0010.nextgallery.feature.collection.rememberMediaSelection
import com.syrok0010.nextgallery.feature.deletion.FreeSpaceSelection
import com.syrok0010.nextgallery.feature.deletion.FreeSpaceSort
import com.syrok0010.nextgallery.feature.deletion.MEDIA_MANAGEMENT_PREFERENCES
import com.syrok0010.nextgallery.feature.deletion.MediaDeletionRepository
import com.syrok0010.nextgallery.feature.deletion.freeSpaceDeleteChunks
import com.syrok0010.nextgallery.feature.deletion.freeSpaceDateEpochSeconds
import com.syrok0010.nextgallery.feature.deletion.sortFreeSpaceCandidates
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.core.ui.rememberDateFormatter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.koin.compose.koinInject

@Composable
internal fun FreeSpaceScreen(
    onRefresh: () -> Unit,
    library: MediaLibraryIndex = koinInject(),
    deletion: MediaDeletionRepository = koinInject(),
) {
    val items by library.state.collectAsStateWithLifecycle()
    val operations = rememberOperationStatus()
    var sortName by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf(FreeSpaceSort.SizeDescending.name)
    }
    val sort = remember(sortName) { FreeSpaceSort.valueOf(sortName) }
    val candidates = remember(items, sort) { sortFreeSpaceCandidates(items.values, sort) }
    val slots = remember(candidates) { candidates.toFreeSpaceSlots() }
    val selection = rememberMediaSelection()
    val selectedItems = remember(candidates, selection.selectedIds) {
        candidates.filter { it.mediaId in selection.selectedIds }
    }
    val selected = remember(selectedItems) { FreeSpaceSelection(selectedItems) }
    val delete = rememberFreeSpaceDeleteAction(deletion) { ids ->
        selection.remove(ids.map(::MediaId).toSet())
    }
    val deleteAction = SelectionAction(
        icon = rememberVectorPainter(Icons.Default.Delete),
        label = stringResource(R.string.free_space_action, selected.sizeBytes.formatBytes()),
        isPrimary = true,
        isDestructive = true,
    ) { selectedForDelete, _ -> delete(selectedForDelete) }
    val dateFormatter = rememberDateFormatter(R.string.free_space_date_pattern)
    val tileStyle = remember(dateFormatter) { FreeSpaceTileStyle(dateFormatter) }
    val grouping = if (sort == FreeSpaceSort.SizeDescending) {
        MediaGridGrouping.None
    } else {
        MediaGridGrouping.Days
    }
    val allSelected = candidates.isNotEmpty() && candidates.all { selection.isSelected(it.mediaId) }

    LibraryScreenScaffold(
        destination = TopLevelDestination.Photos,
        isSubscreen = true,
        title = stringResource(R.string.free_space_title),
        onRefresh = onRefresh,
        operations = operations,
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
                    FreeSpaceSummary(candidates)
                    FreeSpaceSortChips(sort = sort, onSort = { sortName = it.name })
                }
                Box(Modifier.weight(1f)) {
                    MediaGridPanel(
                        slots = slots,
                        emptyContent = { FreeSpaceEmptyState() },
                        revealMediaId = null,
                        onMediaRevealed = {},
                        registerTimelineTile = { _, _ -> {} },
                        onSelect = { selection.select(it.mediaId) },
                        selection = selection,
                        tileStyle = tileStyle,
                        groupingOverride = grouping,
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
private fun FreeSpaceSummary(candidates: List<MediaItem>) {
    val total = candidates.sumOf { it.localCopy?.sizeBytes ?: 0L }.formatBytes()
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = androidx.compose.ui.res.painterResource(R.drawable.ic_cloud_done),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.size(5.dp))
            Text(
                stringResource(R.string.free_space_cloud_copy),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.weight(1f))
            Text(
                "${stringResource(R.string.free_space_available)}: $total (${candidates.size})",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun FreeSpaceSortChips(sort: FreeSpaceSort, onSort: (FreeSpaceSort) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FreeSpaceSort.entries.forEach { option ->
            Surface(
                onClick = { onSort(option) },
                shape = RoundedCornerShape(8.dp),
                color = if (option == sort) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    Color.Transparent
                },
                contentColor = if (option == sort) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Row(
                    Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (option == sort) {
                        Icon(Icons.Default.Check, null, Modifier.size(13.dp))
                        Spacer(Modifier.size(3.dp))
                    }
                    Text(stringResource(option.label), style = MaterialTheme.typography.labelMedium)
                }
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

private class FreeSpaceTileStyle(
    private val dateFormatter: DateTimeFormatter,
) : MediaGridTileStyle {
    override fun showBadges(zoomLevel: MediaGridZoomLevel): Boolean = false

    @Composable
    override fun Footer(item: MediaItem) = FreeSpaceTileFooter(item, dateFormatter)
}

@Composable
private fun FreeSpaceTileFooter(item: MediaItem, dateFormatter: DateTimeFormatter) {
    val local = item.localCopy ?: return
    Column(
        Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .8f))),
            )
            .padding(start = 6.dp, end = 6.dp, top = 18.dp, bottom = 5.dp),
    ) {
        Text(local.sizeBytes.formatBytes(), color = Color.White, style = MaterialTheme.typography.labelMedium)
        Text(
            item.freeSpaceDateEpochSeconds().formatDate(dateFormatter),
            color = Color.White.copy(alpha = .9f),
            style = MaterialTheme.typography.labelSmall,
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

private val FreeSpaceSort.label: Int
    get() = when (this) {
        FreeSpaceSort.SizeDescending -> R.string.free_space_sort_size
        FreeSpaceSort.DateOldest -> R.string.free_space_sort_oldest
        FreeSpaceSort.DateNewest -> R.string.free_space_sort_newest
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

@Serializable
private data class FreeSpacePending(
    val chunks: List<com.syrok0010.nextgallery.feature.deletion.DeletionTargets>,
    val index: Int,
)

private val FreeSpacePendingSaver = Saver<FreeSpacePending?, String>(
    save = { it?.let(Json::encodeToString) },
    restore = { Json.decodeFromString(it) },
)

@Composable
private fun rememberFreeSpaceDeleteAction(
    deletion: MediaDeletionRepository,
    onConfirmed: (Set<String>) -> Unit,
): (List<MediaItem>) -> Unit {
    val context = androidx.compose.ui.platform.LocalContext.current
    var pending by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = FreeSpacePendingSaver) {
        mutableStateOf<FreeSpacePending?>(null)
    }
    var accessDialog by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var awaitingAccess by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }

    fun start(request: FreeSpacePending) {
        pending = request
        accessDialog = false
    }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val request = pending ?: return@rememberLauncherForActivityResult
        if (result.resultCode != Activity.RESULT_OK) {
            pending = null
            return@rememberLauncherForActivityResult
        }
        val chunk = request.chunks[request.index]
        deletion.deleteLocalCopies(chunk)
        onConfirmed(chunk.mediaIds.toSet())
        val next = request.index + 1
        pending = if (next >= request.chunks.size) null else request.copy(index = next)
    }
    val accessLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        awaitingAccess = false
        pending?.let(::start)
    }

    LaunchedEffect(pending, accessDialog, awaitingAccess) {
        val request = pending ?: return@LaunchedEffect
        if (accessDialog || awaitingAccess) return@LaunchedEffect
        if (!launchDeleteRequest(context, launcher, request)) {
            pending = null
            Toast.makeText(context, R.string.free_space_delete_failed, Toast.LENGTH_LONG).show()
        }
    }

    if (accessDialog) {
        AlertDialog(
            onDismissRequest = { accessDialog = false; pending = null },
            title = { Text(stringResource(R.string.free_space_access_title)) },
            text = { Text(stringResource(R.string.free_space_access_message)) },
            confirmButton = {
                TextButton(onClick = {
                    accessDialog = false
                    val request = pending ?: return@TextButton
                    awaitingAccess = true
                    try {
                        accessLauncher.launch(
                            Intent(
                                Settings.ACTION_REQUEST_MANAGE_MEDIA,
                                Uri.parse("package:${context.packageName}"),
                            ),
                        )
                    } catch (_: ActivityNotFoundException) {
                        awaitingAccess = false
                        start(request)
                    }
                }) { Text(stringResource(R.string.delete_media_access_settings)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    accessDialog = false
                    pending?.let(::start)
                }) { Text(stringResource(R.string.free_space_access_continue)) }
            },
        )
    }

    return { items ->
        if (pending == null && items.isNotEmpty()) {
            val chunks = freeSpaceDeleteChunks(items)
            if (chunks.isNotEmpty()) {
                val request = FreeSpacePending(chunks, 0)
                val preferences = context.getSharedPreferences(
                    MEDIA_MANAGEMENT_PREFERENCES,
                    Context.MODE_PRIVATE,
                )
                if (!MediaStore.canManageMedia(context) &&
                    !preferences.getBoolean(FREE_SPACE_MANAGEMENT_OFFERED, false)
                ) {
                    preferences.edit().putBoolean(FREE_SPACE_MANAGEMENT_OFFERED, true).apply()
                    pending = request
                    accessDialog = true
                } else {
                    start(request)
                }
            }
        }
    }
}

private fun launchDeleteRequest(
    context: Context,
    launcher: androidx.activity.result.ActivityResultLauncher<IntentSenderRequest>,
    request: FreeSpacePending,
): Boolean {
    return try {
        val intent = MediaStore.createDeleteRequest(
            context.contentResolver,
            request.chunks[request.index].contentUris.map(Uri::parse),
        )
        launcher.launch(IntentSenderRequest.Builder(intent.intentSender).build())
        true
    } catch (_: IllegalArgumentException) {
        false
    }
}

private const val FREE_SPACE_MANAGEMENT_OFFERED = "free_space_manage_media_offered"
