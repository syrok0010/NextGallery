package com.syrok0010.nextgallery.feature.collection

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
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
)

internal val DefaultGridZoomLevels: List<MediaGridZoomLevel> = listOf(
    MediaGridZoomLevel(
        index = 0,
        columns = 2,
        grouping = MediaGridGrouping.Days,
        showBadges = true,
        opensViewerOnTap = true,
    ),
    MediaGridZoomLevel(
        index = 1,
        columns = 3,
        grouping = MediaGridGrouping.Days,
        showBadges = true,
        opensViewerOnTap = true,
    ),
    MediaGridZoomLevel(
        index = 2,
        columns = 4,
        grouping = MediaGridGrouping.Days,
        showBadges = true,
        opensViewerOnTap = true,
    ),
    MediaGridZoomLevel(
        index = 3,
        columns = 6,
        grouping = MediaGridGrouping.Months,
        showBadges = false,
        opensViewerOnTap = true,
    ),
    MediaGridZoomLevel(
        index = 4,
        columns = 15,
        grouping = MediaGridGrouping.Months,
        showBadges = false,
        opensViewerOnTap = false,
    ),
    MediaGridZoomLevel(
        index = 5,
        columns = 20,
        grouping = MediaGridGrouping.Years,
        showBadges = false,
        opensViewerOnTap = false,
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
): MediaGridZoomFrame {
    val maxZ = (levels.size - 1).toFloat()
    val clampedZ = rawZ.coerceIn(0f, maxZ)
    val atMax = clampedZ >= maxZ
    val loIdx = if (atMax) levels.lastIndex else floor(clampedZ).toInt()
    val hiIdx = if (atMax) levels.lastIndex else min(levels.lastIndex, loIdx + 1)
    val t = if (atMax) 0f else clampedZ - loIdx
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

    // Days <-> Months two-phase reveal:
    // - Day labels fade out early (0..0.25) while empty day gaps zip shut over (0..0.85).
    // - Month header slot opens late (0.72..1.0) and month label fades in once open (0.82..1.0).
    // - Months <-> Years: year labels fade in late (0.72..1.0) inside pre-allocated gaps.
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

    val isGestureActive: Boolean
        get() = isPinching || isSnapping

    val settledLevel: MediaGridZoomLevel
        get() = levels[settledLevelIndex]

    private var snapJob: Job? = null

    fun jumpToLevel(levelIndex: Int) {
        snapJob?.cancel()
        snapJob = null
        isPinching = false
        isSnapping = false
        val clamped = levelIndex.coerceIn(0, levels.lastIndex)
        rawZ = clamped.toFloat()
        settledLevelIndex = clamped
    }

    fun onPinchStart(onStart: () -> Unit = {}) {
        snapJob?.cancel()
        snapJob = null
        isSnapping = false
        if (!isPinching) {
            isPinching = true
            onStart()
        }
    }

    fun onPinchZoom(zoomChange: Float) {
        if (zoomChange <= 0f || !zoomChange.isFinite()) return
        val maxZ = (levels.size - 1).toFloat()
        val deltaZ = -(ln(zoomChange) / LN_2) * PinchSensitivity
        rawZ = (rawZ + deltaZ).coerceIn(-OverscrollLimit, maxZ + OverscrollLimit)
    }

    fun onPinchEnd(scope: CoroutineScope, onSettled: (MediaGridZoomLevel) -> Unit = {}) {
        if (!isPinching) return
        isPinching = false
        val targetIndex = rawZ.roundToInt().coerceIn(0, levels.lastIndex)
        val targetZ = targetIndex.toFloat()
        if (abs(rawZ - targetZ) < 0.005f) {
            rawZ = targetZ
            settledLevelIndex = targetIndex
            isSnapping = false
            onSettled(levels[targetIndex])
            return
        }
        isSnapping = true
        snapJob?.cancel()
        snapJob = scope.launch {
            val anim = Animatable(rawZ)
            try {
                anim.animateTo(
                    targetValue = targetZ,
                    animationSpec = tween(
                        durationMillis = SnapDurationMs,
                        easing = FastOutSlowInEasing,
                    ),
                ) {
                    rawZ = value
                }
            } finally {
                rawZ = targetZ
                settledLevelIndex = targetIndex
                isSnapping = false
                onSettled(levels[targetIndex])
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
 * Intercepts two-finger pinch gestures on the grid in [PointerEventPass.Initial] without
 * interfering with single-finger scrolling, taps, or long-press drag selection.
 */
internal fun Modifier.gridPinchZoom(
    zoomState: MediaGridZoomState,
    scope: CoroutineScope,
    enabled: Boolean = true,
    onPinchStart: () -> Unit = {},
    onPinchSettled: (MediaGridZoomLevel) -> Unit = {},
): Modifier =
    if (!enabled) {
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
                                    zoomState.onPinchStart(onPinchStart)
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
                        zoomState.onPinchEnd(scope, onSettled = onPinchSettled)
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
private const val DayTextRevealCutoff = 0.25f
private const val DayGapCollapseEnd = 0.85f
private const val MonthHeaderOpenStart = 0.72f
private const val MonthTextRevealStart = 0.82f
private const val YearTextRevealStart = 0.72f
