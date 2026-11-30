package com.syrok0010.nextgallery.feature.collection

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.feature.images.MediaImagePurpose
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal enum class MediaGridGrouping {
    Days,
    Months,
    Years,
}

internal enum class ZoomOverlayBand {
    Days,
    DaysToMonths,
    Months,
    MonthsToYears,
    Years,
}

internal data class MediaGridZoomLevel(
    val index: Int,
    val columns: Int,
    val grouping: MediaGridGrouping,
    val showBadges: Boolean,
    val opensViewerOnTap: Boolean = true,
    val imagePurpose: MediaImagePurpose = MediaImagePurpose.TimelineThumbnail,
)

internal val DefaultGridZoomLevels: List<MediaGridZoomLevel> = listOf(
    MediaGridZoomLevel(
        index = 0,
        columns = 2,
        grouping = MediaGridGrouping.Days,
        showBadges = true,
    ),
    MediaGridZoomLevel(
        index = 1,
        columns = 3,
        grouping = MediaGridGrouping.Days,
        showBadges = true,
    ),
    MediaGridZoomLevel(
        index = 2,
        columns = 4,
        grouping = MediaGridGrouping.Days,
        showBadges = true,
    ),
    MediaGridZoomLevel(
        index = 3,
        columns = 6,
        grouping = MediaGridGrouping.Months,
        showBadges = false,
    ),
    MediaGridZoomLevel(
        index = 4,
        columns = 15,
        grouping = MediaGridGrouping.Months,
        showBadges = false,
        opensViewerOnTap = false,
        imagePurpose = MediaImagePurpose.DenseTimelineThumbnail,
    ),
    MediaGridZoomLevel(
        index = 5,
        columns = 20,
        grouping = MediaGridGrouping.Years,
        showBadges = false,
        opensViewerOnTap = false,
        imagePurpose = MediaImagePurpose.DenseTimelineThumbnail,
    ),
)

internal const val DefaultGridZoomLevelIndex = 1
internal const val MonthsTapTargetLevelIndex = 3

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
    val rows = ceil(itemCount.toFloat() / columns).toInt()
    return rows * tileSizePx + max(0, rows - 1) * gapPx
}

internal fun overlayBandRange(band: ZoomOverlayBand, levels: List<MediaGridZoomLevel>): IntRange {
    val firstDays = levels.indexOfFirst { it.grouping == MediaGridGrouping.Days }.coerceAtLeast(0)
    val lastDays =
        levels.indexOfLast { it.grouping == MediaGridGrouping.Days }.coerceAtLeast(firstDays)
    val firstMonths = levels
        .indexOfFirst { it.grouping == MediaGridGrouping.Months }
        .takeIf { it >= 0 } ?: lastDays
    val lastMonths = levels
        .indexOfLast { it.grouping == MediaGridGrouping.Months }
        .takeIf { it >= 0 } ?: firstMonths
    val firstYears = levels
        .indexOfFirst { it.grouping == MediaGridGrouping.Years }
        .takeIf { it >= 0 } ?: lastMonths
    val lastYears = levels
        .indexOfLast { it.grouping == MediaGridGrouping.Years }
        .takeIf { it >= 0 } ?: firstYears

    return when (band) {
        ZoomOverlayBand.Days -> firstDays..lastDays
        ZoomOverlayBand.DaysToMonths -> lastDays..firstMonths
        ZoomOverlayBand.Months -> firstMonths..lastMonths
        ZoomOverlayBand.MonthsToYears -> lastMonths..firstYears
        ZoomOverlayBand.Years -> firstYears..lastYears
    }
}

/**
 * Resolves the active overlay band with hysteresis at integer level boundaries so snapping onto a
 * boundary (e.g. `4 Days -> 6 Months` landing on `z = 3.0`) never triggers a 1-frame band swap
 * right before handoff back to `LazyVerticalGrid`.
 */
