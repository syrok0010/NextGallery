package com.syrok0010.nextgallery.feature.collection

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.feature.images.MediaImagePurpose
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.min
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
    Years,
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
    Years20(
        columns = 20,
        grouping = MediaGridGrouping.Years,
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

internal enum class ZoomOverlayBand(
    val firstLevel: MediaGridZoomLevel,
    val lastLevel: MediaGridZoomLevel,
) {
    Days(MediaGridZoomLevel.Days2, MediaGridZoomLevel.Days4),
    DaysToMonths(MediaGridZoomLevel.Days4, MediaGridZoomLevel.Months6),
    Months(MediaGridZoomLevel.Months6, MediaGridZoomLevel.Months15),
    MonthsToYears(MediaGridZoomLevel.Months15, MediaGridZoomLevel.Years20),
    Years(MediaGridZoomLevel.Years20, MediaGridZoomLevel.Years20),
    ;

    val levelRange: IntRange
        get() = firstLevel.ordinal..lastLevel.ordinal
}

internal data class MediaGridZoomFrame(
    val rawZ: Float,
    val z: Float,
    val loLevel: MediaGridZoomLevel,
    val hiLevel: MediaGridZoomLevel,
    val t: Float,
    val tileSizePx: Float,
    val alphaLo: Float,
    val alphaHi: Float,
    val nearestLevel: MediaGridZoomLevel,
    val dayHeaderFraction: Float,
    val leavingHeaderAlpha: Float,
    val monthHeaderFraction: Float,
    val monthTextAlpha: Float,
    val yearTextAlpha: Float,
)

internal fun tileWidthForColumns(
    viewportWidthPx: Float,
    columns: Int,
    horizontalPaddingPx: Float,
    gapPx: Float,
): Float {
    val usable = (viewportWidthPx - horizontalPaddingPx * 2f - gapPx * (columns - 1)).coerceAtLeast(
        1f,
    )
    return usable / columns
}

internal fun gridBodyHeightPx(
    itemCount: Int,
    columns: Int,
    tileSizePx: Float,
    gapPx: Float,
): Float {
    if (itemCount <= 0) return 0f
    val rows = (itemCount + columns - 1) / columns
    return rows * tileSizePx + (rows - 1).coerceAtLeast(0) * gapPx
}

/**
 * Resolves the active overlay band with hysteresis at integer level boundaries so snapping onto a
 * boundary (e.g. `Days4 -> Months6` landing on `z = 3.0`) never triggers a 1-frame band swap
 * right before handoff back to `LazyVerticalGrid`.
 */
internal fun resolveOverlayBand(
    rawZ: Float,
    previousBand: ZoomOverlayBand?,
    preferLowerBandAtBoundary: Boolean = false,
): ZoomOverlayBand {
    val levels = MediaGridZoomLevel.entries
    if (previousBand != null) {
        val range = previousBand.levelRange
        val minAllowed = if (previousBand == ZoomOverlayBand.Days) {
            Float.NEGATIVE_INFINITY
        } else {
            range.first.toFloat() - BandBoundaryEpsilon
        }
        val maxAllowed = if (previousBand == ZoomOverlayBand.Years) {
            Float.POSITIVE_INFINITY
        } else {
            range.last.toFloat() + BandBoundaryEpsilon
        }
        if (rawZ in minAllowed..maxAllowed) {
            return previousBand
        }
    }

    val maxZ = levels.lastIndex.toFloat()
    val effectiveZ = if (preferLowerBandAtBoundary && rawZ > 0f && rawZ <= maxZ) {
        (rawZ - BandBoundaryEpsilon * 2f).coerceAtLeast(0f)
    } else {
        rawZ
    }
    val clampedZ = effectiveZ.coerceIn(0f, maxZ)
    val atMax = clampedZ >= maxZ
    val loIdx = if (atMax) levels.lastIndex else floor(clampedZ).toInt()
    val hiIdx = if (atMax) levels.lastIndex else min(levels.lastIndex, loIdx + 1)
    val lo = levels[loIdx]
    val hi = levels[hiIdx]
    return when {
        lo.grouping == MediaGridGrouping.Days && hi.grouping == MediaGridGrouping.Days ->
            ZoomOverlayBand.Days

        lo.grouping == MediaGridGrouping.Days && hi.grouping == MediaGridGrouping.Months ->
            ZoomOverlayBand.DaysToMonths

        lo.grouping == MediaGridGrouping.Months && hi.grouping == MediaGridGrouping.Months ->
            ZoomOverlayBand.Months

        lo.grouping == MediaGridGrouping.Months && hi.grouping == MediaGridGrouping.Years ->
            ZoomOverlayBand.MonthsToYears

        else -> ZoomOverlayBand.Years
    }
}

internal fun computeGridZoomFrame(
    rawZ: Float,
    viewportWidthPx: Float,
    horizontalPaddingPx: Float,
    gapPx: Float,
    band: ZoomOverlayBand,
): MediaGridZoomFrame {
    val levels = MediaGridZoomLevel.entries
    val maxZ = levels.lastIndex.toFloat()
    val clampedZ = rawZ.coerceIn(0f, maxZ)
    val bandMin = band.firstLevel.ordinal
    val bandMax = band.lastLevel.ordinal
    val bandZ = clampedZ.coerceIn(bandMin.toFloat(), bandMax.toFloat())
    val loIdx: Int
    val hiIdx: Int
    val t: Float
    when {
        bandMin == bandMax -> {
            loIdx = bandMin
            hiIdx = bandMin
            t = 0f
        }

        bandZ >= bandMax.toFloat() -> {
            loIdx = bandMax - 1
            hiIdx = bandMax
            t = 1f
        }

        else -> {
            loIdx = floor(bandZ).toInt().coerceIn(bandMin, bandMax - 1)
            hiIdx = (loIdx + 1).coerceAtMost(bandMax)
            t = (bandZ - loIdx).coerceIn(0f, 1f)
        }
    }
    val lo = levels[loIdx]
    val hi = levels[hiIdx]

    val loTile = tileWidthForColumns(viewportWidthPx, lo.columns, horizontalPaddingPx, gapPx)
    val hiTile = tileWidthForColumns(viewportWidthPx, hi.columns, horizontalPaddingPx, gapPx)
    var tileSize = lerp(loTile, hiTile, t)

    // Soft rubber-band resistance past the outermost discrete levels.
    if (rawZ < 0f) {
        tileSize *= 1f + min(0.14f, -rawZ * 0.45f)
    } else if (rawZ > maxZ) {
        tileSize *= 1f - min(0.10f, (rawZ - maxZ) * 0.35f)
    }

    // Two-phase header reveals:
    // - Days <-> Months: day labels fade out early (0..0.25) while empty day gaps zip shut
    //   (0..0.85); month header opens late (0.72..1.0) and its label fades in (0.82..1.0).
    // - Months <-> Years: month labels fade out early (0..0.25); year labels fade in late (0.72..1.0).
    return MediaGridZoomFrame(
        rawZ = rawZ,
        z = clampedZ,
        loLevel = lo,
        hiLevel = hi,
        t = t,
        tileSizePx = tileSize,
        alphaLo = 1f - t,
        alphaHi = t,
        nearestLevel = MediaGridZoomLevel.fromOrdinalCoerced(clampedZ.roundToInt()),
        dayHeaderFraction = clampedProgress(from = DayGapCollapseEnd, to = 0f, value = t),
        leavingHeaderAlpha = clampedProgress(from = LeavingHeaderCutoff, to = 0f, value = t),
        monthHeaderFraction = clampedProgress(from = MonthHeaderOpenStart, to = 1f, value = t),
        monthTextAlpha = clampedProgress(from = MonthTextRevealStart, to = 1f, value = t),
        yearTextAlpha = clampedProgress(from = YearTextRevealStart, to = 1f, value = t),
    )
}

private fun clampedProgress(from: Float, to: Float, value: Float): Float =
    ((value - from) / (to - from)).coerceIn(0f, 1f)

/**
 * Owns the full pinch-to-zoom lifecycle: continuous zoom coordinate, derived [layout], sticky
 * overlay band selection, discrete level settlement, scroll-anchor alignment, frame handoff back
 * to `LazyVerticalGrid`, and dense-level tap-to-months zoom-in.
 */
@Stable
internal class MediaGridZoomState(
    private val scope: CoroutineScope,
    private val slotsProvider: () -> List<MediaSlot>,
    private val measured: () -> List<MeasuredGridItem>,
    private val scrollToGridIndex: suspend (Int) -> Unit,
    initialLevel: MediaGridZoomLevel = MediaGridZoomLevel.Default,
) {
    var rawZ by mutableFloatStateOf(initialLevel.ordinal.toFloat())
        private set
    var anchorSlotIndex by mutableIntStateOf(0)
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
    private var latchedBand by mutableStateOf<ZoomOverlayBand?>(null)

    private var pinchStartLevel: MediaGridZoomLevel = initialLevel
    private var settleGeneration: Int = 0
    private var snapJob: Job? = null

    /** True while pinch, tap-zoom animation, or post-settle scroll handoff owns the grid. */
    val isGestureActive: Boolean
        get() = isPinching || isSnapping

    /**
     * Active overlay band. Reads only [latchedBand] during a gesture so moving within a band
     * triggers zero recompositions in the overlay.
     */
    val activeBand: ZoomOverlayBand
        get() = latchedBand ?: resolveOverlayBand(rawZ, previousBand = null)

    /**
     * Routes tile taps based on the active zoom level: dense overview levels (15-col Months and
     * Years) smoothly animate zoom-in to 6-col Months at the tapped item (using the same overlay
     * animation as pinch-in) instead of opening the viewer.
     */
    fun onTileTap(item: MediaItem, selectionActive: Boolean, onOpenViewer: (MediaItem) -> Unit) {
        if (settledLevel.opensViewerOnTap || selectionActive) {
            onOpenViewer(item)
            return
        }
        anchorSlotIndex = layout.slotIndexOf(item.mediaId) ?: 0
        val target = MediaGridZoomLevel.MonthsTapTarget
        val levelSpan = abs(rawZ - target.ordinal.toFloat())
        val durationMs = (
            TapZoomBaseDurationMs +
                (levelSpan - 1f).coerceAtLeast(0f) *
                TapZoomExtraPerLevelMs
            ).roundToInt()
        settleTo(
            target = target,
            durationMs = durationMs,
            scrollTarget = ScrollTarget.MediaAnchor(item.mediaId),
        )
    }

    fun onPinchStart() {
        settleGeneration++
        snapJob?.cancel()
        snapJob = null
        val wasSnapping = isSnapping
        isSnapping = false
        if (!isPinching) {
            pinchStartLevel = settledLevel
            if (!wasSnapping) {
                anchorSlotIndex = layout.visibleSlots()?.first ?: 0
                latchedBand = null
            }
            isPinching = true
        }
    }

    fun onPinchZoom(zoomChange: Float) {
        if (zoomChange <= 0f || !zoomChange.isFinite()) return
        val maxZ = MediaGridZoomLevel.entries.lastIndex.toFloat()
        val deltaZ = -log2(zoomChange) * PinchSensitivity
        val nextZ = (rawZ + deltaZ).coerceIn(-OverscrollLimit, maxZ + OverscrollLimit)
        rawZ = nextZ
        latchedBand = resolveOverlayBand(
            rawZ = nextZ,
            previousBand = latchedBand,
            preferLowerBandAtBoundary = deltaZ < 0f,
        )
    }

    fun onPinchEnd() {
        if (!isPinching) return
        val target = MediaGridZoomLevel.fromOrdinalCoerced(rawZ.roundToInt())
        val scrollTarget = if (target != pinchStartLevel) {
            ScrollTarget.SlotAnchor(anchorSlotIndex)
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
        val preferLower = targetZ < rawZ
        val generation = ++settleGeneration
        snapJob?.cancel()
        isPinching = false
        isSnapping = true
        latchedBand = resolveOverlayBand(
            rawZ = rawZ,
            previousBand = latchedBand,
            preferLowerBandAtBoundary = preferLower,
        )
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
                        latchedBand = resolveOverlayBand(
                            rawZ = value,
                            previousBand = latchedBand,
                            preferLowerBandAtBoundary = preferLower,
                        )
                    }
                }
                rawZ = targetZ
                settledLevel = target
                if (scrollTarget != ScrollTarget.None) {
                    // `layout` already reflects `target.grouping` via `derivedStateOf`. Wait one
                    // frame for `LazyVerticalGrid` to recompose with the new layout/columns, align
                    // scroll, and wait one more frame to draw behind the overlay before revealing.
                    val gridIndex = when (scrollTarget) {
                        ScrollTarget.None -> null

                        is ScrollTarget.SlotAnchor ->
                            anchorGridIndexForSlot(layout, scrollTarget.slotIndex)

                        is ScrollTarget.MediaAnchor ->
                            anchorGridIndexForMediaId(layout, scrollTarget.mediaId)
                    }
                    withFrameNanos { }
                    if (gridIndex != null) {
                        scrollToGridIndex(gridIndex)
                    }
                    withFrameNanos { }
                }
            } finally {
                if (settleGeneration == generation) {
                    isSnapping = false
                    latchedBand = null
                    snapJob = null
                }
            }
        }
    }

    private sealed interface ScrollTarget {
        data object None : ScrollTarget
        data class SlotAnchor(val slotIndex: Int) : ScrollTarget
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
            scrollToGridIndex = { index -> gridState.scrollToItem(index) },
        )
    }
}

