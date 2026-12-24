package com.syrok0010.nextgallery.app.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.app.library.MediaLibraryCoordinator
import com.syrok0010.nextgallery.app.library.TimelineProjectionStore
import com.syrok0010.nextgallery.feature.collection.MediaCollectionScreen
import com.syrok0010.nextgallery.feature.collection.MediaViewportLoadingMode
import com.syrok0010.nextgallery.feature.collection.rememberMediaSelection
import com.syrok0010.nextgallery.feature.timeline.daysForSlots
import org.koin.compose.koinInject

@Composable
internal fun PhotosScreen(
    onViewerVisibilityChanged: (Boolean) -> Unit,
    onSelectionModeChanged: (Boolean) -> Unit = {},
    timeline: TimelineProjectionStore = koinInject(),
    coordinator: MediaLibraryCoordinator = koinInject(),
) {
    val state by timeline.state.collectAsStateWithLifecycle()
    val operations = LocalOperationStatus.current
    val tileActivity = remember(operations) { operations::tileActivity }
    val selection = rememberMediaSelection()
    val actions = rememberMediaActions(
        context = MediaActionContext.Timeline,
        selection = selection,
    )
    MediaCollectionScreen(
        slots = state.slots,
        emptyContent = { Text(stringResource(R.string.timeline_empty)) },
        onViewportObservation = {
            coordinator.requestDays(
                state.slots
                    .daysForSlots(
                        it.firstVisibleSlotIndex..it.lastVisibleSlotIndex,
                    ),
                it.loadingMode == MediaViewportLoadingMode.Debounced,
            )
        },
        onViewerRange = {
            coordinator.requestDays(state.slots.daysForSlots(it))
        },
        onViewerVisibilityChanged = onViewerVisibilityChanged,
        onSelectionModeChanged = onSelectionModeChanged,
        selection = selection,
        selectionActions = actions.selectionActions,
        viewerActions = actions.viewerActions,
        viewerStatus = { visible -> ViewerOperationStatus(visible = visible) },
        tileActivity = tileActivity,
    ) { viewerVisible, scrolled, content ->
        LibraryScreenScaffold(
            TopLevelDestination.Photos,
            onRefresh = coordinator::refreshAll,
            viewerVisible = viewerVisible,
            scrolled = scrolled,
        ) {
            content()
        }
    }
}
