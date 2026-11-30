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
import kotlin.math.roundToInt
import org.koin.compose.koinInject

internal data class AnchoredZoomWindow(val startSlotIndex: Int, val slots: List<MediaSlot>)

internal data class DaysToMonthsHeaderMetrics(
    val dayHeaderFraction: Float,
    val leavingHeaderAlpha: Float,
    val monthHeaderFraction: Float,
    val monthTextAlpha: Float,
)

private data class MonthsToYearsHeaderMetrics(
    val leavingHeaderAlpha: Float,
    val yearTextAlpha: Float,
)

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

private data class ZoomYearSection(
    val year: Int,
    val firstSlotIndex: Int,
    val lastSlotIndex: Int,
    val sampledSlots: List<IndexedValue<MediaSlot>>,
) {
    val slots: List<MediaSlot> = sampledSlots.map { it.value }
}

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
internal fun daysToMonthsHeaderMetrics(t: Float): DaysToMonthsHeaderMetrics =
    DaysToMonthsHeaderMetrics(
        dayHeaderFraction = clampedProgress(from = DayGapCollapseEnd, to = 0f, value = t),
        leavingHeaderAlpha = clampedProgress(from = LeavingHeaderCutoff, to = 0f, value = t),
        monthHeaderFraction = clampedProgress(from = MonthHeaderOpenStart, to = 1f, value = t),
        monthTextAlpha = clampedProgress(from = MonthTextRevealStart, to = 1f, value = t),
    )

private fun monthsToYearsHeaderMetrics(t: Float): MonthsToYearsHeaderMetrics =
    MonthsToYearsHeaderMetrics(
        leavingHeaderAlpha = clampedProgress(from = LeavingHeaderCutoff, to = 0f, value = t),
        yearTextAlpha = clampedProgress(from = YearTextRevealStart, to = 1f, value = t),
    )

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

/**
 * Slices sampled year sections around [anchor], including up to [maxYearsBefore] earlier years
 * when the anchor is below the top of the viewport so pinching mid-screen never leaves blank space
 * above the fingers.
 */