internal fun resolveOverlayBand(
    rawZ: Float,
    previousBand: ZoomOverlayBand?,
    levels: List<MediaGridZoomLevel>,
    preferLowerBandAtBoundary: Boolean = false,
): ZoomOverlayBand {
    if (previousBand != null) {
        val range = overlayBandRange(previousBand, levels)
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

    val maxZ = (levels.size - 1).toFloat()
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
    levels: List<MediaGridZoomLevel> = DefaultGridZoomLevels,
    bandLevelRange: IntRange? = null,
): MediaGridZoomFrame {
    val maxZ = (levels.size - 1).toFloat()
    val clampedZ = rawZ.coerceIn(0f, maxZ)
    val loIdx: Int
    val hiIdx: Int
    val t: Float
    if (bandLevelRange != null && bandLevelRange.first < bandLevelRange.last) {
        val bandMin = bandLevelRange.first.coerceIn(0, levels.lastIndex)
        val bandMax = bandLevelRange.last.coerceIn(bandMin, levels.lastIndex)
        val bandZ = clampedZ.coerceIn(bandMin.toFloat(), bandMax.toFloat())
        if (bandZ >= bandMax.toFloat()) {
            loIdx = (bandMax - 1).coerceAtLeast(bandMin)
            hiIdx = bandMax
            t = 1f
        } else {
            loIdx = floor(bandZ).toInt().coerceIn(bandMin, bandMax - 1)
            hiIdx = (loIdx + 1).coerceAtMost(bandMax)
            t = (bandZ - loIdx).coerceIn(0f, 1f)
        }
    } else {
        val atMax = clampedZ >= maxZ
        loIdx = if (atMax) levels.lastIndex else floor(clampedZ).toInt()
        hiIdx = if (atMax) levels.lastIndex else min(levels.lastIndex, loIdx + 1)
        t = if (atMax) 0f else clampedZ - loIdx
    }
    val lo = levels[loIdx]
    val hi = levels[hiIdx]

    val loTile = tileWidthForColumns(viewportWidthPx, lo.columns, horizontalPaddingPx, gapPx)
    val hiTile = tileWidthForColumns(viewportWidthPx, hi.columns, horizontalPaddingPx, gapPx)
    var tileSize = loTile + (hiTile - loTile) * t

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
    val leavingHeaderAlpha = ((LeavingHeaderCutoff - t) / LeavingHeaderCutoff).coerceIn(0f, 1f)
    val dayHeaderFraction = ((DayGapCollapseEnd - t) / DayGapCollapseEnd).coerceIn(0f, 1f)
    val monthHeaderFraction =
        ((t - MonthHeaderOpenStart) / (1f - MonthHeaderOpenStart)).coerceIn(0f, 1f)
    val monthTextAlpha =
        ((t - MonthTextRevealStart) / (1f - MonthTextRevealStart)).coerceIn(0f, 1f)
    val yearTextAlpha =
        ((t - YearTextRevealStart) / (1f - YearTextRevealStart)).coerceIn(0f, 1f)

    return MediaGridZoomFrame(
        rawZ = rawZ,
        z = clampedZ,
        loLevel = lo,
        hiLevel = hi,
        t = t,
        tileSizePx = tileSize,
        alphaLo = 1f - t,
        alphaHi = t,
        nearestLevel = levels[clampedZ.roundToInt().coerceIn(0, levels.lastIndex)],
        dayHeaderFraction = dayHeaderFraction,
        leavingHeaderAlpha = leavingHeaderAlpha,
        monthHeaderFraction = monthHeaderFraction,
        monthTextAlpha = monthTextAlpha,
        yearTextAlpha = yearTextAlpha,
    )
}

/**
 * Owns the full pinch-to-zoom lifecycle: continuous zoom coordinate, sticky overlay band selection,
 * discrete level settlement, scroll-anchor alignment, frame handoff back to `LazyVerticalGrid`,
 * and dense-level tap-to-months zoom-in.
 */
@Stable
internal class MediaGridZoomState(
    private val scope: CoroutineScope,
    private val scrollToGridIndex: suspend (Int) -> Unit = {},
    val levels: List<MediaGridZoomLevel> = DefaultGridZoomLevels,
    initialLevelIndex: Int = DefaultGridZoomLevelIndex,
) {
    private val clampedInitial = initialLevelIndex.coerceIn(0, levels.lastIndex)
    var layout: MediaGridLayout = MediaGridLayout(emptyList()) { emptyList() }

    var rawZ by mutableFloatStateOf(clampedInitial.toFloat())
        private set
    var anchorSlotIndex by mutableIntStateOf(0)
        private set

    private var settledLevelIndex by mutableIntStateOf(clampedInitial)
    private var isPinching by mutableStateOf(false)
    private var isSnapping by mutableStateOf(false)
    private var latchedBand by mutableStateOf<ZoomOverlayBand?>(null)

    private var pinchStartLevelIndex: Int = clampedInitial
    private var settleGeneration: Int = 0
    private var snapJob: Job? = null

    /** True while pinch, tap-zoom animation, or post-settle scroll handoff owns the grid. */
    val isGestureActive: Boolean
        get() = isPinching || isSnapping

    val settledLevel: MediaGridZoomLevel
        get() = levels[settledLevelIndex]

    /**
     * Active overlay band. Reads only [latchedBand] during a gesture so moving within a band
     * triggers zero recompositions in the overlay.
     */
    val activeBand: ZoomOverlayBand
        get() = latchedBand ?: resolveOverlayBand(rawZ, previousBand = null, levels = levels)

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
        val targetZ = MonthsTapTargetLevelIndex.toFloat()
        val levelSpan = abs(rawZ - targetZ)
        val durationMs = (
            TapZoomBaseDurationMs +
                (levelSpan - 1f).coerceAtLeast(0f) *
                TapZoomExtraPerLevelMs
            ).roundToInt()
        settleTo(
            targetIndex = MonthsTapTargetLevelIndex,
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
            pinchStartLevelIndex = settledLevelIndex
            if (!wasSnapping) {
                anchorSlotIndex = layout.visibleSlots()?.first ?: 0
                latchedBand = null
            }
            isPinching = true
        }
    }

    fun onPinchZoom(zoomChange: Float) {
        if (zoomChange <= 0f || !zoomChange.isFinite()) return
        val maxZ = (levels.size - 1).toFloat()
        val deltaZ = -(ln(zoomChange) / LN_2) * PinchSensitivity
        val nextZ = (rawZ + deltaZ).coerceIn(-OverscrollLimit, maxZ + OverscrollLimit)
        rawZ = nextZ
        latchedBand = resolveOverlayBand(
            rawZ = nextZ,
            previousBand = latchedBand,
            levels = levels,
            preferLowerBandAtBoundary = deltaZ < 0f,
        )
    }

    fun onPinchEnd() {
        if (!isPinching) return
        val targetIndex = rawZ.roundToInt().coerceIn(0, levels.lastIndex)
        val scrollTarget = if (targetIndex != pinchStartLevelIndex) {
            ScrollTarget.SlotAnchor(anchorSlotIndex)
        } else {
            null
        }
        settleTo(
            targetIndex = targetIndex,
            durationMs = SnapDurationMs,
            scrollTarget = scrollTarget,
        )
    }

    private fun settleTo(targetIndex: Int, durationMs: Int, scrollTarget: ScrollTarget?) {
        val clamped = targetIndex.coerceIn(0, levels.lastIndex)
        val targetZ = clamped.toFloat()
        val preferLower = targetZ < rawZ
        val generation = ++settleGeneration
        snapJob?.cancel()
        isPinching = false
        isSnapping = true
        latchedBand = resolveOverlayBand(
            rawZ = rawZ,
            previousBand = latchedBand,
            levels = levels,
            preferLowerBandAtBoundary = preferLower,
        )
        snapJob = scope.launch {
            try {
                if (abs(rawZ - targetZ) >= 0.005f) {
                    val anim = Animatable(rawZ)
                    anim.animateTo(
                        targetValue = targetZ,
                        animationSpec = tween(
                            durationMillis = durationMs,
                            easing = FastOutSlowInEasing,
                        ),
                    ) {
                        rawZ = value
                        latchedBand = resolveOverlayBand(
                            rawZ = value,
                            previousBand = latchedBand,
                            levels = levels,
                            preferLowerBandAtBoundary = preferLower,
                        )
                    }
                }
                rawZ = targetZ
                settledLevelIndex = clamped
                if (scrollTarget != null) {
                    // Wait for composition to commit the settled grouping/columns to `layout` and
                    // `LazyVerticalGrid`, then align scroll and wait one more frame for the grid
                    // to draw cached thumbnails behind the overlay before revealing it.
                    val targetGrouping = levels[clamped].grouping
                    Snapshot.sendApplyNotifications()
                    withFrameNanos { }
                    if (layout.grouping != targetGrouping) {
                        withFrameNanos { }
                    }
                    val gridIndex = when (scrollTarget) {
                        is ScrollTarget.SlotAnchor ->
                            anchorGridIndexForSlot(layout, scrollTarget.slotIndex)

                        is ScrollTarget.MediaAnchor ->
                            anchorGridIndexForMediaId(layout, scrollTarget.mediaId)
                    }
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
        data class SlotAnchor(val slotIndex: Int) : ScrollTarget
        data class MediaAnchor(val mediaId: MediaId) : ScrollTarget
    }
}

@Composable
internal fun rememberMediaGridZoomState(
    gridState: LazyGridState,
    levels: List<MediaGridZoomLevel> = DefaultGridZoomLevels,
    initialLevelIndex: Int = DefaultGridZoomLevelIndex,
): MediaGridZoomState {
    val scope = rememberCoroutineScope()
    return remember(scope, gridState, levels, initialLevelIndex) {
        MediaGridZoomState(
            scope = scope,
            scrollToGridIndex = { index -> gridState.scrollToItem(index) },
            levels = levels,
            initialLevelIndex = initialLevelIndex,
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
internal fun Modifier.gridPinchZoom(
    zoomState: MediaGridZoomState,
    enabled: Boolean = true,
): Modifier =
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

internal fun dayIdToMonthId(dayId: Int): Int {
    val date = LocalDate.ofEpochDay(dayId.toLong())
    return date.year * 12 + (date.monthValue - 1)
}

internal fun dayIdToYear(dayId: Int): Int = LocalDate.ofEpochDay(dayId.toLong()).year

internal fun monthIdToLocalDate(monthId: Int): LocalDate {
    val year = Math.floorDiv(monthId, 12)
    val month = Math.floorMod(monthId, 12) + 1
    return LocalDate.of(year, month, 1)
}

private const val LN_2 = 0.6931472f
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
