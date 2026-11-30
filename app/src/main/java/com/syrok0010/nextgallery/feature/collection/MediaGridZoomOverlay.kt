package com.syrok0010.nextgallery.feature.collection

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import com.syrok0010.nextgallery.feature.images.MediaAssetImage
import com.syrok0010.nextgallery.feature.images.MediaImagePurpose
import com.syrok0010.nextgallery.feature.images.MediaImageRequestFactory
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import org.koin.compose.koinInject

internal data class ZoomDaySection(val dayId: Int, val slots: List<MediaSlot>)

internal data class ZoomMonthSection(
    val monthId: Int,
    val days: List<ZoomDaySection>,
    val slots: List<MediaSlot>,
)

internal data class ZoomYearSection(val year: Int, val slots: List<MediaSlot>)

internal data class DaysToMonthsStrip(
    val dayId: Int,
    val daySlots: List<MediaSlot>,
    val monthStripSlots: List<MediaSlot>,
)

internal enum class ZoomOverlayBand {
    Days,
    DaysToMonths,
    Months,
    MonthsToYears,
    Years,
}

/**
 * Slices a bounded window of slots starting from the first visible day so that per-section pinch
 * morphing stays fast even on archives with tens of thousands of items.
 */
internal fun sliceZoomWindow(
    slots: List<MediaSlot>,
    anchorSlotIndex: Int,
    maxSlots: Int = ZoomWindowMaxSlots,
): List<MediaSlot> {
    if (slots.isEmpty()) return emptyList()
    val clampedAnchor = anchorSlotIndex.coerceIn(0, slots.lastIndex)
    val anchorDayId = slots[clampedAnchor].dayId
    var start = clampedAnchor
    while (start > 0 && slots[start - 1].dayId == anchorDayId) {
        start--
    }
    val endExclusive = (start + maxSlots).coerceAtMost(slots.size)
    return slots.subList(start, endExclusive)
}

/**
 * Slices up to [maxYears] sampled year sections starting from the anchor's year so that
 * Months <-> Years transitions reveal multiple years even when the current year has hundreds of photos.
 */
internal fun sliceVisibleYearSections(
    slots: List<MediaSlot>,
    anchorSlotIndex: Int,
    maxYears: Int = ZoomWindowMaxYears,
    maxSlotsPerYear: Int = MaxSlotsPerYear,
): List<ZoomYearSection> {
    if (slots.isEmpty() || maxYears <= 0) return emptyList()
    val clampedAnchor = anchorSlotIndex.coerceIn(0, slots.lastIndex)
    val anchorYear = dayIdToYear(slots[clampedAnchor].dayId)
    var start = clampedAnchor
    while (start > 0 && dayIdToYear(slots[start - 1].dayId) == anchorYear) {
        start--
    }
    val result = mutableListOf<ZoomYearSection>()
    var currentYear = anchorYear
    var bucket = mutableListOf<MediaSlot>()
    for (i in start until slots.size) {
        val slot = slots[i]
        val year = dayIdToYear(slot.dayId)
        if (year != currentYear) {
            result += ZoomYearSection(currentYear, sampleEvenly(bucket, maxSlotsPerYear))
            if (result.size >= maxYears) return result
            currentYear = year
            bucket = mutableListOf()
        }
        bucket += slot
    }
    if (bucket.isNotEmpty() && result.size < maxYears) {
        result += ZoomYearSection(currentYear, sampleEvenly(bucket, maxSlotsPerYear))
    }
    return result
}

internal fun groupSlotsByDay(slots: List<MediaSlot>): List<ZoomDaySection> {
    if (slots.isEmpty()) return emptyList()
    val result = mutableListOf<ZoomDaySection>()
    var currentDayId = slots.first().dayId
    var bucket = mutableListOf<MediaSlot>()
    for (slot in slots) {
        if (slot.dayId != currentDayId) {
            result += ZoomDaySection(currentDayId, bucket)
            currentDayId = slot.dayId
            bucket = mutableListOf()
        }
        bucket += slot
    }
    if (bucket.isNotEmpty()) {
        result += ZoomDaySection(currentDayId, bucket)
    }
    return result
}

