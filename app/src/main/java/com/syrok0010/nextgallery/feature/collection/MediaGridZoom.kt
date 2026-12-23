package com.syrok0010.nextgallery.feature.collection

import androidx.annotation.VisibleForTesting
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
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
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.feature.images.MediaImagePurpose
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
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
    None,
    Days,
    Months,
}

/**
 * Timeline zoom levels (`2 / 3 / 4` Days, `7 / 12` Months).
 */
internal enum class MediaGridZoomLevel(
    val columns: Int,
    val grouping: MediaGridGrouping,
    val zoomsOnTap: Boolean = false,
    val prefetchLocalThumbnails: Boolean = true,
    val imagePurpose: MediaImagePurpose = MediaImagePurpose.TimelineThumbnail,
) {
    Days2(
        columns = 2,
        grouping = MediaGridGrouping.Days,
        imagePurpose = MediaImagePurpose.LargeTimelineThumbnail,
    ),
    Days3(columns = 3, grouping = MediaGridGrouping.Days),
    Days4(columns = 4, grouping = MediaGridGrouping.Days),
    Months7(
        columns = 7,
        grouping = MediaGridGrouping.Months,
        imagePurpose = MediaImagePurpose.CompactTimelineThumbnail,
    ),
    Months12(
        columns = 12,
        grouping = MediaGridGrouping.Months,
        zoomsOnTap = true,
        prefetchLocalThumbnails = false,
        imagePurpose = MediaImagePurpose.DenseTimelineThumbnail,
    ),
    ;

    companion object {
        val Default: MediaGridZoomLevel = Days3
        val MonthsTapTarget: MediaGridZoomLevel = Months7
    }
}

internal enum class MediaGridZoomRange(val lastLevel: MediaGridZoomLevel) {
    UpToFourColumns(MediaGridZoomLevel.Days4),
    Full(MediaGridZoomLevel.Months12),
    ;

    val maxZ = lastLevel.ordinal.toFloat()
}

/**
 * Resolves the discrete target level on pinch release using Samsung's directional hysteresis:
 * moving forward commits after 20% progress; reversing reverts until 80%.
 */
@VisibleForTesting
internal fun MediaGridZoomRange.resolveSnapTarget(
    rawZ: Float,
    lastDeltaZ: Float,
): MediaGridZoomLevel {
    val levels = MediaGridZoomLevel.entries
    val clampedZ = rawZ.coerceIn(0f, maxZ)
    if (clampedZ <= 0f) return levels.first()
    if (clampedZ >= maxZ) return lastLevel
    val loIdx = floor(clampedZ).toInt()
    val hiIdx = loIdx + 1
    val t = (clampedZ - loIdx).coerceIn(0f, 1f)
    val targetIdx = if (lastDeltaZ >= 0f) {
        if (t >= SnapCommitThreshold) hiIdx else loIdx
    } else {
        if (t <= SnapRevertThreshold) loIdx else hiIdx
    }
    return levels[targetIdx]
}

/**
 * Owns the full pinch-to-zoom lifecycle: continuous zoom coordinate, derived [layout], directional
 * level settlement, focal-point anchor alignment, frame handoff back to `LazyVerticalGrid`, and
 * dense-level tap-to-months zoom-in.
 */
