package com.syrok0010.nextgallery.app.ui

import android.text.format.Formatter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.ui.asString
import com.syrok0010.nextgallery.feature.images.LocalThumbnail
import com.syrok0010.nextgallery.feature.download.MediaDownloadSource
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionCoordinator
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionMode
import com.syrok0010.nextgallery.feature.images.MediaAssetImage
import com.syrok0010.nextgallery.feature.images.MediaImagePurpose
import com.syrok0010.nextgallery.feature.upload.UploadQueue
import com.syrok0010.nextgallery.router.AppNavigator
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun OperationsScreen(
    uploads: UploadQueue = koinInject(),
    navigator: AppNavigator = koinInject(),
    downloads: MediaDownloadSource = koinInject(),
    library: MediaLibraryIndex = koinInject(),
    permissions: LocalMediaPermissionCoordinator = koinInject(),
    status: OperationStatus = rememberOperationStatus(),
) {
    val operations = status.entries().filterNot { it.kind.isTransfer }.groupBy { it.section }
    val jobs by downloads.entries.collectAsStateWithLifecycle()
    val activity by downloads.activity.collectAsStateWithLifecycle()
    val catalog by library.changes.collectAsStateWithLifecycle(library.current)
    val mode by permissions.mode.collectAsStateWithLifecycle()
    val incoming = remember(jobs, activity, catalog, mode) {
        jobs.map { it.asTransfer(activity, catalog.byId, mode == LocalMediaPermissionMode.Full) }
    }
    val outgoing by uploads.entries.collectAsStateWithLifecycle()
    val paused by uploads.paused.collectAsStateWithLifecycle()
    val entries = remember(outgoing, incoming) { outgoing.map { it.asTransfer() } + incoming }
    val moves = rememberRowMoves(entries)
    val transfers = entries.groupBy { it.section(moves) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.operations_title)) },
                navigationIcon = {
                    IconButton(onClick = navigator::back) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            stringResource(R.string.uploads_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        if (transfers.isEmpty() && operations.isEmpty()) {
            Box(
                Modifier.fillMaxSize().padding(padding).padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(R.string.operations_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Scaffold
        }
        val moveSpec = tween<IntOffset>(ROW_MOVE_MILLIS, easing = FastOutSlowInEasing)
        OperationColumns(Modifier.padding(padding)) { section ->
            val activity = operations[section].orEmpty()
            val files = transfers[section].orEmpty()
            if (activity.isEmpty() && files.isEmpty()) return@OperationColumns

            item(key = section.name) {
                SectionHeader(
                    title = sectionTitle(section, files, activity.size),
                    modifier = Modifier.animateItem(placementSpec = moveSpec),
                ) {
                    when (section) {
                        Section.Waiting -> {
                            if (paused) {
                                IconButton(onClick = uploads::retryNow) {
                                    Icon(Icons.Default.Refresh, stringResource(R.string.uploads_retry_now))
                                }
                            }
                            TextButton(onClick = {
                                uploads.cancelAll()
                                downloads.cancelAll()
                            }) { Text(stringResource(R.string.uploads_cancel_all)) }
                        }
                        Section.Done -> TextButton(onClick = {
                            uploads.clearFinished()
                            downloads.clearFinished()
                            status.consumeSucceeded()
                        }) { Text(stringResource(R.string.uploads_clear)) }
                        else -> Unit
                    }
                }
            }
            items(activity) { entry ->
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(20.dp),
                ) {
                    Box(Modifier.padding(16.dp)) { OperationRow(entry) }
                }
            }
            val ordered = if (section == Section.Attention || section == Section.Done) files.asReversed() else files
            items(ordered, key = { it.key }) { entry ->
                TransferRow(
                    entry = entry,
                    onCancel = {
                        when (entry.direction) {
                            TransferDirection.ToCloud -> uploads.cancel(entry.id)
                            TransferDirection.ToPhone -> downloads.cancel(entry.id)
                        }
                    },
                    onRetry = {
                        when (entry.direction) {
                            TransferDirection.ToCloud -> uploads.retry(entry.id)
                            TransferDirection.ToPhone -> downloads.retry(entry.id)
                        }
                    },
                    lifted = entry.key in moves.moving,
                    modifier = Modifier.animateItem(placementSpec = moveSpec),
                )
            }
        }
    }
}

private enum class Section(val title: Int) {
    Attention(R.string.uploads_section_attention),
    Active(R.string.operations_active),
    Waiting(R.string.uploads_section_waiting),
    Done(R.string.uploads_section_done),
}

private val OperationEntry.section: Section
    get() = when {
        running -> Section.Active
        failed -> Section.Attention
        else -> Section.Done
    }

private fun TransferEntry.section(moves: RowMoves): Section = when {
    phase == TransferPhase.Waiting -> Section.Waiting
    phase == TransferPhase.Active || key in moves.finishing -> Section.Active
    // A name conflict is a final outcome, with no retry or cancellation left.
    phase is TransferPhase.Error && phase != TransferPhase.Error.NameConflict -> Section.Attention
    else -> Section.Done
}

@Composable
private fun OperationColumns(modifier: Modifier, section: LazyListScope.(Section) -> Unit) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val layout = Modifier.fillMaxSize().padding(horizontal = 12.dp)
        val bottom = PaddingValues(bottom = 16.dp)
        if (maxWidth >= 600.dp) {
            Row(layout, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LazyColumn(Modifier.weight(1f), contentPadding = bottom) {
                    section(Section.Attention)
                    section(Section.Active)
                }
                LazyColumn(Modifier.weight(1f), contentPadding = bottom) {
                    section(Section.Waiting)
                    section(Section.Done)
                }
            }
        } else {
            LazyColumn(layout, contentPadding = bottom) {
                Section.entries.forEach { section(it) }
            }
        }
    }
}