internal fun groupSlotsByMonth(days: List<ZoomDaySection>): List<ZoomMonthSection> {
    if (days.isEmpty()) return emptyList()
    val result = mutableListOf<ZoomMonthSection>()
    var currentMonthId = dayIdToMonthId(days.first().dayId)
    var monthDays = mutableListOf<ZoomDaySection>()
    var monthSlots = mutableListOf<MediaSlot>()
    for (day in days) {
        val monthId = dayIdToMonthId(day.dayId)
        if (monthId != currentMonthId) {
            result += ZoomMonthSection(currentMonthId, monthDays, monthSlots)
            currentMonthId = monthId
            monthDays = mutableListOf()
            monthSlots = mutableListOf()
        }
        monthDays += day
        monthSlots += day.slots
    }
    if (monthDays.isNotEmpty()) {
        result += ZoomMonthSection(currentMonthId, monthDays, monthSlots)
    }
    return result
}

/**
 * Partitions [month]'s continuous [hiColumns]-column grid into row-aligned strips matching
 * [month.days], so collapsing day gaps zips the strips directly into the continuous month grid
 * with a single crossfade (no double-merge).
 */
internal fun buildDaysToMonthsStrips(
    month: ZoomMonthSection,
    loColumns: Int,
    hiColumns: Int,
): List<DaysToMonthsStrip> {
    if (month.days.isEmpty()) return emptyList()
    val totalSlots = month.slots.size
    val totalHiRows = ceil(totalSlots.toFloat() / hiColumns).toInt()
    val loRowsPerDay = month.days.map { day ->
        ceil(day.slots.size.toFloat() / loColumns).toInt().coerceAtLeast(1)
    }
    val totalLoRows = loRowsPerDay.sum().coerceAtLeast(1)

    val strips = ArrayList<DaysToMonthsStrip>(month.days.size)
    var assignedHiRows = 0
    var cumulativeLoRows = 0

    month.days.forEachIndexed { index, day ->
        cumulativeLoRows += loRowsPerDay[index]
        val targetEndRow = if (index == month.days.lastIndex) {
            totalHiRows
        } else {
            ((cumulativeLoRows.toDouble() / totalLoRows) * totalHiRows)
                .roundToInt()
                .coerceIn(assignedHiRows, totalHiRows)
        }
        val startSlot = (assignedHiRows * hiColumns).coerceAtMost(totalSlots)
        val endSlot = (targetEndRow * hiColumns).coerceAtMost(totalSlots)
        val monthSlice = if (startSlot < endSlot) {
            month.slots.subList(startSlot, endSlot)
        } else {
            emptyList()
        }
        strips += DaysToMonthsStrip(
            dayId = day.dayId,
            daySlots = day.slots,
            monthStripSlots = monthSlice,
        )
        assignedHiRows = targetEndRow
    }

    return strips
}

/**
 * Limits composed sections (and truncates an overly large trailing section) to what can actually
 * fit in [viewportHeightPx] at [maxColumnsInBand].
 */
