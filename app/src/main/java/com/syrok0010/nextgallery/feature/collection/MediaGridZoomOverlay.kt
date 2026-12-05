package com.syrok0010.nextgallery.feature.collection

import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.fastMap
import androidx.compose.ui.util.fastMapIndexed
import androidx.compose.ui.util.lerp
import com.syrok0010.nextgallery.feature.images.MediaAssetImage
import com.syrok0010.nextgallery.feature.images.MediaImagePurpose
import com.syrok0010.nextgallery.feature.images.MediaImageRequestFactory
import java.time.YearMonth
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import org.koin.compose.koinInject

internal enum class ZoomOverlayBand(
    val firstLevel: MediaGridZoomLevel,
    val lastLevel: MediaGridZoomLevel,
) {
    Days(MediaGridZoomLevel.Days2, MediaGridZoomLevel.Days4),
    DaysToMonths(MediaGridZoomLevel.Days4, MediaGridZoomLevel.Months6),
    Months(MediaGridZoomLevel.Months6, MediaGridZoomLevel.Months14),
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
)

internal data class AnchoredZoomWindow(val startSlotIndex: Int, val slots: List<MediaSlot>)

private data class ZoomDaySection(
    val dayId: Int,
    val startSlotIndex: Int,
    val slots: List<MediaSlot>,
)

private data class ZoomMonthSection(
    val month: YearMonth,
    val startSlotIndex: Int,
    val days: List<ZoomDaySection>,
    val slots: List<MediaSlot>,
)

private data class DaysToMonthsStrip(
    val dayId: Int,
    val dayStartSlotIndex: Int,
    val daySlots: List<MediaSlot>,
    val monthStripStartSlotIndex: Int,
    val monthStripSlots: List<MediaSlot>,
)

@Immutable
private data class MorphOverlayContext(
    val viewportWidthPx: Float,
    val viewportHeightPx: Float,
    val horizontalPaddingPx: Float,
    val gapPx: Float,
    val headerHeightPx: Float,
    val baseTilePx: Int,
    val anchor: MediaGridZoomAnchor,
    val frameProvider: () -> MediaGridZoomFrame,
    val requestFactory: MediaImageRequestFactory,
) {
    val headerHeightInt: Int get() = headerHeightPx.roundToInt().coerceAtLeast(1)
    val viewportHeightInt: Int get() = viewportHeightPx.roundToInt().coerceAtLeast(1)
}

@VisibleForTesting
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
@VisibleForTesting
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
        val maxAllowed = if (previousBand == ZoomOverlayBand.Months) {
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

        else -> ZoomOverlayBand.Months
    }
}

@VisibleForTesting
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
    if (bandZ >= bandMax.toFloat()) {
        loIdx = bandMax - 1
        hiIdx = bandMax
        t = 1f
    } else {
        loIdx = floor(bandZ).toInt().coerceIn(bandMin, bandMax - 1)
        hiIdx = (loIdx + 1).coerceAtMost(bandMax)
        t = (bandZ - loIdx).coerceIn(0f, 1f)
    }
    val lo = levels[loIdx]
    val hi = levels[hiIdx]

    val loTile = tileWidthForColumns(viewportWidthPx, lo.columns, horizontalPaddingPx, gapPx)
    val hiTile = tileWidthForColumns(viewportWidthPx, hi.columns, horizontalPaddingPx, gapPx)
    var tileSize = loTile * (hiTile / loTile).pow(t)

    // Soft rubber-band resistance past the outermost discrete levels.
    if (rawZ < 0f) {
        tileSize *= 1f + min(0.14f, -rawZ * 0.45f)
    } else if (rawZ > maxZ) {
        tileSize *= 1f - min(0.10f, (rawZ - maxZ) * 0.35f)
    }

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
    )
}

private fun clampedProgress(from: Float, to: Float, value: Float): Float =
    ((value - from) / (to - from)).coerceIn(0f, 1f)

/**
 * Slices a tight bidirectional window around [anchor] sized to what can actually fit above and
 * below [anchor.viewportTopPx] at [maxColumnsInBand]. Aligns the start index to a [loColumns] row
 * boundary within its section so tiles keep their exact column position from `LazyVerticalGrid`.
 */
