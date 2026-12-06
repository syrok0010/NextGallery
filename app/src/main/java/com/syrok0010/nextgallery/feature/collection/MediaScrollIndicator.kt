package com.syrok0010.nextgallery.feature.collection

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.ui.rememberDateFormatter
import java.time.LocalDate
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private val TimelineScrollThumbHeight = 48.dp
private val TimelineScrollThumbWidth = 4.dp
private val TimelineScrollHandleHeight = 56.dp
private val TimelineScrollHandleWidth = 32.dp
private val TimelineScrollThumbEndPadding = 8.dp
private val TimelineScrollTooltipEndPadding = 24.dp

@Composable
internal fun MediaScrollIndicator(
    dayId: () -> Int?,
    fraction: () -> Float,
    isTooltipVisible: () -> Boolean,
    onDragStateChange: (Boolean) -> Unit,
    onFractionChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val handleHeightPx = with(LocalDensity.current) {
        TimelineScrollHandleHeight.toPx()
    }
    val currentOnDragStateChange = rememberUpdatedState(onDragStateChange)
    val currentOnFractionChange = rememberUpdatedState(onFractionChange)
    var trackCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var handleCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .widthIn(min = 158.dp)
            .onGloballyPositioned { trackCoords = it },
    ) {
        val handleOffset = Modifier.offset {
            val availableHeightPx = (maxHeight - TimelineScrollHandleHeight)
                .roundToPx()
                .coerceAtLeast(0)
            IntOffset(
                x = 0,
                y = (availableHeightPx * fraction().coerceIn(0f, 1f)).roundToInt(),
            )
        }

        TimelineScrollTooltip(
            dayId = dayId,
            isVisible = isTooltipVisible,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .then(handleOffset),
        )

        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .then(handleOffset)
                .width(TimelineScrollHandleWidth)
                .height(TimelineScrollHandleHeight)
                .systemGestureExclusion()
                .testTag("media_scroll_thumb")
                .onGloballyPositioned { handleCoords = it }
                .pointerInput(handleHeightPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val grabOffsetY = down.position.y
                        currentOnDragStateChange.value(true)
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    break
                                }
                                val track = trackCoords
                                val handle = handleCoords
                                if (track != null &&
                                    handle != null &&
                                    track.isAttached &&
                                    handle.isAttached
                                ) {
                                    val availableHeight =
                                        (track.size.height - handleHeightPx).coerceAtLeast(1f)
                                    val fingerYInTrack =
                                        track.localPositionOf(handle, change.position).y
                                    val nextFraction =
                                        ((fingerYInTrack - grabOffsetY) / availableHeight)
                                            .coerceIn(0f, 1f)
                                    currentOnFractionChange.value(nextFraction)
                                }
                                change.consume()
                            }
                        } finally {
                            currentOnDragStateChange.value(false)
                        }
                    }
                },
            contentAlignment = Alignment.CenterEnd,
        ) {
            Box(
                modifier = Modifier
                    .padding(end = TimelineScrollThumbEndPadding)
                    .width(TimelineScrollThumbWidth)
                    .height(TimelineScrollThumbHeight)
                    .background(
                        color = MaterialTheme.colorScheme.primary,
                        shape = MaterialTheme.shapes.extraSmall,
                    ),
            )
        }
    }
}

@Composable
private fun TimelineScrollTooltip(
    dayId: () -> Int?,
    isVisible: () -> Boolean,
    modifier: Modifier = Modifier,
) {
    if (!isVisible()) {
        return
    }
    val currentDayId = dayId() ?: return
    val date = remember(currentDayId) {
        LocalDate.ofEpochDay(currentDayId.toLong())
    }
    val currentYear = LocalDate.now().year
    val formatter = rememberDateFormatter(
        if (date.year == currentYear) {
            R.string.timeline_scroll_date_current_year_pattern
        } else {
            R.string.timeline_scroll_date_with_year_pattern
        },
    )
    val label = remember(date, formatter) {
        date.format(formatter)
    }

    Text(
        text = label,
        modifier = modifier
            .padding(end = TimelineScrollTooltipEndPadding)
            .background(
                color = MaterialTheme.colorScheme.inverseSurface,
                shape = MaterialTheme.shapes.small,
            ).padding(horizontal = 10.dp, vertical = 6.dp),
        color = MaterialTheme.colorScheme.inverseOnSurface,
        style = MaterialTheme.typography.labelLarge,
        maxLines = 1,
    )
}

@Composable
internal fun MediaScrollIndicatorHost(
    layout: MediaGridLayout,
    gridState: LazyGridState,
    isDragging: Boolean,
    onDragStateChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val coroutineScope = rememberCoroutineScope()
    val scrollDispatcher = remember(coroutineScope, gridState) {
        TimelineHandleScrollDispatcher(scope = coroutineScope, gridState = gridState)
    }
    scrollDispatcher.layout = layout
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val scrollInfo = remember(layout) { derivedStateOf { layout.scrollPosition() } }
    val displayFraction = remember(scrollInfo) {
        {
            dragFraction ?: scrollInfo.value.fraction
        }
    }
    val displayDayIdState = remember(layout, scrollInfo) {
        derivedStateOf {
            dragFraction
                ?.let(layout::dayAt)
                ?: scrollInfo.value.dayId
        }
    }
    val displayDayId = remember(displayDayIdState) {
        { displayDayIdState.value }
    }
    val currentIsDragging = rememberUpdatedState(isDragging)
    val tooltipVisibleState = remember(gridState) {
        derivedStateOf {
            currentIsDragging.value || gridState.isScrollInProgress
        }
    }
    val isTooltipVisible = remember(tooltipVisibleState) {
        { tooltipVisibleState.value }
    }
    val currentOnDragStateChange = rememberUpdatedState(onDragStateChange)
    val handleDragStateChange: (Boolean) -> Unit = remember {
        { dragging ->
            if (!dragging) {
                dragFraction = null
            }
            currentOnDragStateChange.value(dragging)
        }
    }
    val handleFractionChange: (Float) -> Unit = remember(scrollDispatcher) {
        { fraction ->
            dragFraction = fraction
            scrollDispatcher.scrollToFraction(fraction)
        }
    }

    val isScrollable by remember(gridState) {
        derivedStateOf { gridState.canScrollForward || gridState.canScrollBackward }
    }
    if (!isScrollable && !isDragging) {
        return
    }

    MediaScrollIndicator(
        dayId = displayDayId,
        fraction = displayFraction,
        isTooltipVisible = isTooltipVisible,
        onDragStateChange = handleDragStateChange,
        onFractionChange = handleFractionChange,
        modifier = modifier,
    )
}

/**
 * Scrolls after the handle, one jump at a time. One dispatcher lives as long as the grid: a jump
 * still pending when the list changes lands by the list it scrolls in, not the one it was asked in.
 */
private class TimelineHandleScrollDispatcher(
    private val scope: CoroutineScope,
    private val gridState: LazyGridState,
) {
    var layout = MediaGridLayout(emptyList()) { emptyList() }
    private var activeJob: Job? = null
    private var pendingFraction: Float? = null

    fun scrollToFraction(fraction: Float) {
        pendingFraction = fraction
        if (activeJob?.isActive == true) return

        activeJob = scope.launch {
            var lastGridIndex: Int? = null
            while (true) {
                val next = pendingFraction ?: break
                pendingFraction = null
                val gridIndex = layout.gridIndexAt(next) ?: break
                if (gridIndex == lastGridIndex) continue
                lastGridIndex = gridIndex
                gridState.scrollToItem(gridIndex)
            }
        }
    }
}