internal fun <T> takeVisibleSections(
    sections: List<T>,
    slotsOf: (T) -> List<MediaSlot>,
    truncate: (T, List<MediaSlot>) -> T,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    horizontalPaddingPx: Float,
    gapPx: Float,
    headerHeightPx: Float,
    maxColumnsInBand: Int,
): List<T> {
    if (sections.isEmpty() || viewportHeightPx <= 0f) return emptyList()
    val tileSizePx = tileWidthForColumns(
        viewportWidthPx = viewportWidthPx,
        columns = maxColumnsInBand,
        horizontalPaddingPx = horizontalPaddingPx,
        gapPx = gapPx,
    )
    val rowStepPx = (tileSizePx + gapPx).coerceAtLeast(1f)
    val limitPx = viewportHeightPx * ViewportOverscanFactor
    val result = mutableListOf<T>()
    var y = 0f
    for (section in sections) {
        if (result.isNotEmpty() && y >= limitPx) break
        y += headerHeightPx
        val slots = slotsOf(section)
        val fullHeight = gridBodyHeightPx(slots.size, maxColumnsInBand, tileSizePx, gapPx)
        val remaining = (limitPx - y).coerceAtLeast(rowStepPx)
        if (fullHeight <= remaining) {
            result += section
            y += fullHeight
        } else {
            val maxRows = ceil(remaining / rowStepPx).toInt() + 1
            val maxItems = (maxRows * maxColumnsInBand).coerceAtMost(slots.size)
            result += truncate(section, slots.subList(0, maxItems))
            break
        }
    }
    return result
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

/**
 * Per-section morphing overlay shown only while [zoomState] has an active pinch or snap handoff.
 *
 * Performance architecture:
 * - [MediaGridZoomState.rawZ] is NEVER read in Composition while moving within a band; it is read
 *   only in Placement and Draw phases.
 * - Every tile is measured ONCE at a fixed `baseTilePx` and resized smoothly via GPU
 *   `placeWithLayer` scaling from `(0, 0)`.
 * - Composed sections are bounded to the viewport height for the active band.
 */
@Composable
internal fun MediaGridZoomOverlay(
    slots: List<MediaSlot>,
    zoomState: MediaGridZoomState,
    requestFactory: MediaImageRequestFactory = koinInject(),
) {
    if (!zoomState.isGestureActive || slots.isEmpty()) return

    val windowSlots = remember(slots, zoomState.anchorSlotIndex) {
        sliceZoomWindow(slots, zoomState.anchorSlotIndex)
    }
    if (windowSlots.isEmpty()) return

    val allDays = remember(windowSlots) { groupSlotsByDay(windowSlots) }
    val allMonths = remember(allDays) { groupSlotsByMonth(allDays) }
    val yearSections = remember(slots, zoomState.anchorSlotIndex) {
        sliceVisibleYearSections(slots, zoomState.anchorSlotIndex)
    }
    val density = LocalDensity.current

    val stickyBandHolder = remember(zoomState) { arrayOfNulls<ZoomOverlayBand>(1) }
    val activeBand by remember(zoomState) {
        derivedStateOf {
            val resolved = resolveOverlayBand(
                rawZ = zoomState.rawZ,
                previousBand = stickyBandHolder[0],
                levels = zoomState.levels,
                preferLowerBandAtBoundary = zoomState.targetLevelIndex < zoomState.rawZ,
            )
            stickyBandHolder[0] = resolved
            resolved
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .clipToBounds(),
    ) {
        val viewportWidthPx = constraints.maxWidth.toFloat()
        val viewportHeightPx = constraints.maxHeight.toFloat()
        val horizontalPaddingPx = with(density) { GridHorizontalPadding.toPx() }
        val gapPx = with(density) { GridTileGap.toPx() }
        val headerHeightPx = with(density) { SectionHeaderHeight.toPx() }

        val activeBandRange = remember(activeBand, zoomState.levels) {
            overlayBandRange(activeBand, zoomState.levels)
        }
        val loBandLevel = zoomState.levels[activeBandRange.first]
        val hiBandLevel = zoomState.levels[activeBandRange.last]
        val baseTilePx = tileWidthForColumns(
            viewportWidthPx = viewportWidthPx,
            columns = loBandLevel.columns,
            horizontalPaddingPx = horizontalPaddingPx,
            gapPx = gapPx,
        ).roundToInt().coerceAtLeast(1)

        val frameProvider: () -> MediaGridZoomFrame = remember(
            zoomState,
            viewportWidthPx,
            horizontalPaddingPx,
            gapPx,
            activeBandRange,
        ) {
            {
                computeGridZoomFrame(
                    rawZ = zoomState.rawZ,
                    viewportWidthPx = viewportWidthPx,
                    horizontalPaddingPx = horizontalPaddingPx,
                    gapPx = gapPx,
                    levels = zoomState.levels,
                    bandLevelRange = activeBandRange,
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = GridHorizontalPadding),
        ) {
            when (activeBand) {
                ZoomOverlayBand.Days -> {
                    val visibleDays = remember(
                        allDays,
                        viewportWidthPx,
                        viewportHeightPx,
                        hiBandLevel.columns,
                    ) {
                        takeVisibleSections(
                            sections = allDays,
                            slotsOf = { it.slots },
                            truncate = { day, sliced -> day.copy(slots = sliced) },
                            viewportWidthPx = viewportWidthPx,
                            viewportHeightPx = viewportHeightPx,
                            horizontalPaddingPx = horizontalPaddingPx,
                            gapPx = gapPx,
                            headerHeightPx = headerHeightPx,
                            maxColumnsInBand = hiBandLevel.columns,
                        )
                    }
                    SameGroupingMorphSections(
                        sections = visibleDays,
                        slotsOf = { it.slots },
                        headerContent = { MediaDayHeader(it.dayId) },
                        baseTilePx = baseTilePx,
                        gapPx = gapPx,
                        headerHeightPx = headerHeightPx,
                        viewportHeightPx = viewportHeightPx,
                        frameProvider = frameProvider,
                        requestFactory = requestFactory,
                        loImagePurpose = loBandLevel.imagePurpose,
                        hiImagePurpose = hiBandLevel.imagePurpose,
                    )
                }

                ZoomOverlayBand.DaysToMonths -> {
                    val visibleMonths = remember(
                        allMonths,
                        viewportWidthPx,
                        viewportHeightPx,
                        hiBandLevel.columns,
                    ) {
                        takeVisibleSections(
                            sections = allMonths,
                            slotsOf = { it.slots },
                            truncate = { month, sliced ->
                                ZoomMonthSection(month.monthId, groupSlotsByDay(sliced), sliced)
                            },
                            viewportWidthPx = viewportWidthPx,
                            viewportHeightPx = viewportHeightPx,
                            horizontalPaddingPx = horizontalPaddingPx,
                            gapPx = gapPx,
                            headerHeightPx = headerHeightPx,
                            maxColumnsInBand = hiBandLevel.columns,
                        )
                    }
                    DaysToMonthsMorphSections(
                        months = visibleMonths,
                        loColumns = loBandLevel.columns,
                        hiColumns = hiBandLevel.columns,
                        baseTilePx = baseTilePx,
                        gapPx = gapPx,
                        headerHeightPx = headerHeightPx,
                        viewportHeightPx = viewportHeightPx,
                        frameProvider = frameProvider,
                        requestFactory = requestFactory,
                    )
                }

                ZoomOverlayBand.Months -> {
                    val visibleMonths = remember(
                        allMonths,
                        viewportWidthPx,
                        viewportHeightPx,
                        hiBandLevel.columns,
                    ) {
                        takeVisibleSections(
                            sections = allMonths,
                            slotsOf = { it.slots },
                            truncate = { month, sliced ->
                                ZoomMonthSection(month.monthId, groupSlotsByDay(sliced), sliced)
                            },
                            viewportWidthPx = viewportWidthPx,
                            viewportHeightPx = viewportHeightPx,
                            horizontalPaddingPx = horizontalPaddingPx,
                            gapPx = gapPx,
                            headerHeightPx = headerHeightPx,
                            maxColumnsInBand = hiBandLevel.columns,
                        )
                    }
                    SameGroupingMorphSections(
                        sections = visibleMonths,
                        slotsOf = { it.slots },
                        headerContent = { MediaMonthHeader(it.monthId) },
                        baseTilePx = baseTilePx,
                        gapPx = gapPx,
                        headerHeightPx = headerHeightPx,
                        viewportHeightPx = viewportHeightPx,
                        frameProvider = frameProvider,
                        requestFactory = requestFactory,
                        loImagePurpose = loBandLevel.imagePurpose,
                        hiImagePurpose = hiBandLevel.imagePurpose,
                        maxLoSlotsPerSection = maxSlotsVisibleAtColumns(
                            viewportHeightPx = viewportHeightPx,
                            tileSizePx = baseTilePx.toFloat(),
                            gapPx = gapPx,
                            columns = loBandLevel.columns,
                        ),
                    )
                }

                ZoomOverlayBand.MonthsToYears -> {
                    val visibleMonths = remember(
                        allMonths,
                        viewportWidthPx,
                        viewportHeightPx,
                        loBandLevel.columns,
                    ) {
                        takeVisibleSections(
                            sections = allMonths,
                            slotsOf = { it.slots },
                            truncate = { month, sliced ->
                                ZoomMonthSection(month.monthId, groupSlotsByDay(sliced), sliced)
                            },
                            viewportWidthPx = viewportWidthPx,
                            viewportHeightPx = viewportHeightPx,
                            horizontalPaddingPx = horizontalPaddingPx,
                            gapPx = gapPx,
                            headerHeightPx = headerHeightPx,
                            maxColumnsInBand = loBandLevel.columns,
                        )
                    }
                    MonthsToYearsMorphSections(
                        months = visibleMonths,
                        years = yearSections,
                        baseTilePx = baseTilePx,
                        gapPx = gapPx,
                        headerHeightPx = headerHeightPx,
                        viewportHeightPx = viewportHeightPx,
                        frameProvider = frameProvider,
                        requestFactory = requestFactory,
                    )
                }

                ZoomOverlayBand.Years -> {
                    SameGroupingMorphSections(
                        sections = yearSections,
                        slotsOf = { it.slots },
                        headerContent = { MediaYearHeader(it.year) },
                        baseTilePx = baseTilePx,
                        gapPx = gapPx,
                        headerHeightPx = headerHeightPx,
                        viewportHeightPx = viewportHeightPx,
                        frameProvider = frameProvider,
                        requestFactory = requestFactory,
                        loImagePurpose = loBandLevel.imagePurpose,
                        hiImagePurpose = hiBandLevel.imagePurpose,
                    )
                }
            }
        }
    }
}

@Composable
private fun <T> SameGroupingMorphSections(
    sections: List<T>,
    slotsOf: (T) -> List<MediaSlot>,
    headerContent: @Composable (T) -> Unit,
    baseTilePx: Int,
    gapPx: Float,
    headerHeightPx: Float,
    viewportHeightPx: Float,
    frameProvider: () -> MediaGridZoomFrame,
    requestFactory: MediaImageRequestFactory,
    loImagePurpose: MediaImagePurpose,
    hiImagePurpose: MediaImagePurpose,
    maxLoSlotsPerSection: Int = Int.MAX_VALUE,
) {
    val headerHeightInt = headerHeightPx.roundToInt().coerceAtLeast(1)
    val viewportHeightInt = viewportHeightPx.roundToInt().coerceAtLeast(1)

    Layout(
        content = {
            sections.forEach { section ->
                val slots = slotsOf(section)
                val loSlots = if (slots.size > maxLoSlotsPerSection) {
                    slots.subList(0, maxLoSlotsPerSection)
                } else {
                    slots
                }
                headerContent(section)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawWithContent {
                            val frame = frameProvider()
                            val hLo = gridBodyHeightPx(
                                slots.size,
                                frame.loLevel.columns,
                                frame.tileSizePx,
                                gapPx,
                            )
                            val hHi = gridBodyHeightPx(
                                slots.size,
                                frame.hiLevel.columns,
                                frame.tileSizePx,
                                gapPx,
                            )
                            val bodyHeight = (hLo + (hHi - hLo) * frame.t).coerceAtLeast(0f)
                            if (bodyHeight > 0f) {
                                clipRect(0f, 0f, size.width, bodyHeight) {
                                    this@drawWithContent.drawContent()
                                }
                            }
                        },
                ) {
                    MorphTileGrid(
                        slots = loSlots,
                        baseTilePx = baseTilePx,
                        gapPx = gapPx,
                        viewportHeightInt = viewportHeightInt,
                        columnsOf = { it.loLevel.columns },
                        alphaOf = { it.alphaLo },
                        frameProvider = frameProvider,
                        requestFactory = requestFactory,
                        imagePurpose = loImagePurpose,
                    )
                    MorphTileGrid(
                        slots = slots,
                        baseTilePx = baseTilePx,
                        gapPx = gapPx,
                        viewportHeightInt = viewportHeightInt,
                        columnsOf = { it.hiLevel.columns },
                        alphaOf = { it.alphaHi },
                        frameProvider = frameProvider,
                        requestFactory = requestFactory,
                        imagePurpose = hiImagePurpose,
                    )
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val headerConstraints = Constraints.fixed(constraints.maxWidth, headerHeightInt)
        val bodyConstraints = Constraints.fixed(constraints.maxWidth, viewportHeightInt)
        val placeables = measurables.mapIndexed { index, measurable ->
            measurable.measure(if (index % 2 == 0) headerConstraints else bodyConstraints)
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            val frame = frameProvider()
            var currentY = 0f
            for (i in sections.indices) {
                if (currentY >= viewportHeightPx) break
                placeables[i * 2].place(x = 0, y = currentY.roundToInt())
                currentY += headerHeightPx
                if (currentY < viewportHeightPx) {
                    placeables[i * 2 + 1].place(x = 0, y = currentY.roundToInt())
                }
                val count = slotsOf(sections[i]).size
                val hLo = gridBodyHeightPx(count, frame.loLevel.columns, frame.tileSizePx, gapPx)
                val hHi = gridBodyHeightPx(count, frame.hiLevel.columns, frame.tileSizePx, gapPx)
                currentY += (hLo + (hHi - hLo) * frame.t).coerceAtLeast(0f)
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
    baseTilePx: Int,
    gapPx: Float,
    headerHeightPx: Float,
    viewportHeightPx: Float,
    frameProvider: () -> MediaGridZoomFrame,
    requestFactory: MediaImageRequestFactory,
) {
    val monthStrips = remember(months, loColumns, hiColumns) {
        months.map { month ->
            month to buildDaysToMonthsStrips(month, loColumns = loColumns, hiColumns = hiColumns)
        }
    }
    val headerHeightInt = headerHeightPx.roundToInt().coerceAtLeast(1)
    val viewportHeightInt = viewportHeightPx.roundToInt().coerceAtLeast(1)

    Layout(
        content = {
            monthStrips.forEach { (month, strips) ->
                SlidingHeaderSlot(
                    headerHeightPx = headerHeightPx,
                    heightFractionOf = { it.monthHeaderFraction },
                    textAlphaOf = { it.monthTextAlpha },
                    frameProvider = frameProvider,
                ) { modifier -> MediaMonthHeader(month.monthId, modifier = modifier) }

                strips.forEach { strip ->
                    SlidingHeaderSlot(
                        headerHeightPx = headerHeightPx,
                        heightFractionOf = { it.dayHeaderFraction },
                        textAlphaOf = { it.dayTextAlpha },
                        frameProvider = frameProvider,
                    ) { modifier -> MediaDayHeader(strip.dayId, modifier = modifier) }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .drawWithContent {
                                val frame = frameProvider()
                                val hLo = gridBodyHeightPx(
                                    strip.daySlots.size,
                                    frame.loLevel.columns,
                                    frame.tileSizePx,
                                    gapPx,
                                )
                                val hHi = gridBodyHeightPx(
                                    strip.monthStripSlots.size,
                                    frame.hiLevel.columns,
                                    frame.tileSizePx,
                                    gapPx,
                                )
                                val stripH = (hLo + (hHi - hLo) * frame.t).coerceAtLeast(0f)
                                if (stripH > 0f) {
                                    clipRect(0f, 0f, size.width, stripH) {
                                        this@drawWithContent.drawContent()
                                    }
                                }
                            },
                    ) {
                        MorphTileGrid(
                            slots = strip.daySlots,
                            baseTilePx = baseTilePx,
                            gapPx = gapPx,
                            viewportHeightInt = viewportHeightInt,
                            columnsOf = { it.loLevel.columns },
                            alphaOf = { it.alphaLo },
                            frameProvider = frameProvider,
                            requestFactory = requestFactory,
                        )
                        if (strip.monthStripSlots.isNotEmpty()) {
                            MorphTileGrid(
                                slots = strip.monthStripSlots,
                                baseTilePx = baseTilePx,
                                gapPx = gapPx,
                                viewportHeightInt = viewportHeightInt,
                                columnsOf = { it.hiLevel.columns },
                                alphaOf = { it.alphaHi },
                                frameProvider = frameProvider,
                                requestFactory = requestFactory,
                            )
                        }
                    }
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val headerConstraints = Constraints.fixed(constraints.maxWidth, headerHeightInt)
        val bodyConstraints = Constraints.fixed(constraints.maxWidth, viewportHeightInt)

        val placeables = ArrayList<Placeable>(measurables.size)
        var cursor = 0
        monthStrips.forEach { (_, strips) ->
            placeables += measurables[cursor++].measure(headerConstraints)
            repeat(strips.size) {
                placeables += measurables[cursor++].measure(headerConstraints)
                placeables += measurables[cursor++].measure(bodyConstraints)
            }
        }

        layout(constraints.maxWidth, constraints.maxHeight) {
            val frame = frameProvider()
            val monthHeaderH = headerHeightPx * frame.monthHeaderFraction
            val dayGapH = headerHeightPx * frame.dayHeaderFraction
            var currentY = 0f
            var pIdx = 0

            for ((_, strips) in monthStrips) {
                if (currentY >= viewportHeightPx) break
                val monthHeaderPlaceable = placeables[pIdx++]
                if (monthHeaderH > 0.5f) {
                    monthHeaderPlaceable.place(x = 0, y = currentY.roundToInt())
                }
                currentY += monthHeaderH

                for (stripIndex in strips.indices) {
                    val dayHeaderPlaceable = placeables[pIdx++]
                    val stripBodyPlaceable = placeables[pIdx++]
                    if (currentY >= viewportHeightPx) continue

                    val gapBeforeStrip = if (stripIndex == 0) {
                        dayGapH
                    } else {
                        gapPx + (headerHeightPx - gapPx) * frame.dayHeaderFraction
                    }
                    if (dayGapH > 0.5f) {
                        dayHeaderPlaceable.place(x = 0, y = currentY.roundToInt())
                    }
                    currentY += gapBeforeStrip

                    val strip = strips[stripIndex]
                    if (currentY < viewportHeightPx) {
                        stripBodyPlaceable.place(x = 0, y = currentY.roundToInt())
                    }
                    val hLo = gridBodyHeightPx(
                        strip.daySlots.size,
                        frame.loLevel.columns,
                        frame.tileSizePx,
                        gapPx,
                    )
                    val hHi = gridBodyHeightPx(
                        strip.monthStripSlots.size,
                        frame.hiLevel.columns,
                        frame.tileSizePx,
                        gapPx,
                    )
                    currentY += (hLo + (hHi - hLo) * frame.t).coerceAtLeast(0f)
                }
            }
        }
    }
}

@Composable
private fun SlidingHeaderSlot(
    headerHeightPx: Float,
    heightFractionOf: (MediaGridZoomFrame) -> Float,
    textAlphaOf: (MediaGridZoomFrame) -> Float,
    frameProvider: () -> MediaGridZoomFrame,
    content: @Composable (Modifier) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .drawWithContent {
                val slotH = headerHeightPx * heightFractionOf(frameProvider())
                if (slotH > 0.5f) {
                    clipRect(0f, 0f, size.width, slotH) {
                        this@drawWithContent.drawContent()
                    }
                }
            },
    ) {
        content(
            Modifier.graphicsLayer {
                val frame = frameProvider()
                val slotH = headerHeightPx * heightFractionOf(frame)
                translationY = slotH - headerHeightPx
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
    baseTilePx: Int,
    gapPx: Float,
    headerHeightPx: Float,
    viewportHeightPx: Float,
    frameProvider: () -> MediaGridZoomFrame,
    requestFactory: MediaImageRequestFactory,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        MorphStaticLayer(
            sections = months,
            slotsOf = { it.slots },
            headerContent = { month, modifier -> MediaMonthHeader(month.monthId, modifier) },
            baseTilePx = baseTilePx,
            gapPx = gapPx,
            headerHeightPx = headerHeightPx,
            viewportHeightPx = viewportHeightPx,
            columnsOf = { it.loLevel.columns },
            layerAlphaOf = { it.alphaLo },
            headerAlphaOf = { it.dayTextAlpha },
            frameProvider = frameProvider,
            requestFactory = requestFactory,
        )
        MorphStaticLayer(
            sections = years,
            slotsOf = { it.slots },
            headerContent = { year, modifier -> MediaYearHeader(year.year, modifier) },
            baseTilePx = baseTilePx,
            gapPx = gapPx,
            headerHeightPx = headerHeightPx,
            viewportHeightPx = viewportHeightPx,
            columnsOf = { it.hiLevel.columns },
            layerAlphaOf = { it.alphaHi },
            headerAlphaOf = { it.yearTextAlpha },
            frameProvider = frameProvider,
            requestFactory = requestFactory,
        )
    }
}

@Composable
private fun <T> MorphStaticLayer(
    sections: List<T>,
    slotsOf: (T) -> List<MediaSlot>,
    headerContent: @Composable (T, Modifier) -> Unit,
    baseTilePx: Int,
    gapPx: Float,
    headerHeightPx: Float,
    viewportHeightPx: Float,
    columnsOf: (MediaGridZoomFrame) -> Int,
    layerAlphaOf: (MediaGridZoomFrame) -> Float,
    headerAlphaOf: (MediaGridZoomFrame) -> Float,
    frameProvider: () -> MediaGridZoomFrame,
    requestFactory: MediaImageRequestFactory,
) {
    val headerHeightInt = headerHeightPx.roundToInt().coerceAtLeast(1)
    val viewportHeightInt = viewportHeightPx.roundToInt().coerceAtLeast(1)

    Layout(
        content = {
            sections.forEach { section ->
                headerContent(
                    section,
                    Modifier.graphicsLayer { alpha = headerAlphaOf(frameProvider()) },
                )
                MorphTileGrid(
                    slots = slotsOf(section),
                    baseTilePx = baseTilePx,
                    gapPx = gapPx,
                    viewportHeightInt = viewportHeightInt,
                    columnsOf = columnsOf,
                    alphaOf = layerAlphaOf,
                    frameProvider = frameProvider,
                    requestFactory = requestFactory,
                    imagePurpose = MediaImagePurpose.DenseTimelineThumbnail,
                )
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val headerConstraints = Constraints.fixed(constraints.maxWidth, headerHeightInt)
        val bodyConstraints = Constraints.fixed(constraints.maxWidth, viewportHeightInt)
        val placeables = measurables.mapIndexed { index, measurable ->
            measurable.measure(if (index % 2 == 0) headerConstraints else bodyConstraints)
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            val frame = frameProvider()
            if (layerAlphaOf(frame) <= 0.001f) return@layout
            val cols = columnsOf(frame)
            var currentY = 0f
            for (i in sections.indices) {
                if (currentY >= viewportHeightPx) break
                placeables[i * 2].place(x = 0, y = currentY.roundToInt())
                currentY += headerHeightPx
                if (currentY < viewportHeightPx) {
                    placeables[i * 2 + 1].place(x = 0, y = currentY.roundToInt())
                }
                currentY += gridBodyHeightPx(
                    itemCount = slotsOf(sections[i]).size,
                    columns = cols,
                    tileSizePx = frame.tileSizePx,
                    gapPx = gapPx,
                )
            }
        }
    }
}

private fun maxSlotsVisibleAtColumns(
    viewportHeightPx: Float,
    tileSizePx: Float,
    gapPx: Float,
    columns: Int,
): Int {
    val rowStep = (tileSizePx + gapPx).coerceAtLeast(1f)
    val rows = ceil((viewportHeightPx * ViewportOverscanFactor) / rowStep).toInt() + 1
    return (rows * columns).coerceAtLeast(columns)
}

@Composable
private fun MorphTileGrid(
    slots: List<MediaSlot>,
    baseTilePx: Int,
    gapPx: Float,
    viewportHeightInt: Int,
    columnsOf: (MediaGridZoomFrame) -> Int,
    alphaOf: (MediaGridZoomFrame) -> Float,
    frameProvider: () -> MediaGridZoomFrame,
    requestFactory: MediaImageRequestFactory,
    imagePurpose: MediaImagePurpose = MediaImagePurpose.TimelineThumbnail,
) {
    Layout(
        content = {
            slots.forEach { slot ->
                MorphTile(
                    slot = slot,
                    imagePurpose = imagePurpose,
                    requestFactory = requestFactory,
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
    ) { measurables, constraints ->
        val tileConstraints = Constraints.fixed(baseTilePx, baseTilePx)
        val placeables = measurables.map { it.measure(tileConstraints) }
        layout(constraints.maxWidth, viewportHeightInt) {
            val frame = frameProvider()
            val layerAlpha = alphaOf(frame)
            if (layerAlpha <= 0.001f) return@layout
            val columns = columnsOf(frame).coerceAtLeast(1)
            val scale = frame.tileSizePx / baseTilePx.toFloat()
            val step = frame.tileSizePx + gapPx
            val maxVisibleY = viewportHeightInt.toFloat()
            for (index in placeables.indices) {
                val col = index % columns
                val row = index / columns
                val yPx = row * step
                if (yPx >= maxVisibleY) break
                placeables[index].placeWithLayer(
                    x = (col * step).roundToInt(),
                    y = yPx.roundToInt(),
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

private val GridHorizontalPadding = 2.dp
private val GridTileGap = 1.dp
private val SectionHeaderHeight = 44.dp
private const val BandBoundaryEpsilon = 0.001f
private const val ViewportOverscanFactor = 1.15f
private const val ZoomWindowMaxSlots = 240
private const val ZoomWindowMaxYears = 6