@VisibleForTesting
internal fun sliceAnchoredWindow(
    slots: List<MediaSlot>,
    anchor: MediaGridZoomAnchor,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    horizontalPaddingPx: Float,
    gapPx: Float,
    headerHeightPx: Float,
    loColumns: Int,
    maxColumnsInBand: Int,
    sectionKeyOf: (MediaSlot) -> Any,
): AnchoredZoomWindow {
    if (slots.isEmpty() || viewportHeightPx <= 0f) {
        return AnchoredZoomWindow(startSlotIndex = 0, slots = emptyList())
    }
    val clampedAnchor = anchor.slotIndex.coerceIn(0, slots.lastIndex)
    val tileSizePx = tileWidthForColumns(
        viewportWidthPx = viewportWidthPx,
        columns = maxColumnsInBand,
        horizontalPaddingPx = horizontalPaddingPx,
        gapPx = gapPx,
    )
    val rowStepPx = (tileSizePx + gapPx).coerceAtLeast(1f)
    val abovePx = (anchor.viewportTopPx.coerceAtLeast(0).toFloat() + headerHeightPx) *
        ViewportOverscanFactor
    val belowPx = ((viewportHeightPx - anchor.viewportTopPx).coerceAtLeast(0f) + headerHeightPx) *
        ViewportOverscanFactor
    val maxAboveSlots = (ceil(abovePx / rowStepPx).toInt() + 1) * maxColumnsInBand
    val maxBelowSlots = (ceil(belowPx / rowStepPx).toInt() + 1) * maxColumnsInBand

    var start = (clampedAnchor - maxAboveSlots).coerceAtLeast(0)
    val startSectionKey = sectionKeyOf(slots[start])
    var sectionStart = start
    while (sectionStart > 0 && sectionKeyOf(slots[sectionStart - 1]) == startSectionKey) {
        sectionStart--
    }
    val offsetInSection = start - sectionStart
    val alignedOffset = offsetInSection - (offsetInSection % loColumns.coerceAtLeast(1))
    start = sectionStart + alignedOffset

    val endExclusive = (clampedAnchor + 1 + maxBelowSlots).coerceAtMost(slots.size)
    return AnchoredZoomWindow(
        startSlotIndex = start,
        slots = slots.subList(start, endExclusive),
    )
}

private fun groupWindowByDay(window: AnchoredZoomWindow): List<ZoomDaySection> {
    val result = mutableListOf<ZoomDaySection>()
    var offset = window.startSlotIndex
    window.slots.groupBy { it.dayId }.forEach { (dayId, daySlots) ->
        result += ZoomDaySection(dayId = dayId, startSlotIndex = offset, slots = daySlots)
        offset += daySlots.size
    }
    return result
}

private fun groupWindowByMonth(window: AnchoredZoomWindow): List<ZoomMonthSection> =
    groupWindowByDay(window)
        .groupBy { dayIdToYearMonth(it.dayId) }
        .map { (month, monthDays) ->
            ZoomMonthSection(
                month = month,
                startSlotIndex = monthDays.first().startSlotIndex,
                days = monthDays,
                slots = monthDays.flatMap { it.slots },
            )
        }

/**
 * Partitions a month's continuous [hiColumns]-column grid into row-aligned strips proportional to
 * each day's [loColumns]-column height, so collapsing day gaps zips the strips directly into the
 * continuous month grid with a single crossfade (no double-merge).
 */
@VisibleForTesting
internal fun partitionDaysToMonthsStrips(
    daySlotGroups: List<List<MediaSlot>>,
    loColumns: Int,
    hiColumns: Int,
): List<List<MediaSlot>> {
    if (daySlotGroups.isEmpty()) return emptyList()
    val allSlots = daySlotGroups.flatten()
    val totalSlots = allSlots.size
    val totalHiRows = (totalSlots + hiColumns - 1) / hiColumns
    val loRowsPerDay = daySlotGroups.map { daySlots ->
        ((daySlots.size + loColumns - 1) / loColumns).coerceAtLeast(1)
    }
    val totalLoRows = loRowsPerDay.sum().coerceAtLeast(1)

    val strips = ArrayList<List<MediaSlot>>(daySlotGroups.size)
    var assignedHiRows = 0
    var cumulativeLoRows = 0

    daySlotGroups.indices.forEach { index ->
        cumulativeLoRows += loRowsPerDay[index]
        val targetEndRow = if (index == daySlotGroups.lastIndex) {
            totalHiRows
        } else {
            ((cumulativeLoRows.toDouble() / totalLoRows) * totalHiRows)
                .roundToInt()
                .coerceIn(assignedHiRows, totalHiRows)
        }
        val startSlot = (assignedHiRows * hiColumns).coerceAtMost(totalSlots)
        val endSlot = (targetEndRow * hiColumns).coerceAtMost(totalSlots)
        strips += if (startSlot < endSlot) {
            allSlots.subList(startSlot, endSlot)
        } else {
            emptyList()
        }
        assignedHiRows = targetEndRow
    }

    return strips
}

