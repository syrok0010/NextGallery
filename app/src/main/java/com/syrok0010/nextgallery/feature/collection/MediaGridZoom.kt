package com.syrok0010.nextgallery.feature.collection

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.feature.images.MediaImagePurpose
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Shared grid geometry constants used by both `MediaGrid` and `MediaGridZoomOverlay`. */
internal object MediaGridMetrics {
    val HorizontalPadding = 2.dp
    val BottomPadding = 100.dp
    val TileGap = 1.dp
    val SectionHeaderHeight = 44.dp
}

internal enum class MediaGridGrouping {
    Days,
    Months,
}

internal enum class MediaGridZoomLevel(
    val columns: Int,
    val grouping: MediaGridGrouping,
    val showBadges: Boolean,
    val opensViewerOnTap: Boolean = true,
    val imagePurpose: MediaImagePurpose = MediaImagePurpose.TimelineThumbnail,
) {
    Days2(columns = 2, grouping = MediaGridGrouping.Days, showBadges = true),
    Days3(columns = 3, grouping = MediaGridGrouping.Days, showBadges = true),
    Days4(columns = 4, grouping = MediaGridGrouping.Days, showBadges = true),
    Months6(columns = 6, grouping = MediaGridGrouping.Months, showBadges = false),
    Months15(
        columns = 15,
        grouping = MediaGridGrouping.Months,
        showBadges = false,
        opensViewerOnTap = false,
        imagePurpose = MediaImagePurpose.DenseTimelineThumbnail,
    ),
    ;

    companion object {
        val Default: MediaGridZoomLevel = Days3
        val MonthsTapTarget: MediaGridZoomLevel = Months6

        fun fromOrdinalCoerced(ordinal: Int): MediaGridZoomLevel =
            entries[ordinal.coerceIn(0, entries.lastIndex)]
    }
}

/**
 * Owns the full pinch-to-zoom lifecycle: continuous zoom coordinate, derived [layout], discrete
 * level settlement, focal-point anchor alignment, frame handoff back to `LazyVerticalGrid`, and
 * dense-level tap-to-months zoom-in.
 */
@Stable
internal class MediaGridZoomState(
    private val scope: CoroutineScope,
    private val slotsProvider: () -> List<MediaSlot>,
    private val measured: () -> List<MeasuredGridItem>,
    private val scrollToGridItem: suspend (index: Int, offsetPx: Int) -> Unit,
    initialLevel: MediaGridZoomLevel = MediaGridZoomLevel.Default,
) {
    var rawZ by mutableFloatStateOf(initialLevel.ordinal.toFloat())
        private set
    var anchor by mutableStateOf(MediaGridZoomAnchor(slotIndex = 0, viewportTopPx = 0))
        private set
    var measuredHeaderHeightPx by mutableStateOf<Float?>(null)
        private set
    var settledLevel by mutableStateOf(initialLevel)
        private set

    private val settledGrouping by derivedStateOf { settledLevel.grouping }

    /**
     * Current grid layout derived from the latest slots and [settledLevel]'s grouping.
     * Recomputes automatically when slots or grouping change (not when only columns change).
     */
    val layout: MediaGridLayout by derivedStateOf {
        MediaGridLayout(
            slots = slotsProvider(),
            grouping = settledGrouping,
            measured = measured,
        )
    }

    internal val slots: List<MediaSlot>
        get() = slotsProvider()

    private var isPinching by mutableStateOf(false)
    private var isSnapping by mutableStateOf(false)

    private var pinchStartLevel: MediaGridZoomLevel = initialLevel
    private var settleGeneration: Int = 0
    private var snapJob: Job? = null

    /** True while pinch, tap-zoom animation, or post-settle scroll handoff owns the grid. */
    val isGestureActive: Boolean
        get() = isPinching || isSnapping

    /**
     * Routes tile taps based on the active zoom level: dense overview (15-col Months) smoothly
     * animates zoom-in to 6-col Months at the tapped item (using the same overlay animation as
     * pinch-in) instead of opening the viewer.
     */
    fun onTileTap(item: MediaItem, selectionActive: Boolean, onOpenViewer: (MediaItem) -> Unit) {
        if (settledLevel.opensViewerOnTap || selectionActive) {
            onOpenViewer(item)
            return
        }
        anchor = MediaGridZoomAnchor(
            slotIndex = layout.slotIndexOf(item.mediaId) ?: 0,
            viewportTopPx = 0,
        )
        layout.measuredHeaderHeightPx()?.let { measuredHeaderHeightPx = it }
        settleTo(
            target = MediaGridZoomLevel.MonthsTapTarget,
            durationMs = TapZoomDurationMs,
            scrollTarget = ScrollTarget.MediaAnchor(item.mediaId),
        )
    }

    fun onPinchStart(focalYPx: Float? = null) {
        settleGeneration++
        snapJob?.cancel()
        snapJob = null
        val wasSnapping = isSnapping
        isSnapping = false
        if (!isPinching) {
            pinchStartLevel = settledLevel
            if (!wasSnapping) {
                anchor = layout.anchorAt(focalYPx) ?: MediaGridZoomAnchor(0, 0)
                layout.measuredHeaderHeightPx()?.let { measuredHeaderHeightPx = it }
            }
            isPinching = true
        }
    }

    fun onPinchZoom(zoomChange: Float) {
        if (zoomChange <= 0f || !zoomChange.isFinite()) return
        val maxZ = MediaGridZoomLevel.entries.lastIndex.toFloat()
        val deltaZ = -log2(zoomChange) * PinchSensitivity
        rawZ = (rawZ + deltaZ).coerceIn(-OverscrollLimit, maxZ + OverscrollLimit)
    }

    fun onPinchEnd() {
        if (!isPinching) return
        val target = MediaGridZoomLevel.fromOrdinalCoerced(rawZ.roundToInt())
        val scrollTarget = if (target != pinchStartLevel) {
            ScrollTarget.SlotAnchor(anchor)
        } else {
            ScrollTarget.None
        }
        settleTo(
            target = target,
            durationMs = SnapDurationMs,
            scrollTarget = scrollTarget,
        )
    }

    private fun settleTo(target: MediaGridZoomLevel, durationMs: Int, scrollTarget: ScrollTarget) {
        val targetZ = target.ordinal.toFloat()
        val generation = ++settleGeneration
        snapJob?.cancel()
        isPinching = false
        isSnapping = true
        snapJob = scope.launch {
            try {
                if (abs(rawZ - targetZ) >= 0.005f) {
                    animate(
                        initialValue = rawZ,
                        targetValue = targetZ,
                        animationSpec = tween(
                            durationMillis = durationMs,
                            easing = FastOutSlowInEasing,
                        ),
                    ) { value, _ ->
                        rawZ = value
                    }
                }
                rawZ = targetZ
                settledLevel = target
                if (scrollTarget != ScrollTarget.None) {
                    // `layout` already reflects `target.grouping` via `derivedStateOf`. Wait one
                    // frame for `LazyVerticalGrid` to recompose with the new layout/columns, align
                    // scroll, and wait one more frame to draw behind the overlay before revealing.
                    val scrollPosition = when (scrollTarget) {
                        ScrollTarget.None -> null
                        is ScrollTarget.SlotAnchor -> layout.scrollTargetFor(scrollTarget.anchor)
                        is ScrollTarget.MediaAnchor -> layout.scrollTargetFor(scrollTarget.mediaId)
                    }
                    withFrameNanos { }
                    if (scrollPosition != null) {
                        scrollToGridItem(scrollPosition.first, scrollPosition.second)
                    }
                    withFrameNanos { }
                }
            } finally {
                if (settleGeneration == generation) {
                    isSnapping = false
                    snapJob = null
                }
            }
        }
    }

    private sealed interface ScrollTarget {
        data object None : ScrollTarget
        data class SlotAnchor(val anchor: MediaGridZoomAnchor) : ScrollTarget
        data class MediaAnchor(val mediaId: MediaId) : ScrollTarget
    }
}