@Stable
internal class MediaGridZoomState(
    private val scope: CoroutineScope,
    private val slotsProvider: () -> List<MediaSlot>,
    private val measured: () -> List<MeasuredGridItem>,
    private val scrollToGridItem: suspend (index: Int, offsetPx: Int) -> Unit,
    val zoomRange: MediaGridZoomRange,
    private val groupingPolicyProvider: () -> MediaGridGroupingPolicy,
    initialLevel: MediaGridZoomLevel = MediaGridZoomLevel.Default,
) {
    init {
        require(initialLevel <= zoomRange.lastLevel)
    }

    var rawZ by mutableFloatStateOf(initialLevel.ordinal.toFloat())
        private set
    var anchor by mutableStateOf(MediaGridZoomAnchor(slotIndex = 0, viewportTopPx = 0))
        private set
    var measuredHeaderHeightPx by mutableStateOf<Float?>(null)
        private set
    var settledLevel by mutableStateOf(initialLevel)
        private set

    private val settledGrouping by derivedStateOf { groupingFor(settledLevel) }

    internal val groupingPolicy: MediaGridGroupingPolicy
        get() = groupingPolicyProvider()

    internal fun groupingFor(level: MediaGridZoomLevel): MediaGridGrouping =
        groupingPolicyProvider().groupingFor(level)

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
    private var lastDeltaZ: Float = 0f
    private var settleGeneration: Int = 0
    private var snapJob: Job? = null

    /** True while pinch, tap-zoom animation, or post-settle scroll handoff owns the grid. */
    val isGestureActive: Boolean
        get() = isPinching || isSnapping

    /**
     * Routes tile taps based on the active zoom level: dense overview (12-col Months) smoothly
     * animates zoom-in to 7-col Months anchored at the tapped item instead of opening the viewer.
     */
    fun onTileTap(item: MediaItem, selectionActive: Boolean, onActivate: (MediaItem) -> Unit) {
        if (!settledLevel.zoomsOnTap || selectionActive) {
            onActivate(item)
            return
        }
        val tapAnchor = layout.anchorFor(item.mediaId) ?: MediaGridZoomAnchor(0, 0)
        anchor = tapAnchor
        layout.measuredHeaderHeightPx()?.let { measuredHeaderHeightPx = it }
        settleTo(
            target = MediaGridZoomLevel.MonthsTapTarget,
            durationMs = TapZoomDurationMs,
            scrollAnchor = tapAnchor,
        )
    }

    fun onPinchStart(focalYPx: Float? = null, focalXPx: Float? = null) {
        settleGeneration++
        snapJob?.cancel()
        snapJob = null
        val wasSnapping = isSnapping
        isSnapping = false
        if (!isPinching) {
            pinchStartLevel = settledLevel
            lastDeltaZ = 0f
            if (!wasSnapping) {
                anchor = layout.anchorAt(focalYPx = focalYPx, focalXPx = focalXPx)
                    ?: MediaGridZoomAnchor(0, 0)
                layout.measuredHeaderHeightPx()?.let { measuredHeaderHeightPx = it }
            }
            isPinching = true
        }
    }

    /**
     * Advances [rawZ] from a finger-span delta in pixels (`currentSpan - previousSpan`), where one
     * full level transition equals `viewportWidthPx / 2.5f` (Samsung `MultiDepthPinchAnimationHandler`).
     */
    fun onPinchSpanDelta(spanDeltaPx: Float, viewportWidthPx: Float) {
        if (!spanDeltaPx.isFinite() || viewportWidthPx <= 0f) return
        val stepDelta = (-spanDeltaPx / (viewportWidthPx / SpanPerLevelDivisor))
            .coerceIn(-MaxStepDeltaPerEvent, MaxStepDeltaPerEvent)
        if (stepDelta != 0f) {
            lastDeltaZ = stepDelta
        }
        rawZ = (rawZ + stepDelta).coerceIn(-OverscrollLimit, zoomRange.maxZ + OverscrollLimit)
    }

    fun onPinchEnd() {
        if (!isPinching) return
        val target = zoomRange.resolveSnapTarget(rawZ = rawZ, lastDeltaZ = lastDeltaZ)
        settleTo(
            target = target,
            durationMs = SnapDurationMs,
            scrollAnchor = anchor.takeIf { target != pinchStartLevel },
        )
    }

    private fun settleTo(
        target: MediaGridZoomLevel,
        durationMs: Int,
        scrollAnchor: MediaGridZoomAnchor?,
    ) {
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
                            easing = SnapEasing,
                        ),
                    ) { value, _ ->
                        rawZ = value
                    }
                }
                rawZ = targetZ
                settledLevel = target
                if (scrollAnchor != null) {
                    // `layout` already reflects `target.grouping` via `derivedStateOf`. Wait one
                    // frame for `LazyVerticalGrid` to recompose with the new layout/columns, align
                    // scroll, and wait one more frame to draw behind the overlay before revealing.
                    val scrollPosition = layout.scrollTargetFor(scrollAnchor)
                    withFrameNanos { }
                    scrollToGridItem(scrollPosition.first, scrollPosition.second)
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
}

