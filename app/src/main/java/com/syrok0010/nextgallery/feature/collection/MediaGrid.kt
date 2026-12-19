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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
    tileStyle: MediaGridTileStyle = TimelineMediaGridTileStyle,
    zoomLevel: MediaGridZoomLevel,
    deferUncachedImages: Boolean = false,
    requestFactory: MediaImageRequestFactory = koinInject(),
) {
    val drag = selection?.let { rememberGridDragSelection(it, gridState, layout) }
    val tileLabels = rememberMediaTileLabels()
    val selectionActive by remember(selection) {
        derivedStateOf { selection?.active == true }
    }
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
            contentType = { _, item ->
                when (item) {
                    is MediaGridItem.DayHeader -> CONTENT_TYPE_DAY_HEADER

                    is MediaGridItem.MonthHeader -> CONTENT_TYPE_MONTH_HEADER

                    is MediaGridItem.Slot ->
                        if (item.slot.mediaItem == null) {
                            CONTENT_TYPE_PLACEHOLDER_TILE
                        } else {
                            CONTENT_TYPE_MEDIA_TILE
                        }
                }
            },
            span = { _, item ->
                when (item) {
                    is MediaGridItem.DayHeader,
                    is MediaGridItem.MonthHeader,
                    -> GridItemSpan(maxLineSpan)

                    is MediaGridItem.Slot -> GridItemSpan(1)
                }
            },
        ) { index, item ->
            when (item) {
                is MediaGridItem.DayHeader -> MediaDayHeader(item.dayId)

                is MediaGridItem.MonthHeader -> MediaMonthHeader(item.month)

                is MediaGridItem.Slot -> MediaSlotTile(
                    slot = item.slot,
                    registerTimelineTile = registerTimelineTile,
                    onSelect = onSelect,
                    selection = selection,
                    selectionActive = selectionActive,
                    tileActivity = tileActivity,
                    tileStyle = tileStyle,
                    showBadges = tileStyle.showBadges(zoomLevel),
                    dense = !zoomLevel.opensViewerOnTap,
                    deferUncachedImage = deferUncachedImages &&
                        !isFlingAnchorTile(index, zoomLevel.columns),
                    imagePurpose = zoomLevel.imagePurpose,
                    labels = tileLabels,
                    requestFactory = requestFactory,
                )
            }
        }
    }
}

private const val CONTENT_TYPE_DAY_HEADER = 0
private const val CONTENT_TYPE_MONTH_HEADER = 1
private const val CONTENT_TYPE_PLACEHOLDER_TILE = 2
private const val CONTENT_TYPE_MEDIA_TILE = 3
