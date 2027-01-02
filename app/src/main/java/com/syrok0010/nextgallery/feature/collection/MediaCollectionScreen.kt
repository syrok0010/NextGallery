package com.syrok0010.nextgallery.feature.collection

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.feature.library.LocalCanonicalMediaLibrary
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.library.ProvideCanonicalMediaLibrary
import com.syrok0010.nextgallery.feature.viewer.MediaDetailScreen
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.koin.compose.koinInject

/** Shared grid, scroll restoration and viewer transitions; callers own loading and chrome. */
@Composable
internal fun MediaCollectionScreen(
    slots: List<MediaSlot>,
    emptyContent: @Composable () -> Unit,
    onViewportObservation: ((MediaViewportObservation) -> Unit)? = null,
    onViewerRange: (IntRange) -> Unit = {},
    onViewerVisibilityChanged: (Boolean) -> Unit = {},
    onSelectionModeChanged: (Boolean) -> Unit = {},
    /** Owned by the caller so its actions can clear it; null disables selection mode. */
    selection: MediaSelection? = null,
    selectionActions: List<SelectionAction> = emptyList(),
    viewerActions: ((MediaItem) -> List<ViewerAction>)? = null,
    viewerStatus: @Composable (visible: Boolean) -> Unit = {},
    /** Running operations on a tile's object; reads snapshot state, see [MediaSlotTile]. */
    tileActivity: (MediaItem) -> MediaTileActivity?,
    scaffold: @Composable (
        viewerVisible: Boolean,
        scrolled: Boolean,
        content: @Composable () -> Unit,
    ) -> Unit,
) {
    val transition = rememberViewerTransitionCoordinator()
    val gridState = rememberLazyGridState()
    val scrolled by remember(gridState) {
        derivedStateOf { gridState.firstVisibleItemIndex > 0 }
    }
    val sequence = rememberViewerSequence(slots)
    val index = remember(slots) { ViewerMediaIndex(slots) }
    // A restored viewer waits for its item. An open pager handles removal by showing
    // the neighbour at the same position, or closing when there are no pages left.
    var pagerOpen by remember { mutableStateOf(false) }
    val viewerId = transition.viewerMediaId?.takeIf { pagerOpen || it in sequence }
    val selectionActive = selection?.active == true
    SideEffect {
        pagerOpen = viewerId != null
        onViewerVisibilityChanged(pagerOpen)
        onSelectionModeChanged(selectionActive)
    }
    DisposableEffect(Unit) {
        onDispose {
            onViewerVisibilityChanged(false)
            onSelectionModeChanged(false)
        }
    }
    BackHandler(enabled = selectionActive) { selection?.clear() }
    ProvideCanonicalMediaLibrary {
        Box(Modifier.fillMaxSize()) {
            scaffold(viewerId != null, scrolled) {
                Box(
                    Modifier.fillMaxSize().onGloballyPositioned {
                        transition.onAppBoundsChanged(it.boundsInRoot())
                    },
                ) {
                    MediaGridPanel(
                        slots = slots,
                        emptyContent = emptyContent,
                        host = remember(
                            transition,
                            selection,
                        ) { ViewerGridHost(transition, selection) },
                        onViewportObservation = onViewportObservation,
                        presentation = remember(
                            tileActivity,
                        ) { timelineMediaGridPresentation(tileActivity) },
                        gridState = gridState,
                    )
                }
            }
            if (viewerId == null && selection != null && selection.active) {
                val sharedLibrary = LocalCanonicalMediaLibrary.current
                val selected = remember(sequence, selection.selectedIds) {
                    selection.selectedIds.filter { it in sequence }.sortedBy(sequence::pageIndex)
                }
                val selectedItems = if (sharedLibrary != null) {
                    remember(sharedLibrary, selected) {
                        derivedStateOf { selected.mapNotNull(sharedLibrary.value.byId::get) }
                    }.value
                } else {
                    val library = koinInject<MediaLibraryIndex>()
                    key(library, selected) {
                        val updates = remember {
                            library.changes
                                .map { snapshot -> selected.mapNotNull(snapshot.byId::get) }
                                .distinctUntilChanged()
                        }
                        val initial = remember { selected.mapNotNull(library.current.byId::get) }
                        updates.collectAsStateWithLifecycle(initial).value
                    }
                }
                SelectionActionBar(
                    selectedCount = selectedItems.size,
                    onCancel = selection::clear,
                    actions = selectionActions,
                    onPerform = { it.perform(selectedItems, selection::clear) },
                    selectedItems = selectedItems,
                )
            }
            if (viewerId != null) {
                MediaDetailScreen(
                    initialMediaId = viewerId,
                    sequence = sequence,
                    actions = viewerActions?.let { resolve ->
                        { item -> ViewerSelectionActions(resolve(item)) }
                    },
                    status = viewerStatus,
                    tileBoundsForMediaId = transition::timelineTileBounds,
                    onBack = { transition.close(it.mediaId, index.slotIndex(it.mediaId) != null) },
                    onEmpty = { transition.close(viewerId, false) },
                    onCurrentItemChange = { item ->
                        index.prefetchRange(item.mediaId)?.let { onViewerRange(it) }
                        transition.onCurrentItemChanged(
                            item.mediaId,
                            index.slotIndex(item.mediaId) != null,
                        )
                    },
                )
            }
        }
    }
}