private fun buildDaysToMonthsStrips(
    month: ZoomMonthSection,
    loColumns: Int,
    hiColumns: Int,
): List<DaysToMonthsStrip> {
    val monthSlices = partitionDaysToMonthsStrips(
        daySlotGroups = month.days.map { it.slots },
        loColumns = loColumns,
        hiColumns = hiColumns,
    )
    var monthOffset = month.startSlotIndex
    return month.days.zip(monthSlices) { day, monthSlice ->
        val strip = DaysToMonthsStrip(
            dayId = day.dayId,
            dayStartSlotIndex = day.startSlotIndex,
            daySlots = day.slots,
            monthStripStartSlotIndex = monthOffset,
            monthStripSlots = monthSlice,
        )
        monthOffset += monthSlice.size
        strip
    }
}

private fun computeOverlayOffsetY(
    anchorViewportTopPx: Int,
    anchorYInOverlay: Float?,
    startsAtTimelineTop: Boolean,
): Float {
    val anchorY = anchorYInOverlay ?: return 0f
    val rawOffset = anchorViewportTopPx - anchorY
    return if (startsAtTimelineTop) rawOffset.coerceAtMost(0f) else rawOffset
}

/**
 * Per-section morphing overlay shown only while [zoomState] has an active pinch or tap-zoom.
 *
 * Performance architecture:
 * - [MediaGridZoomState.rawZ] is NEVER read directly in Composition; [activeBand] is derived with
 *   boundary hysteresis so moving within a band triggers zero recompositions.
 * - Every tile is measured ONCE at a fixed `baseTilePx` and resized smoothly via GPU
 *   `placeWithLayer` scaling from `(0, 0)`.
 * - Composed windows are tightly bounded around [MediaGridZoomState.anchor] for the active band,
 *   and shifted in Placement so the anchored row stays pinned under the user's fingers with zero
 *   jump on pinch start or handoff.
 */
