package com.syrok0010.nextgallery.app.ui

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.operation.OperationStatusSnapshot
import com.syrok0010.nextgallery.core.operation.OperationStatusSource
import com.syrok0010.nextgallery.core.ui.asString
import com.syrok0010.nextgallery.feature.collection.MediaTileActivity
import com.syrok0010.nextgallery.feature.collection.MediaTileOperation
import com.syrok0010.nextgallery.feature.collection.icon
import com.syrok0010.nextgallery.router.AppNavigator
import com.syrok0010.nextgallery.router.NextGalleryRoute
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import org.koin.compose.currentKoinScope
import org.koin.compose.koinInject

/** A running operation or a result the user has not seen yet. */
internal data class OperationEntry(
    val kind: OperationKind,
    val title: String,
    val details: List<String> = emptyList(),
    val running: Boolean = false,
    /** In 0..1 while running; null when the operation cannot tell. */
    val progress: Float? = null,
    val failed: Boolean = false,
    val blocksLogout: Boolean = true,
)

/** Summary of upload/download work displayed as a subtle status hint in the hub sheet. */
internal data class TransferStatusSummary(val active: Boolean = false, val error: Boolean = false)

/**
 * Operations of the whole app, shown in the library status pill, expandable panel, and on the
 * tiles they change. The modules keep the state, so it outlives the screen that started an
 * operation.
 */
internal class OperationStatus(
    private val sources: List<OperationStatusSource>,
    private val snapshots: State<List<OperationStatusSnapshot>>,
) {
    private val activitiesByMediaId by derivedStateOf {
        snapshots.value
            .sortedByDescending { it.kind.priority }
            .flatMap { snapshot ->
                val operation = snapshot.kind.toTileOperation() ?: return@flatMap emptyList()
                snapshot.media.map { it.mediaId to MediaTileActivity(operation, it.progress) }
            }.toMap()
    }

    /** Reads snapshot state: a tile recomposes only when its own activity changes. */
    fun tileActivity(item: MediaItem): MediaTileActivity? = activitiesByMediaId[item.mediaId]

    @Composable
    fun entries(): List<OperationEntry> =
        currentSnapshots().map { snapshot ->
            OperationEntry(
                kind = snapshot.kind,
                title = snapshot.title.asString(),
                details = snapshot.details.map { it.asString() },
                running = snapshot.running,
                progress = snapshot.progress,
                failed = snapshot.failed,
                blocksLogout = snapshot.blocksLogout,
            )
        }

    @Composable
    fun transferSummary(): TransferStatusSummary {
        val transfers = entries().filter { it.kind.isTransfer }
        return TransferStatusSummary(
            active = transfers.any { it.running },
            error = transfers.any { it.failed },
        )
    }

    /** Successful results go away on their own; failures wait until the list is opened. */
    fun consumeSucceeded() {
        sources.forEach(OperationStatusSource::consumeSucceeded)
    }

    /** In-flight work that refuses logout (for example queued uploads or deletions). */
    val running: Boolean
        get() = currentSnapshots().any { it.running && it.blocksLogout }

    /** Re-read the aggregated snapshots immediately before logout. */
    fun tryLogout(onLogout: () -> Unit): Boolean {
        if (running) return false
        onLogout()
        return true
    }

    /** Anything running or a result not shown yet. */
    val active: Boolean
        get() = currentSnapshots().isNotEmpty()

    fun consumeAll() {
        sources.forEach(OperationStatusSource::consumeAll)
    }

    private fun currentSnapshots() = snapshots.value
}

private val OperationKind.isTransfer: Boolean
    get() = this == OperationKind.Upload || this == OperationKind.Download

private val OperationKind.priority: Int
    get() = when (this) {
        OperationKind.Delete -> 0
        OperationKind.Upload -> 1
        OperationKind.Download -> 2
        OperationKind.AddToAlbum -> 3
        OperationKind.RemoveFromAlbum -> 4
        OperationKind.LocalIndexing -> 5
    }