private fun sliceAnchoredYearSections(
    slots: List<MediaSlot>,
    anchor: MediaGridZoomAnchor,
    maxYearsBefore: Int = ZoomWindowYearsBefore,
    maxYearsAfter: Int = ZoomWindowYearsAfter,
    maxSlotsPerYear: Int = MaxSlotsPerYear,
): List<ZoomYearSection> {
    if (slots.isEmpty()) return emptyList()
    val clampedAnchor = anchor.slotIndex.coerceIn(0, slots.lastIndex)
    val anchorYear = dayIdToYear(slots[clampedAnchor].dayId)
    var start = clampedAnchor
    while (start > 0 && dayIdToYear(slots[start - 1].dayId) == anchorYear) {
        start--
    }
    if (anchor.viewportTopPx > 0) {
        var yearsAdded = 0
        while (start > 0 && yearsAdded < maxYearsBefore) {
            val prevYear = dayIdToYear(slots[start - 1].dayId)
            while (start > 0 && dayIdToYear(slots[start - 1].dayId) == prevYear) {
                start--
            }
            yearsAdded++
        }
    }

    val totalMaxYears = (if (anchor.viewportTopPx > 0) maxYearsBefore else 0) + maxYearsAfter
    val result = mutableListOf<ZoomYearSection>()
    var index = start
    while (index < slots.size && result.size < totalMaxYears) {
        val year = dayIdToYear(slots[index].dayId)
        val yearStart = index
        val bucket = mutableListOf<IndexedValue<MediaSlot>>()
        while (index < slots.size && dayIdToYear(slots[index].dayId) == year) {
            bucket += IndexedValue(index, slots[index])
            index++
        }
        result += ZoomYearSection(
            year = year,
            firstSlotIndex = yearStart,
            lastSlotIndex = index - 1,
            sampledSlots = sampleEvenly(bucket, maxSlotsPerYear),
        )
    }
    return result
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
 * - [MediaGridZoomState.rawZ] is NEVER read in Composition while moving within a band; it is read
 *   only in Placement and Draw phases.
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

    val anchor = zoomState.anchor
    val density = LocalDensity.current
    val activeBand = zoomState.activeBand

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
                    val visibleMonths = rememberAnchoredMonths(
                        slots = slots,
                        ctx = ctx,
                        loColumns = loBandLevel.columns,
                        maxColumns = hiBandLevel.columns,
                        sectionKeyOf = { it.dayId },
                    )
                    DaysToMonthsMorphSections(
                        months = visibleMonths,
                        loColumns = loBandLevel.columns,
                        hiColumns = hiBandLevel.columns,
                        ctx = ctx,
                    )
                }

                ZoomOverlayBand.Months -> {
                    val visibleMonths = rememberAnchoredMonths(
                        slots = slots,
                        ctx = ctx,
                        loColumns = loBandLevel.columns,
                        maxColumns = hiBandLevel.columns,
                        sectionKeyOf = { dayIdToYearMonth(it.dayId) },
                    )
                    SameGroupingMorphSections(
                        sections = visibleMonths,
                        startSlotIndexOf = { it.startSlotIndex },
                        slotsOf = { it.slots },
                        headerContent = { MediaMonthHeader(it.month) },
                        ctx = ctx,
                        loImagePurpose = loBandLevel.imagePurpose,
                        hiImagePurpose = hiBandLevel.imagePurpose,
                    )
                }

                ZoomOverlayBand.MonthsToYears -> {
                    val visibleMonths = rememberAnchoredMonths(
                        slots = slots,
                        ctx = ctx,
                        loColumns = loBandLevel.columns,
                        maxColumns = loBandLevel.columns,
                        sectionKeyOf = { dayIdToYearMonth(it.dayId) },
                    )
                    val yearSections = remember(slots, anchor) {
                        sliceAnchoredYearSections(slots, anchor)
                    }
                    MonthsToYearsMorphSections(
                        months = visibleMonths,
                        years = yearSections,
                        ctx = ctx,
                    )
                }

                ZoomOverlayBand.Years -> {
                    val yearSections = remember(slots, anchor) {
                        sliceAnchoredYearSections(slots, anchor)
                    }
                    MorphStaticLayer(
                        sections = yearSections,
                        firstSlotIndexOf = { it.firstSlotIndex },
                        anchorLocalIndexOf = { section, targetSlot ->
                            nearestSampledIndex(section, targetSlot)
                        },
                        slotsOf = { it.slots },
                        headerContent = { year, modifier -> MediaYearHeader(year.year, modifier) },
                        ctx = ctx,
                        columnsOf = { it.loLevel.columns },
                        layerAlphaOf = { 1f },
                        headerAlphaOf = { 1f },
                    )
                }
            }
        }
    }
}

@Composable
private fun rememberAnchoredMonths(
    slots: List<MediaSlot>,
    ctx: MorphOverlayContext,
    loColumns: Int,
    maxColumns: Int,
    sectionKeyOf: (MediaSlot) -> Any,
): List<ZoomMonthSection> =
    remember(slots, ctx, loColumns, maxColumns) {
        val window = sliceAnchoredWindow(
            slots = slots,
            anchor = ctx.anchor,
            viewportWidthPx = ctx.viewportWidthPx,
            viewportHeightPx = ctx.viewportHeightPx,
            horizontalPaddingPx = ctx.horizontalPaddingPx,
            gapPx = ctx.gapPx,
            headerHeightPx = ctx.headerHeightPx,
            loColumns = loColumns,
            maxColumnsInBand = maxColumns,
            sectionKeyOf = sectionKeyOf,
        )
        groupWindowByMonth(window)
    }

