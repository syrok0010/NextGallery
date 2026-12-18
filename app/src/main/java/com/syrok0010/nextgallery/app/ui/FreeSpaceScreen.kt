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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
    var selectedIds by rememberSaveable { mutableStateOf<Set<String>>(emptySet()) }
    var confirm by remember { mutableStateOf(false) }
    val candidates = remember(items, sort) {
        sortFreeSpaceCandidates(items.values, sort)
    }
    val selectedItems = remember(candidates, selectedIds) {
        candidates.filter { it.mediaId.value in selectedIds }
    }
    val selected = remember(selectedItems) { FreeSpaceSelection(selectedItems) }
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
    ) {
        Column(Modifier.fillMaxSize()) {
            FreeSpaceSummary(candidates, selected)
            FreeSpaceToolbar(
                sort = sort,
                count = candidates.size,
                allSelected = candidates.isNotEmpty() && candidates.all {
                    it.mediaId.value in selectedIds
                },
                onSort = { sortName = it.name },
                onSelectAll = {
                    selectedIds = if (candidates.isNotEmpty() && candidates.all {
                            it.mediaId.value in selectedIds
                        }
                    ) {
                        emptySet()
                    } else {
                        candidates.mapTo(linkedSetOf()) { it.mediaId.value }
                    }
                },
            )
            if (candidates.isEmpty()) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(stringResource(R.string.free_space_empty))
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = 18.dp,
                        vertical = 4.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(candidates, key = MediaItem::mediaId) { item ->
                        FreeSpaceRow(
                            item = item,
                            selected = item.mediaId.value in selectedIds,
                            dateFormatter = dateFormatter,
                            onClick = {
                                selectedIds = selectedIds.toggle(item.mediaId.value)
                            },
                        )
                    }
                }
            }
            Button(
                onClick = { confirm = true },
                enabled = selected.count > 0,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 12.dp),
            ) {
                Icon(Icons.Default.Delete, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.free_space_action, selected.sizeBytes.formatBytes()))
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
private fun FreeSpaceSummary(
    candidates: List<MediaItem>,
    selected: FreeSpaceSelection,
) {
    val total = candidates.sumOf { it.localCopy?.sizeBytes ?: 0L }.formatBytes()
    val chosen = selected.sizeBytes.formatBytes()
    Column(
        Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(stringResource(R.string.free_space_summary, candidates.size, total))
        if (selected.count > 0) {
            Text(
                stringResource(R.string.free_space_selected_summary, selected.count, chosen),
                color = MaterialTheme.colorScheme.primary,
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
private fun FreeSpaceRow(
    item: MediaItem,
    selected: Boolean,
    dateFormatter: DateTimeFormatter,
    onClick: () -> Unit,
) {
    val local = requireNotNull(item.localCopy)
    Surface(
        onClick = onClick,
        tonalElevation = 2.dp,
        shape = MaterialTheme.shapes.medium,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = selected, onCheckedChange = { onClick() })
            MediaAssetImage(
                item = item,
                purpose = MediaImagePurpose.TimelineThumbnail,
                contentDescription = item.displayName,
                modifier = Modifier
                    .size(64.dp)
                    .clip(MaterialTheme.shapes.small),
                contentScale = ContentScale.Crop,
            )
            Column(
                Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(item.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${local.sizeBytes.formatBytes()} · ${item.freeSpaceDateEpochSeconds().formatDate(dateFormatter)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private val FreeSpaceSort.label: Int
    get() = when (this) {
        FreeSpaceSort.SizeDescending -> R.string.free_space_sort_size
        FreeSpaceSort.DateOldest -> R.string.free_space_sort_oldest
        FreeSpaceSort.DateNewest -> R.string.free_space_sort_newest
    }

private fun Set<String>.toggle(id: String): Set<String> =
    toMutableSet().also { if (!it.add(id)) it.remove(id) }

private fun Long?.formatDate(formatter: DateTimeFormatter): String =
    this?.let {
        Instant.ofEpochSecond(it).atZone(ZoneId.systemDefault()).toLocalDate().format(formatter)
    } ?: "—"

private fun Long.formatBytes(): String {
    if (this < 1_000L) return "$this B"
    val units = arrayOf("KB", "MB", "GB", "TB")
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
