package com.syrok0010.nextgallery.feature.collection

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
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
    val dayTextAlpha: Float,
    val monthHeaderFraction: Float,
    val monthTextAlpha: Float,
    val yearTextAlpha: Float,
)

internal sealed interface ZoomScrollTarget {
    data class SlotAnchor(val slotIndex: Int) : ZoomScrollTarget
    data class MediaAnchor(val mediaId: MediaId) : ZoomScrollTarget
}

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
    // - Months <-> Years: year labels fade in late (0.72..1.0) inside pre-allocated slots.
    val dayTextAlpha = ((DayTextRevealCutoff - t) / DayTextRevealCutoff).coerceIn(0f, 1f)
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
        dayTextAlpha = dayTextAlpha,
        monthHeaderFraction = monthHeaderFraction,
        monthTextAlpha = monthTextAlpha,
        yearTextAlpha = yearTextAlpha,
    )
}

/**
 * Owns the full pinch-to-zoom lifecycle: continuous zoom coordinate, discrete level settlement,
 * 2-frame overlay handoff, scroll-anchor restoration, and dense-level tap-to-months navigation.
 */
@Stable
internal class MediaGridZoomState(
    val levels: List<MediaGridZoomLevel> = DefaultGridZoomLevels,
    initialLevelIndex: Int = DefaultGridZoomLevelIndex,
) {
    private val clampedInitial = initialLevelIndex.coerceIn(0, levels.lastIndex)
    var rawZ by mutableFloatStateOf(clampedInitial.toFloat())
        private set
    var settledLevelIndex by mutableIntStateOf(clampedInitial)
        private set
    var isPinching by mutableStateOf(false)
        private set
    var isSnapping by mutableStateOf(false)
        private set
    var anchorSlotIndex by mutableIntStateOf(0)
        private set
    var pendingScrollTarget by mutableStateOf<ZoomScrollTarget?>(null)
        private set
    var targetLevelIndex by mutableIntStateOf(clampedInitial)
        private set

    val isGestureActive: Boolean
        get() = isPinching || isSnapping

    /** True while pinch, snap handoff, or tap-zoom scroll alignment owns grid scrolling. */
    val isNavigationActive: Boolean
        get() = isGestureActive || pendingScrollTarget != null

    val settledLevel: MediaGridZoomLevel
        get() = levels[settledLevelIndex]

    private var pinchStartLevelIndex: Int = clampedInitial
    private var snapJob: Job? = null

    fun jumpToLevel(levelIndex: Int) {
        snapJob?.cancel()
        snapJob = null
        isPinching = false
        isSnapping = false
        val clamped = levelIndex.coerceIn(0, levels.lastIndex)
        rawZ = clamped.toFloat()
        settledLevelIndex = clamped
        targetLevelIndex = clamped
    }

    /**
     * Routes tile taps based on the active zoom level: dense overview levels (15-col Months and
     * Years) smoothly animate zoom-in to 6-col Months at the tapped item (using the same overlay
     * animation as pinch-in) instead of opening the viewer.
     */
    fun onTileTap(
        item: MediaItem,
        slotIndex: Int,
        selectionActive: Boolean,
        scope: CoroutineScope,
        onOpenViewer: (MediaItem) -> Unit,
    ) {
        if (!settledLevel.opensViewerOnTap && !selectionActive) {
            animateToLevel(
                levelIndex = MonthsTapTargetLevelIndex,
                anchorSlotIndex = slotIndex,
                scrollTarget = ZoomScrollTarget.MediaAnchor(item.mediaId),
                scope = scope,
            )
        } else {
            onOpenViewer(item)
        }
    }

    fun animateToLevel(
        levelIndex: Int,
        anchorSlotIndex: Int,
        scrollTarget: ZoomScrollTarget,
        scope: CoroutineScope,
    ) {
        val clamped = levelIndex.coerceIn(0, levels.lastIndex)
        val targetZ = clamped.toFloat()
        if (clamped == settledLevelIndex && !isGestureActive) {
            pendingScrollTarget = scrollTarget
            return
        }
        snapJob?.cancel()
        isPinching = false
        this.anchorSlotIndex = anchorSlotIndex
        targetLevelIndex = clamped
        isSnapping = true
        val levelSpan = abs(rawZ - targetZ)
        val durationMs = (
            TapZoomBaseDurationMs +
                (levelSpan - 1f).coerceAtLeast(0f) *
                TapZoomExtraPerLevelMs
            ).roundToInt()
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
                    }
                }
                rawZ = targetZ
                settledLevelIndex = clamped
                pendingScrollTarget = scrollTarget
                // Keep the overlay visible for 2 frames while LazyVerticalGrid switches
                // columns/grouping, aligns scroll, and binds cached thumbnails behind it.
                withFrameNanos { }
                withFrameNanos { }
            } finally {
                rawZ = targetZ
                settledLevelIndex = clamped
                isSnapping = false
            }
        }
    }

    fun consumePendingScrollTarget() {
        pendingScrollTarget = null
    }

    fun onPinchStart(anchorSlotIndex: Int = 0) {
        snapJob?.cancel()
        snapJob = null
        isSnapping = false
        if (!isPinching) {
            pinchStartLevelIndex = settledLevelIndex
            this.anchorSlotIndex = anchorSlotIndex
            isPinching = true
        }
    }

    fun onPinchZoom(zoomChange: Float) {
        if (zoomChange <= 0f || !zoomChange.isFinite()) return
        val maxZ = (levels.size - 1).toFloat()
        val deltaZ = -(ln(zoomChange) / LN_2) * PinchSensitivity
        rawZ = (rawZ + deltaZ).coerceIn(-OverscrollLimit, maxZ + OverscrollLimit)
    }

    fun onPinchEnd(scope: CoroutineScope) {
        if (!isPinching) return
        isPinching = false
        val targetIndex = rawZ.roundToInt().coerceIn(0, levels.lastIndex)
        val targetZ = targetIndex.toFloat()
        targetLevelIndex = targetIndex
        isSnapping = true
        snapJob?.cancel()
        snapJob = scope.launch {
            try {
                if (abs(rawZ - targetZ) >= 0.005f) {
                    val anim = Animatable(rawZ)
                    anim.animateTo(
                        targetValue = targetZ,
                        animationSpec = tween(
                            durationMillis = SnapDurationMs,
                            easing = FastOutSlowInEasing,
                        ),
                    ) {
                        rawZ = value
                    }
                }
                rawZ = targetZ
                val levelChanged = targetIndex != pinchStartLevelIndex
                settledLevelIndex = targetIndex
                if (levelChanged) {
                    pendingScrollTarget = ZoomScrollTarget.SlotAnchor(anchorSlotIndex)
                    // Keep the overlay visible for 2 frames while LazyVerticalGrid switches
                    // columns/grouping, aligns scroll, and binds cached thumbnails behind it.
                    withFrameNanos { }
                    withFrameNanos { }
                }
            } finally {
                rawZ = targetZ
                settledLevelIndex = targetIndex
                isSnapping = false
            }
        }
    }
}

