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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.core.ui.rememberDateFormatter
import com.syrok0010.nextgallery.feature.deletion.FreeSpaceSort
import com.syrok0010.nextgallery.feature.deletion.FreeSpaceSelection
import com.syrok0010.nextgallery.feature.deletion.MediaDeletionRepository
import com.syrok0010.nextgallery.feature.deletion.MEDIA_MANAGEMENT_PREFERENCES
import com.syrok0010.nextgallery.feature.deletion.freeSpaceDeleteChunks
import com.syrok0010.nextgallery.feature.deletion.freeSpaceDateEpochSeconds
import com.syrok0010.nextgallery.feature.deletion.sortFreeSpaceCandidates
import com.syrok0010.nextgallery.feature.images.MediaAssetImage
import com.syrok0010.nextgallery.feature.images.MediaImagePurpose
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import java.time.Instant
import java.time.YearMonth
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
    var sortName by rememberSaveable { mutableStateOf(FreeSpaceSort.SizeDescending.name) }
    val sort = remember(sortName) { FreeSpaceSort.valueOf(sortName) }
    var selectedIds by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var confirm by remember { mutableStateOf(false) }
    val candidates = remember(items, sort) {
        sortFreeSpaceCandidates(items.values, sort)
    }
    val selectedItems = remember(candidates, selectedIds) {
        candidates.filter { it.mediaId.value in selectedIds }
    }
    val selected = remember(selectedItems) { FreeSpaceSelection(selectedItems) }
    val monthFormatter = remember { DateTimeFormatter.ofPattern("LLLL yyyy", Locale.getDefault()) }
    val monthGroups = remember(candidates, sort) {
        candidates.groupBy { item ->
            val date = item.freeSpaceDateEpochSeconds()?.let {
                Instant.ofEpochSecond(it).atZone(ZoneId.systemDefault()).toLocalDate()
            }
            date?.let(YearMonth::from)
        }.entries.map { (month, grouped) ->
            FreeSpaceMonthGroup(
                label = month?.atDay(1)?.format(monthFormatter) ?: "—",
                items = grouped,
            )
        }
    }
    val delete = rememberFreeSpaceDeleteAction(
        deletion = deletion,
        onConfirmed = { ids -> selectedIds = selectedIds - ids },
    )
    val dateFormatter = rememberDateFormatter(R.string.free_space_date_pattern)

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
                        selectedIds = if (selectedIds.size == candidates.size) {
                            emptyList()
                        } else {
                            candidates.map { it.mediaId.value }
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text(
                        stringResource(
                            if (selectedIds.size == candidates.size) {
                                R.string.free_space_clear_all
                            } else {
                                R.string.free_space_select_all
                            },
                        ),
                    )
                }
            }
        } else {
            null
        },
    ) {
        Box(Modifier.fillMaxSize()) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(bottom = if (selected.count > 0) 126.dp else 0.dp),
            ) {
                if (candidates.isNotEmpty()) {
                    FreeSpaceSummary(candidates)
                    FreeSpaceSortChips(sort = sort, onSort = { sortName = it.name })
                }
                if (candidates.isEmpty()) {
                    FreeSpaceEmptyState()
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        if (sort == FreeSpaceSort.SizeDescending) {
                            items(candidates, key = { it.mediaId.value }) { item ->
                                FreeSpaceTile(
                                    item = item,
                                    selected = item.mediaId.value in selectedIds,
                                    dateFormatter = dateFormatter,
                                    onClick = { selectedIds = selectedIds.toggle(item.mediaId.value) },
                                )
                            }
                        } else {
                            monthGroups.forEach { group ->
                                item(
                                    key = "month:${group.label}",
                                    span = { GridItemSpan(maxLineSpan) },
                                ) {
                                    Text(
                                        group.label,
                                        style = MaterialTheme.typography.titleSmall,
                                        modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
                                    )
                                }
                                items(group.items, key = { it.mediaId.value }) { item ->
                                    FreeSpaceTile(
                                        item = item,
                                        selected = item.mediaId.value in selectedIds,
                                        dateFormatter = dateFormatter,
                                        onClick = { selectedIds = selectedIds.toggle(item.mediaId.value) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (selected.count > 0) {
                FreeSpaceSelectionBar(
                    selected = selected.items,
                    sizeBytes = selected.sizeBytes,
                    onClick = { confirm = true },
                )
            }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.free_space_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.free_space_confirm_message,
                        selected.sizeBytes.formatBytes(),
                        selected.count,
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    delete(selected.items)
                }) { Text(stringResource(R.string.free_space_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) {
                    Text(stringResource(R.string.album_add_cancel))
                }
            },
        )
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
                painterResource(R.drawable.ic_cloud_done),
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
                text = "${stringResource(R.string.free_space_available)}: $total (${candidates.size})",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun FreeSpaceSortChips(
    sort: FreeSpaceSort,
    onSort: (FreeSpaceSort) -> Unit,
) {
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
    Box(
        Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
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

@Composable
internal fun FreeSpaceToolbar(
    sort: FreeSpaceSort,
    count: Int,
    allSelected: Boolean,
    onSort: (FreeSpaceSort) -> Unit,
    onSelectAll: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        OutlinedButton(onClick = onSelectAll, enabled = count > 0) {
            if (allSelected) Icon(Icons.Default.Check, contentDescription = null)
            Spacer(Modifier.size(4.dp))
            Text(stringResource(if (allSelected) R.string.free_space_clear_all else R.string.free_space_select_all))
        }
        Box {
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.free_space_sort))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                FreeSpaceSort.entries.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(stringResource(option.label)) },
                        onClick = { menu = false; onSort(option) },
                        trailingIcon = if (option == sort) {
                            { Icon(Icons.Default.Check, contentDescription = null) }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun FreeSpaceTile(
    item: MediaItem,
    selected: Boolean,
    dateFormatter: DateTimeFormatter,
    onClick: () -> Unit,
) {
    val local = requireNotNull(item.localCopy)
    val tileShape = RoundedCornerShape(4.dp)
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(tileShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(onClick = onClick),
    ) {
        MediaAssetImage(
            item = item,
            purpose = MediaImagePurpose.TimelineThumbnail,
            contentDescription = item.displayName,
            modifier = Modifier
                .fillMaxSize()
                .then(if (selected) Modifier.padding(7.dp) else Modifier)
                .clip(if (selected) RoundedCornerShape(10.dp) else tileShape),
            contentScale = ContentScale.Crop,
        )
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(52.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = .8f)),
                    ),
                )
                .padding(start = 6.dp, end = 6.dp, bottom = 5.dp),
            contentAlignment = Alignment.BottomStart,
        ) {
            Column {
                Text(
                    local.sizeBytes.formatBytes(),
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                )
                Text(
                    item.freeSpaceDateEpochSeconds().formatDate(dateFormatter),
                    color = Color.White.copy(alpha = .9f),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
        if (item.isVideo) {
            Surface(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(5.dp),
                shape = CircleShape,
                color = Color.Black.copy(alpha = .62f),
                contentColor = Color.White,
            ) {
                Text(
                    text = "▶ ${item.videoDurationSeconds.formatDuration()}",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        Surface(
            Modifier
                .align(Alignment.TopEnd)
                .padding(5.dp)
                .size(21.dp),
            shape = CircleShape,
            color = if (selected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = .28f),
            contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else Color.White,
            border = if (selected) null else BorderStroke(2.dp, Color.White.copy(alpha = .9f)),
        ) {
            if (selected) {
                Icon(Icons.Default.Check, null, Modifier.padding(4.dp))
            }
        }
    }
}

@Composable
private fun BoxScope.FreeSpaceSelectionBar(
    selected: List<MediaItem>,
    sizeBytes: Long,
    onClick: () -> Unit,
) {
    Surface(
        Modifier
            .align(Alignment.BottomCenter)
            .padding(horizontal = 12.dp, vertical = 12.dp)
            .fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f)),
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
    ) {
        Column(
            Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FreeSpacePreviewStack(selected.take(3))
                Spacer(Modifier.size(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.free_space_selected_count, selected.size),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        stringResource(R.string.free_space_cloud_originals),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Button(
                onClick = onClick,
                modifier = Modifier.fillMaxWidth(),
                shape = CircleShape,
                contentPadding = PaddingValues(vertical = 10.dp),
            ) {
                Icon(Icons.Default.Delete, null, Modifier.size(16.dp))
                Spacer(Modifier.size(6.dp))
                Text(stringResource(R.string.free_space_action, sizeBytes.formatBytes()))
            }
        }
    }
}

@Composable
private fun FreeSpacePreviewStack(items: List<MediaItem>) {
    Row(horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
        items.forEach { item ->
            MediaAssetImage(
                item = item,
                purpose = MediaImagePurpose.TimelineThumbnail,
                contentDescription = null,
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentScale = ContentScale.Crop,
            )
        }
    }
}

private val FreeSpaceSort.label: Int
    get() = when (this) {
        FreeSpaceSort.SizeDescending -> R.string.free_space_sort_size
        FreeSpaceSort.DateOldest -> R.string.free_space_sort_oldest
        FreeSpaceSort.DateNewest -> R.string.free_space_sort_newest
    }

private fun List<String>.toggle(id: String): List<String> =
    toMutableList().also { if (!it.remove(id)) it += id }

private data class FreeSpaceMonthGroup(
    val label: String,
    val items: List<MediaItem>,
)

private fun Long?.formatDuration(): String {
    val seconds = this ?: return "—"
    return "%02d:%02d".format(seconds / 60, seconds % 60)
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
    val context = LocalContext.current
    var pending by rememberSaveable(stateSaver = FreeSpacePendingSaver) {
        mutableStateOf<FreeSpacePending?>(null)
    }
    var accessDialog by rememberSaveable { mutableStateOf(false) }
    var awaitingAccess by rememberSaveable { mutableStateOf(false) }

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
        if (next >= request.chunks.size) {
            pending = null
        } else {
            val nextRequest = request.copy(index = next)
            pending = nextRequest
        }
    }
    val accessLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        awaitingAccess = false
        pending?.let(::start)
    }

    LaunchedEffect(pending, accessDialog, awaitingAccess) {
        val request = pending
        if (request != null && !accessDialog && !awaitingAccess) {
            if (!launchDeleteRequest(context, launcher, request)) {
                pending = null
                Toast.makeText(
                    context,
                    R.string.free_space_delete_failed,
                    Toast.LENGTH_LONG,
                ).show()
            }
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
    try {
        val intent = MediaStore.createDeleteRequest(
            context.contentResolver,
            request.chunks[request.index].contentUris.map(Uri::parse),
        )
        launcher.launch(IntentSenderRequest.Builder(intent.intentSender).build())
        return true
    } catch (_: IllegalArgumentException) {
        // The local scan can race with another app deleting a MediaStore row.
        return false
    }
}

private const val FREE_SPACE_MANAGEMENT_OFFERED = "free_space_manage_media_offered"