@Composable
internal fun MediaGridZoomOverlay(
    zoomState: MediaGridZoomState,
    requestFactory: MediaImageRequestFactory = koinInject(),
) {
    val slots = zoomState.slots
    if (!zoomState.isGestureActive || slots.isEmpty()) return

    val activeBand by remember(zoomState) {
        var previousBand: ZoomOverlayBand? = null
        var previousRawZ: Float? = null
        derivedStateOf {
            val rawZ = zoomState.rawZ
            val preferLower = previousRawZ?.let { rawZ < it } ?: false
            val next = resolveOverlayBand(
                rawZ = rawZ,
                previousBand = previousBand,
                preferLowerBandAtBoundary = preferLower,
            )
            previousBand = next
            previousRawZ = rawZ
            next
        }
    }

    val anchor = zoomState.anchor
    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .clipToBounds(),
    ) {
        val viewportWidthPx = constraints.maxWidth.toFloat()
        val viewportHeightPx = constraints.maxHeight.toFloat()
        val horizontalPaddingPx = with(density) { MediaGridMetrics.HorizontalPadding.toPx() }
        val gapPx = with(density) { MediaGridMetrics.TileGap.toPx() }
        val headerHeightPx = zoomState.measuredHeaderHeightPx
            ?: with(density) { MediaGridMetrics.SectionHeaderHeight.toPx() }

        val loBandLevel = activeBand.firstLevel
        val hiBandLevel = activeBand.lastLevel
        val baseTilePx = tileWidthForColumns(
            viewportWidthPx = viewportWidthPx,
            columns = loBandLevel.columns,
            horizontalPaddingPx = horizontalPaddingPx,
            gapPx = gapPx,
        ).roundToInt().coerceAtLeast(1)

        val ctx = remember(
            zoomState,
            viewportWidthPx,
            viewportHeightPx,
            horizontalPaddingPx,
            gapPx,
            headerHeightPx,
            baseTilePx,
            anchor,
            activeBand,
            requestFactory,
        ) {
            MorphOverlayContext(
                viewportWidthPx = viewportWidthPx,
                viewportHeightPx = viewportHeightPx,
                horizontalPaddingPx = horizontalPaddingPx,
                gapPx = gapPx,
                headerHeightPx = headerHeightPx,
                baseTilePx = baseTilePx,
                anchor = anchor,
                frameProvider = {
                    computeGridZoomFrame(
                        rawZ = zoomState.rawZ,
                        viewportWidthPx = viewportWidthPx,
                        horizontalPaddingPx = horizontalPaddingPx,
                        gapPx = gapPx,
                        band = activeBand,
                    )
                },
                requestFactory = requestFactory,
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = MediaGridMetrics.HorizontalPadding),
        ) {
            when (activeBand) {
                ZoomOverlayBand.Days -> {
                    val visibleDays = remember(slots, ctx, loBandLevel, hiBandLevel) {
                        val window = sliceAnchoredWindow(
                            slots = slots,
                            anchor = ctx.anchor,
                            viewportWidthPx = ctx.viewportWidthPx,
                            viewportHeightPx = ctx.viewportHeightPx,
                            horizontalPaddingPx = ctx.horizontalPaddingPx,
                            gapPx = ctx.gapPx,
                            headerHeightPx = ctx.headerHeightPx,
                            loColumns = loBandLevel.columns,
                            maxColumnsInBand = hiBandLevel.columns,
                            sectionKeyOf = { it.dayId },
                        )
                        groupWindowByDay(window)
                    }
                    SameGroupingMorphSections(
                        sections = visibleDays,
                        startSlotIndexOf = { it.startSlotIndex },
                        slotsOf = { it.slots },
                        headerContent = { MediaDayHeader(it.dayId) },
                        ctx = ctx,
                        loImagePurpose = loBandLevel.imagePurpose,
                        hiImagePurpose = hiBandLevel.imagePurpose,
                    )
                }

                ZoomOverlayBand.DaysToMonths -> {
                    val visibleMonths = remember(slots, ctx, loBandLevel, hiBandLevel) {
                        val window = sliceAnchoredWindow(
                            slots = slots,
                            anchor = ctx.anchor,
                            viewportWidthPx = ctx.viewportWidthPx,
                            viewportHeightPx = ctx.viewportHeightPx,
                            horizontalPaddingPx = ctx.horizontalPaddingPx,
                            gapPx = ctx.gapPx,
                            headerHeightPx = ctx.headerHeightPx,
                            loColumns = loBandLevel.columns,
                            maxColumnsInBand = hiBandLevel.columns,
                            sectionKeyOf = { it.dayId },
                        )
                        groupWindowByMonth(window)
                    }
                    DaysToMonthsMorphSections(
                        months = visibleMonths,
                        loColumns = loBandLevel.columns,
                        hiColumns = hiBandLevel.columns,
                        ctx = ctx,
                    )
                }

                ZoomOverlayBand.Months -> {
                    val (loMonths, hiMonths) = remember(
                        slots,
                        ctx,
                        loBandLevel,
                        hiBandLevel,
                    ) {
                        val sectionKeyOf: (MediaSlot) -> Any = { dayIdToYearMonth(it.dayId) }
                        val loWindow = sliceAnchoredWindow(
                            slots = slots,
                            anchor = ctx.anchor,
                            viewportWidthPx = ctx.viewportWidthPx,
                            viewportHeightPx = ctx.viewportHeightPx,
                            horizontalPaddingPx = ctx.horizontalPaddingPx,
                            gapPx = ctx.gapPx,
                            headerHeightPx = ctx.headerHeightPx,
                            loColumns = loBandLevel.columns,
                            maxColumnsInBand = loBandLevel.columns,
                            sectionKeyOf = sectionKeyOf,
                        )
                        val hiWindow = sliceAnchoredWindow(
                            slots = slots,
                            anchor = ctx.anchor,
                            viewportWidthPx = ctx.viewportWidthPx,
                            viewportHeightPx = ctx.viewportHeightPx,
                            horizontalPaddingPx = ctx.horizontalPaddingPx,
                            gapPx = ctx.gapPx,
                            headerHeightPx = ctx.headerHeightPx,
                            loColumns = hiBandLevel.columns,
                            maxColumnsInBand = hiBandLevel.columns,
                            sectionKeyOf = sectionKeyOf,
                        )
                        groupWindowByMonth(loWindow) to groupWindowByMonth(hiWindow)
                    }
                    // Render two independent full-screen anchored month stacks with shared
                    // `tileSizePx`: the dense (14-col) stack fills 100% of width and height with
                    // adjacent months immediately visible (no vertical gaps), and `(14 - 6) / 2 = 4`
                    // keeps every centered cell border pixel-aligned across both layers.
                    Box(modifier = Modifier.fillMaxSize()) {
                        AnchoredMonthLayer(
                            months = hiMonths,
                            columns = hiBandLevel.columns,
                            alphaOf = { it.alphaHi },
                            headerAlphaOf = { clampedProgress(MonthHeaderRevealStart, 1f, it.t) },
                            imagePurpose = hiBandLevel.imagePurpose,
                            ctx = ctx,
                        )
                        AnchoredMonthLayer(
                            months = loMonths,
                            columns = loBandLevel.columns,
                            alphaOf = { it.alphaLo },
                            headerAlphaOf = { clampedProgress(LeavingHeaderCutoff, 0f, it.t) },
                            imagePurpose = loBandLevel.imagePurpose,
                            ctx = ctx,
                        )
                    }
                }
            }
        }
    }
}