private fun anchorGridIndexForSlot(layout: MediaGridLayout, targetSlotIndex: Int): Int {
    if (layout.items.isEmpty()) return 0
    val itemIndex = layout.items.indexOfFirst { item ->
        item is MediaGridItem.Slot && item.slotIndex >= targetSlotIndex
    }
    return includeLeadingHeader(layout, itemIndex)
}

private fun anchorGridIndexForMediaId(layout: MediaGridLayout, mediaId: MediaId): Int? {
    val itemIndex = layout.gridIndexOf(mediaId) ?: return null
    return includeLeadingHeader(layout, itemIndex)
}

private fun includeLeadingHeader(layout: MediaGridLayout, itemIndex: Int): Int {
    if (itemIndex <= 0) return 0
    return when (layout.items[itemIndex - 1]) {
        is MediaGridItem.DayHeader,
        is MediaGridItem.MonthHeader,
        is MediaGridItem.YearHeader,
        -> itemIndex - 1

        is MediaGridItem.Slot -> itemIndex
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
                                    pinchStarted = true
                                    zoomState.onPinchStart()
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

internal fun dayIdToYear(dayId: Int): Int = LocalDate.ofEpochDay(dayId.toLong()).year

private const val PinchSensitivity = 2.2f
private const val PinchSlop = 0.03f
private const val OverscrollLimit = 0.25f
private const val BandBoundaryEpsilon = 0.001f
private const val SnapDurationMs = 220
private const val TapZoomBaseDurationMs = 280
private const val TapZoomExtraPerLevelMs = 100
private const val LeavingHeaderCutoff = 0.25f
private const val DayGapCollapseEnd = 0.85f
private const val MonthHeaderOpenStart = 0.72f
private const val MonthTextRevealStart = 0.82f
private const val YearTextRevealStart = 0.72f
