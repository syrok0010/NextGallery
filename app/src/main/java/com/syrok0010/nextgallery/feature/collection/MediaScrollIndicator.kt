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
import androidx.compose.runtime.Stable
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

@Stable
internal class MediaScrollIndicatorState(
    scope: CoroutineScope,
    private val gridState: LazyGridState,
    private val layoutProvider: () -> MediaGridLayout,
) {
    private val scrollDispatcher = TimelineHandleScrollDispatcher(
        scope = scope,
        gridState = gridState,
        layoutProvider = layoutProvider,
    )

    var isDragging by mutableStateOf(false)
        private set

    private var dragFraction by mutableStateOf<Float?>(null)
    private val scrollInfo by derivedStateOf { layoutProvider().scrollPosition() }

    val fraction: Float
        get() = dragFraction ?: scrollInfo.fraction

    val dayId: Int? by derivedStateOf {
        dragFraction
            ?.let { layoutProvider().dayAt(it) }
            ?: scrollInfo.dayId
    }

    val isTooltipVisible: Boolean by derivedStateOf {
        isDragging || gridState.isScrollInProgress
    }

    val isVisible: Boolean by derivedStateOf {
        isDragging || gridState.canScrollForward || gridState.canScrollBackward
    }

    fun onDragStateChange(dragging: Boolean) {
        isDragging = dragging
        if (!dragging) {
            dragFraction = null
        }
    }

    fun onFractionChange(fraction: Float) {
        dragFraction = fraction
        scrollDispatcher.scrollToFraction(fraction)
    }
}

@Composable
internal fun rememberMediaScrollIndicatorState(
    layout: MediaGridLayout,
    gridState: LazyGridState,
): MediaScrollIndicatorState {
    val scope = rememberCoroutineScope()
    val currentLayout = rememberUpdatedState(layout)
    return remember(scope, gridState) {
        MediaScrollIndicatorState(
            scope = scope,
            gridState = gridState,
            layoutProvider = { currentLayout.value },
        )
    }
}

@Composable
internal fun MediaScrollIndicator(
    state: MediaScrollIndicatorState,
    modifier: Modifier = Modifier,
) {
    if (!state.isVisible) {
        return
    }
    MediaScrollIndicator(
        dayId = { state.dayId },
        fraction = { state.fraction },
        isTooltipVisible = { state.isTooltipVisible },
        onDragStateChange = state::onDragStateChange,
        onFractionChange = state::onFractionChange,
        modifier = modifier,
    )
}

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
    val coordinates = remember { ScrollHandleCoordinates() }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .widthIn(min = 158.dp)
            .onGloballyPositioned { coordinates.track = it },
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
                .onGloballyPositioned { coordinates.handle = it }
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
                                val track = coordinates.track
                                val handle = coordinates.handle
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

private class ScrollHandleCoordinates {
    var track: LayoutCoordinates? = null
    var handle: LayoutCoordinates? = null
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

/**
 * Scrolls after the handle, one jump at a time. One dispatcher lives as long as the grid: a jump
 * still pending when the list changes lands by the list it scrolls in, not the one it was asked in.
 */
private class TimelineHandleScrollDispatcher(
    private val scope: CoroutineScope,
    private val gridState: LazyGridState,
    private val layoutProvider: () -> MediaGridLayout,
) {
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
                val gridIndex = layoutProvider().gridIndexAt(next) ?: break
                if (gridIndex == lastGridIndex) continue
                lastGridIndex = gridIndex
                gridState.scrollToItem(gridIndex)
            }
        }
    }
}