private fun interpolatedBodyHeight(
    loCount: Int,
    hiCount: Int,
    frame: MediaGridZoomFrame,
    gapPx: Float,
): Float {
    val hLo = gridBodyHeightPx(loCount, frame.loLevel.columns, frame.tileSizePx, gapPx)
    val hHi = gridBodyHeightPx(hiCount, frame.hiLevel.columns, frame.tileSizePx, gapPx)
    return lerp(hLo, hHi, frame.t).coerceAtLeast(0f)
}

private fun Modifier.clipToMorphBodyHeight(
    loCount: Int,
    hiCount: Int,
    ctx: MorphOverlayContext,
): Modifier =
    drawWithContent {
        val bodyHeight = interpolatedBodyHeight(loCount, hiCount, ctx.frameProvider(), ctx.gapPx)
        if (bodyHeight > 0f) {
            clipRect(0f, 0f, size.width, bodyHeight) {
                this@drawWithContent.drawContent()
            }
        }
    }

@Composable
private fun <T> SameGroupingMorphSections(
    sections: List<T>,
    startSlotIndexOf: (T) -> Int,
    slotsOf: (T) -> List<MediaSlot>,
    headerContent: @Composable (T) -> Unit,
    ctx: MorphOverlayContext,
    loImagePurpose: MediaImagePurpose,
    hiImagePurpose: MediaImagePurpose,
) {
    Layout(
        content = {
            sections.fastForEach { section ->
                val sectionStart = startSlotIndexOf(section)
                val slots = slotsOf(section)
                val anchorLocalIdx = (ctx.anchor.slotIndex - sectionStart)
                    .takeIf { it in slots.indices }
                val loOffsetYOf: (MediaGridZoomFrame) -> Float = if (anchorLocalIdx != null) {
                    { frame ->
                        val step = frame.tileSizePx + ctx.gapPx
                        val loY = (anchorLocalIdx / frame.loLevel.columns) * step
                        val hiY = (anchorLocalIdx / frame.hiLevel.columns) * step
                        lerp(loY, hiY, frame.t) - loY
                    }
                } else {
                    { 0f }
                }
                val hiOffsetYOf: (MediaGridZoomFrame) -> Float = if (anchorLocalIdx != null) {
                    { frame ->
                        val step = frame.tileSizePx + ctx.gapPx
                        val loY = (anchorLocalIdx / frame.loLevel.columns) * step
                        val hiY = (anchorLocalIdx / frame.hiLevel.columns) * step
                        lerp(loY, hiY, frame.t) - hiY
                    }
                } else {
                    { 0f }
                }
                headerContent(section)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clipToMorphBodyHeight(slots.size, slots.size, ctx),
                ) {
                    MorphTileGrid(
                        slots = slots,
                        ctx = ctx,
                        columnsOf = { it.loLevel.columns },
                        alphaOf = { it.alphaLo },
                        imagePurpose = loImagePurpose,
                        offsetYOf = loOffsetYOf,
                    )
                    MorphTileGrid(
                        slots = slots,
                        ctx = ctx,
                        columnsOf = { it.hiLevel.columns },
                        alphaOf = { it.alphaHi },
                        imagePurpose = hiImagePurpose,
                        offsetYOf = hiOffsetYOf,
                    )
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val headerConstraints = Constraints.fixed(constraints.maxWidth, ctx.headerHeightInt)
        val bodyConstraints = Constraints.fixed(constraints.maxWidth, ctx.viewportHeightInt)
        val placeables = measurables.fastMapIndexed { index, measurable ->
            measurable.measure(if (index % 2 == 0) headerConstraints else bodyConstraints)
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            if (sections.isEmpty()) return@layout
            val frame = ctx.frameProvider()
            val step = frame.tileSizePx + ctx.gapPx
            val anchorSlot = ctx.anchor.slotIndex

            // Pass 1: locate the anchor row in overlay coordinates.
            var cursorY = 0f
            var anchorYInOverlay: Float? = null
            for (i in sections.indices) {
                val section = sections[i]
                val bodyY = cursorY + ctx.headerHeightPx
                val startIdx = startSlotIndexOf(section)
                val count = slotsOf(section).size
                if (anchorYInOverlay == null && anchorSlot in startIdx until (startIdx + count)) {
                    val localIdx = anchorSlot - startIdx
                    val loY = (localIdx / frame.loLevel.columns) * step
                    val hiY = (localIdx / frame.hiLevel.columns) * step
                    anchorYInOverlay = bodyY + lerp(loY, hiY, frame.t)
                }
                cursorY = bodyY + interpolatedBodyHeight(count, count, frame, ctx.gapPx)
            }

            val offsetY = computeOverlayOffsetY(
                anchorViewportTopPx = ctx.anchor.viewportTopPx,
                anchorYInOverlay = anchorYInOverlay,
                startsAtTimelineTop = startSlotIndexOf(sections.first()) == 0,
            )

            // Pass 2: place only sections intersecting the viewport.
            var currentY = offsetY
            for (i in sections.indices) {
                val count = slotsOf(sections[i]).size
                val bodyH = interpolatedBodyHeight(count, count, frame, ctx.gapPx)
                val sectionBottom = currentY + ctx.headerHeightPx + bodyH
                if (currentY >= ctx.viewportHeightPx) break
                if (sectionBottom > 0f) {
                    if (currentY + ctx.headerHeightPx > 0f) {
                        placeables[i * 2].place(x = 0, y = currentY.roundToInt())
                    }
                    val bodyY = currentY + ctx.headerHeightPx
                    if (bodyY < ctx.viewportHeightPx && bodyY + bodyH > 0f) {
                        placeables[i * 2 + 1].place(x = 0, y = bodyY.roundToInt())
                    }
                }
                currentY = sectionBottom
            }
        }
    }
}

/**
 * Single-crossfade zipper transition between Days (4 cols) and Months (6 cols).
 *
 * Month boundaries keep a constant [MorphOverlayContext.headerHeightPx] gap (day header fades out
 * in place, month header fades in at the end), while intra-month day gaps linearly converge from
 * `headerHeightPx` to `gapPx` so rows zip cleanly into the continuous month grid.
 */
@Composable
private fun DaysToMonthsMorphSections(
    months: List<ZoomMonthSection>,
    loColumns: Int,
    hiColumns: Int,
    ctx: MorphOverlayContext,
) {
    val monthStrips = remember(months, loColumns, hiColumns) {
        months.map { month ->
            month to buildDaysToMonthsStrips(month, loColumns = loColumns, hiColumns = hiColumns)
        }
    }

    Layout(
        content = {
            monthStrips.fastForEach { (month, strips) ->
                MediaMonthHeader(
                    month = month.month,
                    modifier = Modifier.graphicsLayer {
                        alpha = clampedProgress(MonthHeaderRevealStart, 1f, ctx.frameProvider().t)
                    },
                )

                strips.fastForEach { strip ->
                    MediaDayHeader(
                        dayId = strip.dayId,
                        modifier = Modifier.graphicsLayer {
                            alpha = clampedProgress(LeavingHeaderCutoff, 0f, ctx.frameProvider().t)
                        },
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clipToMorphBodyHeight(
                                strip.daySlots.size,
                                strip.monthStripSlots.size,
                                ctx,
                            ),
                    ) {
                        MorphTileGrid(
                            slots = strip.daySlots,
                            ctx = ctx,
                            columnsOf = { it.loLevel.columns },
                            alphaOf = { it.alphaLo },
                            imagePurpose = MediaImagePurpose.TimelineThumbnail,
                        )
                        if (strip.monthStripSlots.isNotEmpty()) {
                            MorphTileGrid(
                                slots = strip.monthStripSlots,
                                ctx = ctx,
                                columnsOf = { it.hiLevel.columns },
                                alphaOf = { it.alphaHi },
                                imagePurpose = MediaImagePurpose.TimelineThumbnail,
                            )
                        }
                    }
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val headerConstraints = Constraints.fixed(constraints.maxWidth, ctx.headerHeightInt)
        val bodyConstraints = Constraints.fixed(constraints.maxWidth, ctx.viewportHeightInt)

        val placeables = ArrayList<Placeable>(measurables.size)
        var cursor = 0
        monthStrips.fastForEach { (_, strips) ->
            placeables += measurables[cursor++].measure(headerConstraints)
            repeat(strips.size) {
                placeables += measurables[cursor++].measure(headerConstraints)
                placeables += measurables[cursor++].measure(bodyConstraints)
            }
        }

        layout(constraints.maxWidth, constraints.maxHeight) {
            if (monthStrips.isEmpty()) return@layout
            val frame = ctx.frameProvider()
            val intraMonthGap = lerp(ctx.headerHeightPx, ctx.gapPx, frame.t)
            val step = frame.tileSizePx + ctx.gapPx
            val anchorSlot = ctx.anchor.slotIndex

            // Pass 1: locate anchor row in both lo (day) and hi (month strip) coordinates.
            var cursorY = 0f
            var anchorLoY: Float? = null
            var anchorHiY: Float? = null
            for ((_, strips) in monthStrips) {
                for (stripIndex in strips.indices) {
                    cursorY += if (stripIndex == 0) ctx.headerHeightPx else intraMonthGap
                    val strip = strips[stripIndex]
                    val dayEnd = strip.dayStartSlotIndex + strip.daySlots.size
                    if (anchorLoY == null && anchorSlot in strip.dayStartSlotIndex until dayEnd) {
                        val localInDay = anchorSlot - strip.dayStartSlotIndex
                        anchorLoY = cursorY + (localInDay / frame.loLevel.columns) * step
                    }
                    val monthEnd = strip.monthStripStartSlotIndex + strip.monthStripSlots.size
                    if (anchorHiY == null &&
                        anchorSlot in strip.monthStripStartSlotIndex until monthEnd
                    ) {
                        val localInStrip = anchorSlot - strip.monthStripStartSlotIndex
                        anchorHiY = cursorY + (localInStrip / frame.hiLevel.columns) * step
                    }
                    cursorY += interpolatedBodyHeight(
                        strip.daySlots.size,
                        strip.monthStripSlots.size,
                        frame,
                        ctx.gapPx,
                    )
                }
            }

            val anchorYInOverlay = when {
                anchorLoY != null && anchorHiY != null -> lerp(anchorLoY, anchorHiY, frame.t)
                anchorLoY != null -> anchorLoY
                else -> anchorHiY
            }
            val offsetY = computeOverlayOffsetY(
                anchorViewportTopPx = ctx.anchor.viewportTopPx,
                anchorYInOverlay = anchorYInOverlay,
                startsAtTimelineTop = monthStrips.first().first.startSlotIndex == 0,
            )

            // Pass 2: place visible headers and strips shifted by offsetY.
            val showDayHeaders = frame.t < LeavingHeaderCutoff
            val showMonthHeaders = frame.t > MonthHeaderRevealStart
            var currentY = offsetY
            var pIdx = 0
            for ((_, strips) in monthStrips) {
                val monthHeaderPlaceable = placeables[pIdx++]
                if (currentY >= ctx.viewportHeightPx) break

                for (stripIndex in strips.indices) {
                    val dayHeaderPlaceable = placeables[pIdx++]
                    val stripBodyPlaceable = placeables[pIdx++]
                    if (currentY >= ctx.viewportHeightPx) continue

                    val gapBeforeStrip = if (stripIndex == 0) ctx.headerHeightPx else intraMonthGap
                    if (currentY + ctx.headerHeightPx > 0f) {
                        if (stripIndex == 0 && showMonthHeaders) {
                            monthHeaderPlaceable.place(x = 0, y = currentY.roundToInt())
                        }
                        if (showDayHeaders) {
                            dayHeaderPlaceable.place(x = 0, y = currentY.roundToInt())
                        }
                    }
                    currentY += gapBeforeStrip

                    val strip = strips[stripIndex]
                    val bodyH = interpolatedBodyHeight(
                        strip.daySlots.size,
                        strip.monthStripSlots.size,
                        frame,
                        ctx.gapPx,
                    )
                    if (currentY < ctx.viewportHeightPx && currentY + bodyH > 0f) {
                        stripBodyPlaceable.place(x = 0, y = currentY.roundToInt())
                    }
                    currentY += bodyH
                }
            }
        }
    }
}

@Composable
private fun AnchoredMonthLayer(
    months: List<ZoomMonthSection>,
    columns: Int,
    alphaOf: (MediaGridZoomFrame) -> Float,
    headerAlphaOf: (MediaGridZoomFrame) -> Float,
    imagePurpose: MediaImagePurpose,
    ctx: MorphOverlayContext,
) {
    Layout(
        content = {
            months.fastForEach { month ->
                MediaMonthHeader(
                    month = month.month,
                    modifier = Modifier.graphicsLayer {
                        alpha = headerAlphaOf(ctx.frameProvider())
                    },
                )
                MorphTileGrid(
                    slots = month.slots,
                    ctx = ctx,
                    columnsOf = { columns },
                    alphaOf = alphaOf,
                    imagePurpose = imagePurpose,
                    centerHorizontally = true,
                )
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val headerConstraints = Constraints.fixed(constraints.maxWidth, ctx.headerHeightInt)
        val bodyConstraints = Constraints.fixed(constraints.maxWidth, ctx.viewportHeightInt)
        val placeables = measurables.fastMapIndexed { index, measurable ->
            measurable.measure(if (index % 2 == 0) headerConstraints else bodyConstraints)
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            if (months.isEmpty()) return@layout
            val frame = ctx.frameProvider()
            if (alphaOf(frame) <= 0.001f) return@layout
            val step = frame.tileSizePx + ctx.gapPx
            val anchorSlot = ctx.anchor.slotIndex

            // Pass 1: locate anchor row in this layer's own coordinates.
            var cursorY = 0f
            var anchorYInLayer: Float? = null
            for (i in months.indices) {
                val month = months[i]
                val bodyY = cursorY + ctx.headerHeightPx
                val count = month.slots.size
                if (anchorYInLayer == null &&
                    anchorSlot in month.startSlotIndex until (month.startSlotIndex + count)
                ) {
                    val localIdx = anchorSlot - month.startSlotIndex
                    anchorYInLayer = bodyY + (localIdx / columns) * step
                }
                cursorY = bodyY + gridBodyHeightPx(count, columns, frame.tileSizePx, ctx.gapPx)
            }

            val offsetY = computeOverlayOffsetY(
                anchorViewportTopPx = ctx.anchor.viewportTopPx,
                anchorYInOverlay = anchorYInLayer,
                startsAtTimelineTop = months.first().startSlotIndex == 0,
            )

            // Pass 2: place visible month headers and bodies.
            val showHeaders = headerAlphaOf(frame) > 0.001f
            var currentY = offsetY
            for (i in months.indices) {
                val bodyH = gridBodyHeightPx(
                    months[i].slots.size,
                    columns,
                    frame.tileSizePx,
                    ctx.gapPx,
                )
                val sectionBottom = currentY + ctx.headerHeightPx + bodyH
                if (currentY >= ctx.viewportHeightPx) break
                if (sectionBottom > 0f) {
                    if (showHeaders && currentY + ctx.headerHeightPx > 0f) {
                        placeables[i * 2].place(x = 0, y = currentY.roundToInt())
                    }
                    val bodyY = currentY + ctx.headerHeightPx
                    if (bodyY < ctx.viewportHeightPx && bodyY + bodyH > 0f) {
                        placeables[i * 2 + 1].place(x = 0, y = bodyY.roundToInt())
                    }
                }
                currentY = sectionBottom
            }
        }
    }
}

@Composable
private fun MorphTileGrid(
    slots: List<MediaSlot>,
    ctx: MorphOverlayContext,
    columnsOf: (MediaGridZoomFrame) -> Int,
    alphaOf: (MediaGridZoomFrame) -> Float,
    imagePurpose: MediaImagePurpose,
    centerHorizontally: Boolean = false,
    offsetYOf: (MediaGridZoomFrame) -> Float = { 0f },
) {
    Layout(
        content = {
            slots.fastForEach { slot ->
                MorphTile(
                    slot = slot,
                    imagePurpose = imagePurpose,
                    requestFactory = ctx.requestFactory,
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
    ) { measurables, constraints ->
        val tileConstraints = Constraints.fixed(ctx.baseTilePx, ctx.baseTilePx)
        val placeables = measurables.fastMap { it.measure(tileConstraints) }
        layout(constraints.maxWidth, ctx.viewportHeightInt) {
            val frame = ctx.frameProvider()
            val layerAlpha = alphaOf(frame)
            if (layerAlpha <= 0.001f) return@layout
            val columns = columnsOf(frame).coerceAtLeast(1)
            val scale = frame.tileSizePx / ctx.baseTilePx.toFloat()
            val step = frame.tileSizePx + ctx.gapPx
            val offsetX = if (centerHorizontally) {
                val gridWidth = columns * frame.tileSizePx + (columns - 1) * ctx.gapPx
                (constraints.maxWidth - gridWidth) * 0.5f
            } else {
                0f
            }
            val offsetY = offsetYOf(frame)
            for (index in placeables.indices) {
                val col = index % columns
                val row = index / columns
                placeables[index].placeWithLayer(
                    x = (offsetX + col * step).roundToInt(),
                    y = (offsetY + row * step).roundToInt(),
                ) {
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = scale
                    scaleY = scale
                    alpha = layerAlpha
                }
            }
        }
    }
}

@Composable
private fun MorphTile(
    slot: MediaSlot,
    imagePurpose: MediaImagePurpose,
    requestFactory: MediaImageRequestFactory,
) {
    val item = slot.mediaItem
    if (item == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
    } else {
        MediaAssetImage(
            item = item,
            purpose = imagePurpose,
            contentDescription = item.displayName,
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentScale = ContentScale.Crop,
            requestFactory = requestFactory,
        )
    }
}

private const val BandBoundaryEpsilon = 0.001f
private const val ViewportOverscanFactor = 1.15f
private const val LeavingHeaderCutoff = 0.25f
private const val MonthHeaderRevealStart = 0.80f