private fun OperationKind.toTileOperation(): MediaTileOperation? =
    when (this) {
        OperationKind.Upload -> MediaTileOperation.Upload
        OperationKind.Download -> MediaTileOperation.Download
        OperationKind.AddToAlbum -> MediaTileOperation.AddToAlbum
        OperationKind.RemoveFromAlbum -> MediaTileOperation.RemoveFromAlbum
        OperationKind.Delete -> MediaTileOperation.Delete
        OperationKind.LocalIndexing -> null
    }

@Composable
private fun OperationKind.icon(): Painter =
    toTileOperation()?.icon() ?: rememberVectorPainter(Icons.Default.Refresh)

@Composable
internal fun rememberOperationStatus(
    // Classic DSL collects bound sources only via getAll(); koinInject() needs a List definition.
    sources: List<OperationStatusSource> = currentKoinScope().getAll(),
): OperationStatus {
    val snapshotFlow = remember(sources) {
        if (sources.isEmpty()) {
            flowOf(emptyList())
        } else {
            combine(sources.map(OperationStatusSource::operations)) { snapshots ->
                snapshots.flatMap { it }
            }
        }
    }
    val snapshots = snapshotFlow.collectAsStateWithLifecycle(emptyList())
    return remember(sources) { OperationStatus(sources, snapshots) }
}

/**
 * A pill showing active work or unread results. Tapping it opens the list of all operations
 * right below it. Successful results go away after a few seconds on a visible screen; failures
 * stay until the list has been opened.
 */
@Composable
internal fun OperationStatusPill(
    status: OperationStatus,
    visible: Boolean,
    navigator: AppNavigator = koinInject(),
    modifier: Modifier = Modifier,
    /** The viewer keeps the pill as wide as its text, so it covers less of the photo. */
    fillWidth: Boolean = true,
    /** Library screens show a full-width wavy bar under the single active status line. */
    showWavyProgress: Boolean = false,
    /** Shows extra context (such as the one-time initial indexing note) below the pill. */
    showSingleDetails: Boolean = false,
    elevated: Boolean = false,
) {
    val entries = status.entries()
    var expanded by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val finished = entries.filterNot { it.running }
    LaunchedEffect(finished, visible, expanded) {
        if (!visible || expanded || finished.none { !it.failed }) return@LaunchedEffect
        // A result timing out while the app is stopped would go unseen; the delay restarts.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            delay(RESULT_MILLIS)
            status.consumeSucceeded()
        }
    }
    // Logging out or finishing the last running operation closes the popup.
    if (entries.isEmpty()) expanded = false
    // Keeps the last entries while the pill fades out.
    val shown = remember { mutableStateOf(entries) }
    if (entries.isNotEmpty()) shown.value = entries
    // Kept composed while the list fades out after closing.
    val listVisibility = remember { MutableTransitionState(false) }
    listVisibility.targetState = expanded
    val displayEntries = shown.value
    val running = displayEntries.filter { it.running }
    val singleDetails = if (showSingleDetails && displayEntries.size == 1) {
        displayEntries.single().details
    } else {
        emptyList()
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box {
            Surface(
                onClick = { expanded = true },
                shape = CircleShape,
                color = if (elevated) {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                },
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                ),
                shadowElevation = if (elevated) 4.dp else 0.dp,
                modifier = Modifier
                    .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                    .testTag("operation_status"),
            ) {
                if (showWavyProgress && running.isNotEmpty()) {
                    ExpandedPillContent(displayEntries, running)
                } else {
                    PillContent(displayEntries, modifier = Modifier.height(36.dp))
                }
            }
            if (listVisibility.currentState || listVisibility.targetState) {
                Popup(
                    popupPositionProvider = StatusListPosition,
                    onDismissRequest = {
                        expanded = false
                        status.consumeAll()
                    },
                    properties = PopupProperties(focusable = true),
                ) {
                    androidx.compose.animation.AnimatedVisibility(
                        visibleState = listVisibility,
                        enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
                        exit = fadeOut(),
                    ) {
                        StatusList(displayEntries) {
                            expanded = false
                            navigator.open(NextGalleryRoute.Transfers)
                        }
                    }
                }
            }
        }
        singleDetails.forEach { detail ->
            Text(
                detail,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 18.dp),
            )
        }
    }
}