private fun nearestSampledIndex(section: ZoomYearSection, targetSlotIndex: Int): Int? {
    if (targetSlotIndex !in section.firstSlotIndex..section.lastSlotIndex) return null
    if (section.sampledSlots.isEmpty()) return null
    val pos = section.sampledSlots.binarySearch { it.index.compareTo(targetSlotIndex) }
    return if (pos >= 0) pos else (-pos - 1).coerceAtMost(section.sampledSlots.lastIndex)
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
                val slots = slotsOf(section)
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
                    )
                    MorphTileGrid(
                        slots = slots,
                        ctx = ctx,
                        columnsOf = { it.hiLevel.columns },
                        alphaOf = { it.alphaHi },
                        imagePurpose = hiImagePurpose,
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
                SlidingHeaderSlot(
                    ctx = ctx,
                    heightFractionOf = { daysToMonthsHeaderMetrics(it.t).monthHeaderFraction },
                    textAlphaOf = { daysToMonthsHeaderMetrics(it.t).monthTextAlpha },
                ) { modifier -> MediaMonthHeader(month.month, modifier = modifier) }

                strips.fastForEach { strip ->
                    SlidingHeaderSlot(
                        ctx = ctx,
                        heightFractionOf = { daysToMonthsHeaderMetrics(it.t).dayHeaderFraction },
                        textAlphaOf = { daysToMonthsHeaderMetrics(it.t).leavingHeaderAlpha },
                    ) { modifier -> MediaDayHeader(strip.dayId, modifier = modifier) }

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
            val headerMetrics = daysToMonthsHeaderMetrics(frame.t)
            val monthHeaderH = ctx.headerHeightPx * headerMetrics.monthHeaderFraction
            val dayGapH = ctx.headerHeightPx * headerMetrics.dayHeaderFraction
            val step = frame.tileSizePx + ctx.gapPx
            val anchorSlot = ctx.anchor.slotIndex

            // Pass 1: locate anchor row in both lo (day) and hi (month strip) coordinates.
            var cursorY = 0f
            var anchorLoY: Float? = null
            var anchorHiY: Float? = null
            for ((_, strips) in monthStrips) {
                cursorY += monthHeaderH
                for (stripIndex in strips.indices) {
                    val gapBeforeStrip = if (stripIndex == 0) {
                        dayGapH
                    } else {
                        lerp(ctx.gapPx, ctx.headerHeightPx, headerMetrics.dayHeaderFraction)
                    }
                    cursorY += gapBeforeStrip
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
            var currentY = offsetY
            var pIdx = 0
            for ((_, strips) in monthStrips) {
                if (currentY >= ctx.viewportHeightPx) break
                val monthHeaderPlaceable = placeables[pIdx++]
                if (monthHeaderH > 0.5f && currentY + monthHeaderH > 0f) {
                    monthHeaderPlaceable.place(x = 0, y = currentY.roundToInt())
                }
                currentY += monthHeaderH

                for (stripIndex in strips.indices) {
                    val dayHeaderPlaceable = placeables[pIdx++]
                    val stripBodyPlaceable = placeables[pIdx++]
                    if (currentY >= ctx.viewportHeightPx) continue

                    val gapBeforeStrip = if (stripIndex == 0) {
                        dayGapH
                    } else {
                        lerp(ctx.gapPx, ctx.headerHeightPx, headerMetrics.dayHeaderFraction)
                    }
                    if (dayGapH > 0.5f && currentY + dayGapH > 0f) {
                        dayHeaderPlaceable.place(x = 0, y = currentY.roundToInt())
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
private fun SlidingHeaderSlot(
    ctx: MorphOverlayContext,
    heightFractionOf: (MediaGridZoomFrame) -> Float,
    textAlphaOf: (MediaGridZoomFrame) -> Float,
    content: @Composable (Modifier) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .drawWithContent {
                val slotH = ctx.headerHeightPx * heightFractionOf(ctx.frameProvider())
                if (slotH > 0.5f) {
                    clipRect(0f, 0f, size.width, slotH) {
                        this@drawWithContent.drawContent()
                    }
                }
            },
    ) {
        content(
            Modifier.graphicsLayer {
                val frame = ctx.frameProvider()
                val slotH = ctx.headerHeightPx * heightFractionOf(frame)
                translationY = slotH - ctx.headerHeightPx
                alpha = textAlphaOf(frame)
            },
        )
    }
}

/**
 * Direct crossfade between dense Months (15 cols) and sampled Years (20 cols).
 */
@Composable
private fun MonthsToYearsMorphSections(
    months: List<ZoomMonthSection>,
    years: List<ZoomYearSection>,
    ctx: MorphOverlayContext,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        MorphStaticLayer(
            sections = months,
            firstSlotIndexOf = { it.startSlotIndex },
            anchorLocalIndexOf = { month, targetSlot ->
                val end = month.startSlotIndex + month.slots.size
                if (targetSlot in month.startSlotIndex until end) {
                    targetSlot - month.startSlotIndex
                } else {
                    null
                }
            },
            slotsOf = { it.slots },
            headerContent = { month, modifier -> MediaMonthHeader(month.month, modifier) },
            ctx = ctx,
            columnsOf = { it.loLevel.columns },
            layerAlphaOf = { it.alphaLo },
            headerAlphaOf = { monthsToYearsHeaderMetrics(it.t).leavingHeaderAlpha },
        )
        MorphStaticLayer(
            sections = years,
            firstSlotIndexOf = { it.firstSlotIndex },
            anchorLocalIndexOf = { year, targetSlot -> nearestSampledIndex(year, targetSlot) },
            slotsOf = { it.slots },
            headerContent = { year, modifier -> MediaYearHeader(year.year, modifier) },
            ctx = ctx,
            columnsOf = { it.hiLevel.columns },
            layerAlphaOf = { it.alphaHi },
            headerAlphaOf = { monthsToYearsHeaderMetrics(it.t).yearTextAlpha },
        )
    }
}

@Composable
private fun <T> MorphStaticLayer(
    sections: List<T>,
    firstSlotIndexOf: (T) -> Int,
    anchorLocalIndexOf: (T, Int) -> Int?,
    slotsOf: (T) -> List<MediaSlot>,
    headerContent: @Composable (T, Modifier) -> Unit,
    ctx: MorphOverlayContext,
    columnsOf: (MediaGridZoomFrame) -> Int,
    layerAlphaOf: (MediaGridZoomFrame) -> Float,
    headerAlphaOf: (MediaGridZoomFrame) -> Float,
) {
    Layout(
        content = {
            sections.fastForEach { section ->
                headerContent(
                    section,
                    Modifier.graphicsLayer { alpha = headerAlphaOf(ctx.frameProvider()) },
                )
                MorphTileGrid(
                    slots = slotsOf(section),
                    ctx = ctx,
                    columnsOf = columnsOf,
                    alphaOf = layerAlphaOf,
                    imagePurpose = MediaImagePurpose.DenseTimelineThumbnail,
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
            if (sections.isEmpty()) return@layout
            val frame = ctx.frameProvider()
            if (layerAlphaOf(frame) <= 0.001f) return@layout
            val cols = columnsOf(frame).coerceAtLeast(1)
            val step = frame.tileSizePx + ctx.gapPx

            // Pass 1: locate anchor row in this static layer.
            var cursorY = 0f
            var anchorYInOverlay: Float? = null
            for (i in sections.indices) {
                val section = sections[i]
                val bodyY = cursorY + ctx.headerHeightPx
                if (anchorYInOverlay == null) {
                    val localIdx = anchorLocalIndexOf(section, ctx.anchor.slotIndex)
                    if (localIdx != null) {
                        anchorYInOverlay = bodyY + (localIdx / cols) * step
                    }
                }
                cursorY = bodyY +
                    gridBodyHeightPx(
                        itemCount = slotsOf(section).size,
                        columns = cols,
                        tileSizePx = frame.tileSizePx,
                        gapPx = ctx.gapPx,
                    )
            }

            val offsetY = computeOverlayOffsetY(
                anchorViewportTopPx = ctx.anchor.viewportTopPx,
                anchorYInOverlay = anchorYInOverlay,
                startsAtTimelineTop = firstSlotIndexOf(sections.first()) == 0,
            )

            // Pass 2: place visible sections shifted by offsetY.
            var currentY = offsetY
            for (i in sections.indices) {
                val bodyH = gridBodyHeightPx(
                    itemCount = slotsOf(sections[i]).size,
                    columns = cols,
                    tileSizePx = frame.tileSizePx,
                    gapPx = ctx.gapPx,
                )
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

@Composable
private fun MorphTileGrid(
    slots: List<MediaSlot>,
    ctx: MorphOverlayContext,
    columnsOf: (MediaGridZoomFrame) -> Int,
    alphaOf: (MediaGridZoomFrame) -> Float,
    imagePurpose: MediaImagePurpose,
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
            for (index in placeables.indices) {
                val col = index % columns
                val row = index / columns
                placeables[index].placeWithLayer(
                    x = (col * step).roundToInt(),
                    y = (row * step).roundToInt(),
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

private const val ViewportOverscanFactor = 1.15f
private const val ZoomWindowYearsBefore = 2
private const val ZoomWindowYearsAfter = 5
private const val LeavingHeaderCutoff = 0.25f
private const val DayGapCollapseEnd = 0.85f
private const val MonthHeaderOpenStart = 0.72f
private const val MonthTextRevealStart = 0.82f
private const val YearTextRevealStart = 0.72f