/**
 * [finishing]: files whose transfer has just ended. Show the outcome briefly before moving the row.
 * [moving]: rows lifted above the list while they travel.
 */
private class RowMoves(val finishing: Set<String>, val moving: Set<String>)

@Composable
private fun rememberRowMoves(entries: List<TransferEntry>): RowMoves {
    val scope = rememberCoroutineScope()
    val finishing = remember { mutableStateSetOf<String>() }
    val moving = remember { mutableStateSetOf<String>() }
    var transferring by remember { mutableStateOf(emptySet<String>()) }
    val now = entries.filter { it.phase == TransferPhase.Active }.mapTo(HashSet()) { it.key }
    // A file sent back to waiting moves at once: it has no outcome to show.
    val ended = entries.filter {
        it.key in transferring && it.key !in now && it.phase != TransferPhase.Waiting
    }
    SideEffect {
        transferring = now
        ended.forEach { entry ->
            if (finishing.add(entry.key)) {
                scope.launch {
                    delay(FINISHED_PAUSE_MILLIS)
                    moving.add(entry.key)
                    finishing.remove(entry.key)
                    delay(ROW_MOVE_MILLIS.toLong())
                    moving.remove(entry.key)
                }
            }
        }
    }
    return RowMoves(finishing + ended.map { it.key }, moving)
}

private const val FINISHED_PAUSE_MILLIS = 800L
private const val ROW_MOVE_MILLIS = 600

@Composable
private fun sectionTitle(section: Section, files: List<TransferEntry>, otherCount: Int): String {
    val title = stringResource(section.title)
    if (section == Section.Active) return title
    if (otherCount > 0 || files.any { it.totalBytes == null }) {
        return stringResource(R.string.transfers_count, title, files.size + otherCount)
    }
    return stringResource(
        R.string.uploads_section_count_size,
        title,
        files.size,
        fileSize(files.sumOf { checkNotNull(it.totalBytes) }),
    )
}

@Composable
private fun SectionHeader(title: String, modifier: Modifier, actions: @Composable () -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(
                min = 40.dp,
            ).padding(start = 4.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            Modifier.weight(1f),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        actions()
    }
}