@Composable
internal fun rememberMediaGridZoomState(
    slots: List<MediaSlot>,
    gridState: LazyGridState,
    presentation: MediaGridPresentation,
): MediaGridZoomState {
    val scope = rememberCoroutineScope()
    val slotsState = rememberUpdatedState(slots)
    val groupingPolicyState = rememberUpdatedState(presentation.groupingPolicy)
    return remember(scope, gridState, presentation.zoomRange) {
        MediaGridZoomState(
            scope = scope,
            slotsProvider = { slotsState.value },
            zoomRange = presentation.zoomRange,
            groupingPolicyProvider = { groupingPolicyState.value },
            measured = { gridState.measuredItems() },
            scrollToGridItem = { index, offsetPx -> gridState.scrollToItem(index, offsetPx) },
        )
    }
}

/**
 * Intercepts two-finger pinch gestures on the grid in [PointerEventPass.Initial] without
 * interfering with single-finger scrolling, taps, or long-press drag selection.
 */
internal fun Modifier.gridPinchZoom(
    zoomState: MediaGridZoomState,
    enabled: State<Boolean>,
): Modifier =
    pointerInput(zoomState, enabled) {
        val touchSlopPx = viewConfiguration.touchSlop
        awaitEachGesture {
            var pinchStarted = false
            var firstSpanPx: Float? = null
            var previousSpanPx: Float? = null
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pressedCount = event.changes.count { it.pressed }
                    if (pressedCount == 0) break

                    if (!enabled.value) {
                        if (pinchStarted) {
                            event.changes.forEach { it.consume() }
                            break
                        }
                        continue
                    }

                    if (pressedCount >= 2) {
                        val spanPx = calculatePointerSpanPx(event)
                        if (spanPx != null) {
                            val viewportWidthPx = size.width.toFloat().coerceAtLeast(1f)
                            if (!pinchStarted) {
                                val initialSpan = firstSpanPx ?: spanPx.also { firstSpanPx = it }
                                val totalDelta = spanPx - initialSpan
                                if (abs(totalDelta) >= touchSlopPx) {
                                    val centroid = event.calculateCentroid(useCurrent = true)
                                    val focalXPx = if (centroid.isSpecified) centroid.x else null
                                    val focalYPx = if (centroid.isSpecified) centroid.y else null
                                    pinchStarted = true
                                    previousSpanPx = spanPx
                                    zoomState.onPinchStart(
                                        focalYPx = focalYPx,
                                        focalXPx = focalXPx,
                                    )
                                    zoomState.onPinchSpanDelta(
                                        spanDeltaPx = totalDelta.coerceIn(
                                            -MaxSpanDeltaPerEventPx,
                                            MaxSpanDeltaPerEventPx,
                                        ),
                                        viewportWidthPx = viewportWidthPx,
                                    )
                                }
                            } else {
                                val prev = previousSpanPx ?: spanPx
                                val delta = spanPx - prev
                                if (abs(delta) > MinSpanJitterPx) {
                                    previousSpanPx = spanPx
                                    zoomState.onPinchSpanDelta(
                                        spanDeltaPx = delta.coerceIn(
                                            -MaxSpanDeltaPerEventPx,
                                            MaxSpanDeltaPerEventPx,
                                        ),
                                        viewportWidthPx = viewportWidthPx,
                                    )
                                }
                            }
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

/** Average diameter of pressed pointers around their centroid (matches `ScaleGestureDetector.currentSpan`). */
private fun calculatePointerSpanPx(event: PointerEvent): Float? {
    val centroid = event.calculateCentroid(useCurrent = true)
    if (!centroid.isSpecified) return null
    var sumDistance = 0f
    var count = 0
    for (change in event.changes) {
        if (change.pressed) {
            sumDistance += hypot(
                change.position.x - centroid.x,
                change.position.y - centroid.y,
            )
            count++
        }
    }
    if (count < 2) return null
    return (sumDistance / count) * 2f
}

internal fun dayIdToYearMonth(dayId: Int): YearMonth =
    YearMonth.from(LocalDate.ofEpochDay(dayId.toLong()))

private const val SpanPerLevelDivisor = 2.5f
private const val MaxStepDeltaPerEvent = 0.2f
private const val MaxSpanDeltaPerEventPx = 50f
private const val MinSpanJitterPx = 1f
private const val OverscrollLimit = 0.25f
private const val SnapCommitThreshold = 0.2f
private const val SnapRevertThreshold = 0.8f
private const val SnapDurationMs = 350
private const val TapZoomDurationMs = 250
private val SnapEasing = CubicBezierEasing(0.33f, 0.0f, 0.2f, 1.0f)
