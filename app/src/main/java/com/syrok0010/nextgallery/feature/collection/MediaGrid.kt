package com.syrok0010.nextgallery.feature.collection

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.feature.images.MediaImageRequestFactory
import org.koin.compose.koinInject

@Composable
internal fun MediaGrid(
    layout: MediaGridLayout,
    gridState: LazyGridState,
    registerTimelineTile: (mediaId: MediaId, boundsProvider: () -> Rect?) -> () -> Unit,
    onSelect: (MediaItem) -> Unit,
    selection: MediaSelection? = null,
    tileActivity: (MediaItem) -> MediaTileActivity? = { null },
    zoomLevel: MediaGridZoomLevel,
    requestFactory: MediaImageRequestFactory = koinInject(),
) {
    val drag = selection?.let { rememberGridDragSelection(it, gridState, layout) }
    LazyVerticalGrid(
        columns = GridCells.Fixed(zoomLevel.columns),
        state = gridState,
        modifier = Modifier
            .fillMaxSize()
            .then(if (drag != null) Modifier.dragSelection(drag) else Modifier)
            .testTag("media_grid"),
        contentPadding = PaddingValues(
            start = MediaGridMetrics.HorizontalPadding,
            end = MediaGridMetrics.HorizontalPadding,
            bottom = MediaGridMetrics.BottomPadding,
        ),
        verticalArrangement = Arrangement.spacedBy(MediaGridMetrics.TileGap),
        horizontalArrangement = Arrangement.spacedBy(MediaGridMetrics.TileGap),
    ) {
        itemsIndexed(
            items = layout.items,
            key = { _, item -> item.key },
            span = { _, item ->
                when (item) {
                    is MediaGridItem.DayHeader,
                    is MediaGridItem.MonthHeader,
                    is MediaGridItem.YearHeader,
                    -> GridItemSpan(maxLineSpan)

                    is MediaGridItem.Slot -> GridItemSpan(1)
                }
            },
        ) { _, item ->
            when (item) {
                is MediaGridItem.DayHeader -> MediaDayHeader(item.dayId)

                is MediaGridItem.MonthHeader -> MediaMonthHeader(item.month)

                is MediaGridItem.YearHeader -> MediaYearHeader(item.year)

                is MediaGridItem.Slot -> MediaSlotTile(
                    slot = item.slot,
                    registerTimelineTile = registerTimelineTile,
                    onSelect = onSelect,
                    selection = selection,
                    tileActivity = tileActivity,
                    showBadges = zoomLevel.showBadges,
                    imagePurpose = zoomLevel.imagePurpose,
                    requestFactory = requestFactory,
                )
            }
        }
    }
}