@Composable
internal fun rememberMediaGridZoomState(
    levels: List<MediaGridZoomLevel> = DefaultGridZoomLevels,
    initialLevelIndex: Int = DefaultGridZoomLevelIndex,
): MediaGridZoomState =
    remember(levels, initialLevelIndex) {
        MediaGridZoomState(levels = levels, initialLevelIndex = initialLevelIndex)
    }

/**
 * Aligns [gridState] to any pending zoom scroll target (after pinch settlement or tap-to-months)
 * as soon as [layout] reflects the settled grouping.
 */
@Composable
internal fun BindMediaGridZoomScroll(
    zoomState: MediaGridZoomState,
    layout: MediaGridLayout,
    gridState: LazyGridState,
) {
    val target = zoomState.pendingScrollTarget
    LaunchedEffect(target, layout) {
        val pending = target ?: return@LaunchedEffect
        val gridIndex = when (pending) {
            is ZoomScrollTarget.SlotAnchor -> anchorGridIndexForSlot(layout, pending.slotIndex)
            is ZoomScrollTarget.MediaAnchor -> anchorGridIndexForMediaId(layout, pending.mediaId)
        }
        if (gridIndex != null) {
            gridState.scrollToItem(gridIndex)
        }
        zoomState.consumePendingScrollTarget()
    }
}

internal fun anchorGridIndexForSlot(layout: MediaGridLayout, targetSlotIndex: Int): Int {
    if (layout.items.isEmpty()) return 0
    val itemIndex = layout.items.indexOfFirst { item ->
        item is MediaGridItem.Slot && item.slotIndex >= targetSlotIndex
    }
    return includeLeadingHeader(layout, itemIndex)
}

internal fun anchorGridIndexForMediaId(layout: MediaGridLayout, mediaId: MediaId): Int? {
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
@Composable
internal fun Modifier.gridPinchZoom(
    zoomState: MediaGridZoomState,
    enabled: Boolean = true,
    anchorSlotProvider: () -> Int = { 0 },
): Modifier {
    val scope = rememberCoroutineScope()
    val currentAnchorSlotProvider by rememberUpdatedState(anchorSlotProvider)
    return if (!enabled) {
        this
    } else {
        pointerInput(zoomState, scope) {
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
                                    zoomState.onPinchStart(currentAnchorSlotProvider())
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
                        zoomState.onPinchEnd(scope)
                    }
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
private const val SnapDurationMs = 220
private const val TapZoomBaseDurationMs = 280
private const val TapZoomExtraPerLevelMs = 100
private const val DayTextRevealCutoff = 0.25f
private const val DayGapCollapseEnd = 0.85f
private const val MonthHeaderOpenStart = 0.72f
private const val MonthTextRevealStart = 0.82f
private const val YearTextRevealStart = 0.72f