/** The same row in every section, so a file keeps its place on screen while its state changes. */
@Composable
private fun TransferRow(
    entry: TransferEntry,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    lifted: Boolean,
    modifier: Modifier = Modifier,
) {
    // A moving row rises over its neighbours with its own background, so it does not blend in.
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(
        if (lifted) colors.surfaceContainerHighest else colors.surfaceContainer,
    )
    val elevation by animateDpAsState(if (lifted) 6.dp else 0.dp)
    val phase = entry.phase
    val transferring = phase == TransferPhase.Active
    val error = phase as? TransferPhase.Error
    val problem = error?.description()
    val alpha by animateFloatAsState(if (phase == TransferPhase.Cancelled) 0.55f else 1f)
    val rowShape = RoundedCornerShape(16.dp)
    Row(
        modifier
            .zIndex(if (lifted) 1f else 0f)
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .shadow(elevation, rowShape)
            .clip(rowShape)
            .background(background)
            .heightIn(min = 56.dp)
            .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
            .alpha(alpha),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val thumbnail = Modifier.size(36.dp).clip(RoundedCornerShape(6.dp))
        when {
            entry.local != null -> LocalThumbnail(entry.local, thumbnail)
            entry.item != null -> MediaAssetImage(entry.item, MediaImagePurpose.TimelineThumbnail, null, thumbnail)
            else -> Box(thumbnail.background(colors.surfaceContainerHigh))
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(
                    painterResource(entry.direction.icon),
                    if (transferring) null else stringResource(entry.direction.label),
                    Modifier.size(18.dp),
                    tint = colors.primary,
                )
                Text(
                    entry.name,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (transferring) SizeText(stringResource(entry.direction.label))
            }
            // The line folds away in its last transfer state, not in the finished one.
            var transfer by remember { mutableStateOf(entry) }
            if (transferring) transfer = entry
            AnimatedVisibility(transferring) { TransferProgress(transfer) }
            if (problem != null) {
                Text(
                    problem,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            error?.retryLabel?.let { retryLabel ->
                Surface(
                    onClick = onRetry,
                    shape = CircleShape,
                    color = colors.errorContainer,
                    contentColor = colors.onErrorContainer,
                    modifier = Modifier.padding(top = 6.dp),
                ) {
                    Text(
                        stringResource(retryLabel),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }
        // While the file is on the wire its size is part of the progress line.
        entry.totalBytes?.let { size -> AnimatedVisibility(!transferring) { SizeText(fileSize(size)) } }
        Crossfade(entry.cancellable) { cancellable ->
            if (cancellable) CancelButton(onCancel) else StatusIcon(entry)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TransferProgress(entry: TransferEntry) {
    val size = entry.totalBytes
    val bytes = entry.bytes
    Row(
        // One height for both states, so the row does not jump when the bar gives way.
        Modifier.padding(top = 4.dp).height(24.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (entry.saving || entry.verifying) {
            // Every byte is sent; the server answers without progress.
            LoadingIndicator(Modifier.size(24.dp))
            SizeText(stringResource(if (entry.verifying) R.string.upload_verifying else R.string.uploads_saving))
        } else {
            val progress = if (size == null || bytes == null) {
                null
            } else {
                bytes.toFloat() / size.coerceAtLeast(1L)
            }
            WavyProgressBar(progress = progress, modifier = Modifier.weight(1f))
            SizeText(
                if (size == null || bytes == null) {
                    (bytes ?: size)?.let { fileSize(it) }.orEmpty()
                } else {
                    stringResource(
                        R.string.uploads_sent,
                        fileSize(bytes),
                        fileSize(size),
                    )
                },
            )
        }
    }
}

@Composable
private fun TransferPhase.Error.description(): String =
    if (this == TransferPhase.Error.NameConflict) message.asString()
    else stringResource(R.string.uploads_failed, message.asString())

@Composable
private fun StatusIcon(entry: TransferEntry) {
    val colors = MaterialTheme.colorScheme
    val (painter: Painter, tint: Color, description: String) = when (val phase = entry.phase) {
        TransferPhase.Done ->
            Triple(
                painterResource(R.drawable.ic_check),
                colors.primary,
                stringResource(if (entry.direction == TransferDirection.ToCloud) R.string.uploads_uploaded else R.string.transfer_saved),
            )

        TransferPhase.Existing ->
            Triple(
                painterResource(R.drawable.ic_cloud),
                colors.onSurfaceVariant,
                stringResource(R.string.uploads_existing),
            )

        TransferPhase.Error.NameConflict ->
            Triple(
                rememberVectorPainter(Icons.Filled.Warning),
                colors.error,
                stringResource(R.string.uploads_conflict),
            )

        is TransferPhase.Error -> Triple(
            painterResource(R.drawable.ic_error),
            colors.error,
            phase.description(),
        )

        else -> Triple(
            painterResource(R.drawable.ic_block),
            colors.outline,
            stringResource(R.string.uploads_cancelled),
        )
    }
    // Same width as the cancel button, so sizes stay aligned between sections.
    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
        Icon(painter, description, Modifier.size(18.dp), tint = tint)
    }
}

@Composable
private fun CancelButton(onCancel: () -> Unit) {
    IconButton(onClick = onCancel, modifier = Modifier.size(40.dp)) {
        Icon(
            Icons.Filled.Close,
            stringResource(R.string.uploads_cancel_file),
            Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SizeText(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun fileSize(bytes: Long): String =
    Formatter.formatShortFileSize(LocalContext.current, bytes)