@Composable
internal fun rememberMediaGridZoomState(
    slots: List<MediaSlot>,
    gridState: LazyGridState,
): MediaGridZoomState {
    val scope = rememberCoroutineScope()
    val slotsState = rememberUpdatedState(slots)
    return remember(scope, gridState) {
        MediaGridZoomState(
            scope = scope,
            slotsProvider = { slotsState.value },
            measured = { gridState.measuredItems() },
            scrollToGridItem = { index, offsetPx -> gridState.scrollToItem(index, offsetPx) },
        )
    }
}

/**
 * Intercepts two-finger pinch gestures on the grid in [PointerEventPass.Initial] without
 * interfering with single-finger scrolling, taps, or long-press drag selection.
 */
internal fun Modifier.gridPinchZoom(zoomState: MediaGridZoomState, enabled: Boolean): Modifier =
    if (!enabled) {
        this
    } else {
        pointerInput(zoomState) {
            awaitEachGesture {
                var pinchStarted = false
                var accumulatedZoom = 1f
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val pressedCount = event.changes.count { it.pressed }
                        if (pressedCount == 0) break

                        if (pressedCount >= 2) {
                            val zoomChange = event.calculateZoom()
                            if (!pinchStarted) {
                                accumulatedZoom *= zoomChange
                                if (abs(accumulatedZoom - 1f) >= PinchSlop) {
                                    val centroid = event.calculateCentroid(useCurrent = true)
                                    val focalYPx = if (centroid.isSpecified) centroid.y else null
                                    pinchStarted = true
                                    zoomState.onPinchStart(focalYPx = focalYPx)
                                    zoomState.onPinchZoom(accumulatedZoom)
                                }
                            } else if (zoomChange != 1f) {
                                zoomState.onPinchZoom(zoomChange)
                            }
                            event.changes.forEach { it.consume() }
                        } else if (pinchStarted) {
                            // A finger lifted: finish the pinch and snap to the nearest level.
                            event.changes.forEach { it.consume() }
                            break
                        }
                    }
                } finally {
                    if (pinchStarted) {
                        zoomState.onPinchEnd()
                    }
                }
            }
        }
    }

internal fun dayIdToYearMonth(dayId: Int): YearMonth =
    YearMonth.from(LocalDate.ofEpochDay(dayId.toLong()))

private const val PinchSensitivity = 2.2f
private const val PinchSlop = 0.03f
private const val OverscrollLimit = 0.25f
private const val SnapDurationMs = 220
private const val TapZoomDurationMs = 280