/** Centered on the screen right below the pill, which may be off-center or narrow. */
private object StatusListPosition : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset = IntOffset((windowSize.width - popupContentSize.width) / 2, anchorBounds.bottom)
}

/** As wide as a phone screen allows, but not stretched across a tablet. */
@Composable
private fun StatusList(entries: List<OperationEntry>, onOpenTransfers: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 3.dp,
        modifier = Modifier
            .padding(8.dp)
            .widthIn(max = 480.dp)
            .fillMaxWidth()
            .testTag("operation_status_list"),
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            entries.forEach { entry -> OperationRow(entry) }
            if (entries.any { it.kind.isTransfer }) {
                FilledTonalButton(onClick = onOpenTransfers, modifier = Modifier.fillMaxWidth()) {
                    Icon(
                        painterResource(R.drawable.ic_transfers),
                        contentDescription = null,
                        modifier = Modifier.size(ButtonDefaults.IconSize),
                    )
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.transfers_open))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ExpandedPillContent(entries: List<OperationEntry>, running: List<OperationEntry>) {
    val progress = running.singleOrNull()?.progress
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                pillTitle(entries, running),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (progress != null) {
                Text(
                    "${(progress.coerceIn(0f, 1f) * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (progress == null) {
            LinearWavyProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("operation_status_progress"),
            )
        } else {
            LinearWavyProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("operation_status_progress"),
            )
        }
    }
}

@Composable
private fun PillContent(entries: List<OperationEntry>, modifier: Modifier = Modifier) {
    val running = entries.filter { it.running }
    val failed = running.isEmpty() && entries.any { it.failed }
    Row(
        modifier.padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            running.isNotEmpty() -> {
                val progress = running.singleOrNull()?.progress
                val ring = Modifier.size(16.dp)
                if (progress == null) {
                    CircularProgressIndicator(ring, strokeWidth = 2.dp)
                } else {
                    CircularProgressIndicator(
                        progress = { progress },
                        modifier = ring,
                        strokeWidth = 2.dp,
                        gapSize = 0.dp,
                    )
                }
            }

            failed -> Icon(
                Icons.Default.Warning,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.error,
            )

            else -> Icon(
                painterResource(R.drawable.ic_check),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            pillTitle(entries, running),
            style = MaterialTheme.typography.labelLarge,
            color = if (failed) MaterialTheme.colorScheme.error else Color.Unspecified,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun pillTitle(entries: List<OperationEntry>, running: List<OperationEntry>): String =
    when {
        // A running operation matters more than results waiting next to it.
        running.size == 1 -> running.single().title

        running.isNotEmpty() ->
            pluralStringResource(R.plurals.operations_running, running.size, running.size)

        entries.size == 1 -> entries.single().title

        else -> pluralStringResource(R.plurals.operations_done, entries.size, entries.size)
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OperationRow(entry: OperationEntry) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = if (entry.failed) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.secondaryContainer
            },
            modifier = Modifier.size(32.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    entry.kind.icon(),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                entry.title,
                style = MaterialTheme.typography.bodyMedium,
                color = if (entry.failed) MaterialTheme.colorScheme.error else Color.Unspecified,
            )
            entry.details.forEach {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (entry.running) {
                val bar = Modifier.fillMaxWidth().padding(top = 4.dp)
                if (entry.progress == null) {
                    LinearProgressIndicator(bar)
                } else {
                    LinearProgressIndicator(progress = { entry.progress }, modifier = bar)
                }
            }
        }
    }
}

private const val RESULT_MILLIS = 6_000L
