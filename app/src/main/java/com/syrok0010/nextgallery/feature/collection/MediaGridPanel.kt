package com.syrok0010.nextgallery.feature.collection

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.syrok0010.nextgallery.feature.images.MediaImageRequestFactory
import com.syrok0010.nextgallery.feature.library.ProvideCanonicalMediaLibrary
import org.koin.compose.koinInject

@Composable
internal fun MediaGridPanel(
    slots: List<MediaSlot>,
    emptyContent: @Composable () -> Unit,
    host: MediaGridHost,
    presentation: MediaGridPresentation,
    onViewportObservation: ((MediaViewportObservation) -> Unit)? = null,
    gridState: LazyGridState = rememberLazyGridState(),
) {
    val zoomState = rememberMediaGridZoomState(
        slots = slots,
        gridState = gridState,
        presentation = presentation,
    )
    val reveal = host.revealRequest
    val layout = zoomState.layout
    val settledLevel = zoomState.settledLevel
    val scrollIndicator = rememberMediaScrollIndicatorState(layout = layout, gridState = gridState)
    val fastFling = rememberMediaGridFastFling(
        gridState = gridState,
        columns = settledLevel.columns,
    )
    val pinchZoomEnabled = remember(scrollIndicator) {
        derivedStateOf { !scrollIndicator.isDragging }
    }

    PreserveMediaScrollAnchor(
        layout = layout,
        gridState = gridState,
        isScrollNavigationActive =
            scrollIndicator.isDragging || reveal != null || zoomState.isGestureActive,
    )

    MediaGridPrefetchEffect(
        layout = layout,
        zoomLevel = settledLevel,
        enabled = !scrollIndicator.isDragging &&
            !fastFling.value &&
            !zoomState.isGestureActive &&
            settledLevel.prefetchLocalThumbnails,
    )

    if (onViewportObservation != null) {
        val observe by rememberUpdatedState(onViewportObservation)
        LaunchedEffect(layout, scrollIndicator, fastFling) {
            snapshotFlow {
                layout.visibleSlots()?.let { it to (scrollIndicator.isDragging || fastFling.value) }
            }.collect { visible ->
                val (slotRange, fastScrolling) = visible ?: return@collect
                observe(
                    MediaViewportObservation(
                        firstVisibleSlotIndex = slotRange.first,
                        lastVisibleSlotIndex = slotRange.last,
                        // Fast scrolling passes many days: only where it stops is loaded.
                        loadingMode = if (fastScrolling) {
                            MediaViewportLoadingMode.Debounced
                        } else {
                            MediaViewportLoadingMode.Immediate
                        },
                    ),
                )
            }
        }
    }

    if (reveal != null) {
        LaunchedEffect(reveal, layout) {
            val gridIndex = layout.gridIndexOf(reveal.id) ?: return@LaunchedEffect
            gridState.scrollToItem(gridIndex)
            reveal.complete()
        }
    }

    val labels = rememberMediaTileLabels()
    val requests = koinInject<MediaImageRequestFactory>()
    val tiles = remember(host, zoomState, presentation, labels, requests) {
        MediaTileContext(
            host,
            zoomState,
            presentation.tileContentFactory,
            labels,
            requests,
        )
    }

    ProvideCanonicalMediaLibrary {
        Column(modifier = Modifier.fillMaxSize()) {
            if (slots.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    emptyContent()
                }
            } else {
                Box(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .gridPinchZoom(
                                zoomState = zoomState,
                                enabled = pinchZoomEnabled,
                            ),
                    ) {
                        MediaGrid(
                            layout = layout,
                            gridState = gridState,
                            tiles = tiles,
                            deferUncachedImages = scrollIndicator.isDragging || fastFling.value,
                        )

                        MediaGridZoomOverlay(zoomState = zoomState)
                    }

                    MediaScrollIndicator(
                        state = scrollIndicator,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }
        }
    }
}
