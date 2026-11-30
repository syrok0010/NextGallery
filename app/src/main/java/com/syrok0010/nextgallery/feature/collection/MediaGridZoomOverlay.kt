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

private enum class ZoomOverlayBand {
    Days,
    DaysToMonths,
    Months,
    MonthsToYears,
    Years,
}

/**
 * Slices a bounded window of slots starting from the first visible day (or month) so that
 * per-section pinch morphing stays fast even on archives with tens of thousands of items.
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
 * [month.days], so that collapsing day gaps zips the strips directly into the continuous month
 * grid with a single crossfade (no double-merge).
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
 * Limits composed day sections (and truncates an overly large trailing day) to what can actually
 * fit in [viewportHeightPx] at [maxColumnsInBand].
 */
internal fun takeVisibleDaySections(
    days: List<ZoomDaySection>,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    horizontalPaddingPx: Float,
    gapPx: Float,
    headerHeightPx: Float,
    maxColumnsInBand: Int,
): List<ZoomDaySection> {
    if (days.isEmpty() || viewportHeightPx <= 0f) return emptyList()
    val tileSizePx = tileWidthForColumns(
        viewportWidthPx = viewportWidthPx,
        columns = maxColumnsInBand,
        horizontalPaddingPx = horizontalPaddingPx,
        gapPx = gapPx,
    )
    val rowStepPx = (tileSizePx + gapPx).coerceAtLeast(1f)
    val limitPx = viewportHeightPx * ViewportOverscanFactor
    val result = mutableListOf<ZoomDaySection>()
    var y = 0f
    for (day in days) {
        if (result.isNotEmpty() && y >= limitPx) break
        y += headerHeightPx
        val fullHeight = gridBodyHeightPx(day.slots.size, maxColumnsInBand, tileSizePx, gapPx)
        val remaining = (limitPx - y).coerceAtLeast(rowStepPx)
        if (fullHeight <= remaining) {
            result += day
            y += fullHeight
        } else {
            val maxRows = ceil(remaining / rowStepPx).toInt() + 1
            val maxItems = (maxRows * maxColumnsInBand).coerceAtMost(day.slots.size)
            result += day.copy(slots = day.slots.subList(0, maxItems))
            break
        }
    }
    return result
}

internal fun takeVisibleMonthSections(
    months: List<ZoomMonthSection>,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    horizontalPaddingPx: Float,
    gapPx: Float,
    headerHeightPx: Float,
    maxColumnsInBand: Int,
): List<ZoomMonthSection> {
    if (months.isEmpty() || viewportHeightPx <= 0f) return emptyList()
    val tileSizePx = tileWidthForColumns(
        viewportWidthPx = viewportWidthPx,
        columns = maxColumnsInBand,
        horizontalPaddingPx = horizontalPaddingPx,
        gapPx = gapPx,
    )
    val rowStepPx = (tileSizePx + gapPx).coerceAtLeast(1f)
    val limitPx = viewportHeightPx * ViewportOverscanFactor
    val result = mutableListOf<ZoomMonthSection>()
    var y = 0f
    for (month in months) {
        if (result.isNotEmpty() && y >= limitPx) break
        y += headerHeightPx
        val fullHeight = gridBodyHeightPx(month.slots.size, maxColumnsInBand, tileSizePx, gapPx)
        val remaining = (limitPx - y).coerceAtLeast(rowStepPx)
        if (fullHeight <= remaining) {
            result += month
            y += fullHeight
        } else {
            val maxRows = ceil(remaining / rowStepPx).toInt() + 1
            val maxItems = (maxRows * maxColumnsInBand).coerceAtMost(month.slots.size)
            val truncatedSlots = month.slots.subList(0, maxItems)
            result += ZoomMonthSection(
                monthId = month.monthId,
                days = groupSlotsByDay(truncatedSlots),
                slots = truncatedSlots,
            )
            break
        }
    }
    return result
}

private fun zoomOverlayBandFor(rawZ: Float, levels: List<MediaGridZoomLevel>): ZoomOverlayBand {
    val maxZ = (levels.size - 1).toFloat()
    val clampedZ = rawZ.coerceIn(0f, maxZ)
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
 * Per-section morphing overlay shown only while a pinch gesture or its snap animation is active.
 *
 * Performance architecture:
 * - [MediaGridZoomState.rawZ] is NEVER read in Composition while moving within a band; it is read
 *   only in Placement and Draw phases.
 * - Every tile is measured ONCE at a fixed `baseTilePx` (so Coil never re-resolves sizes or
 *   re-measures during pinch) and resized smoothly via GPU `placeWithLayer` scaling from `(0, 0)`.
 * - Composed sections are bounded to the viewport height for the active band.
 */
@Composable
internal fun MediaGridZoomOverlay(
    windowSlots: List<MediaSlot>,
    yearSections: List<ZoomYearSection>,
    zoomState: MediaGridZoomState,
    requestFactory: MediaImageRequestFactory = koinInject(),
) {
    val allDays = remember(windowSlots) { groupSlotsByDay(windowSlots) }
    val allMonths = remember(allDays) { groupSlotsByMonth(allDays) }
    val density = LocalDensity.current

    val activeBand by remember(zoomState) {
        derivedStateOf { zoomOverlayBandFor(zoomState.rawZ, zoomState.levels) }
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

        val frameProvider: () -> MediaGridZoomFrame = remember(
            zoomState,
            viewportWidthPx,
            horizontalPaddingPx,
            gapPx,
        ) {
            {
                computeGridZoomFrame(
                    rawZ = zoomState.rawZ,
                    viewportWidthPx = viewportWidthPx,
                    horizontalPaddingPx = horizontalPaddingPx,
                    gapPx = gapPx,
                    levels = zoomState.levels,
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
                    val maxDaysCols = remember(zoomState.levels) {
                        zoomState.levels
                            .filter { it.grouping == MediaGridGrouping.Days }
                            .maxOfOrNull { it.columns } ?: 4
                    }
                    val minDaysCols = remember(zoomState.levels) {
                        zoomState.levels
                            .filter { it.grouping == MediaGridGrouping.Days }
                            .minOfOrNull { it.columns } ?: 2
                    }
                    val visibleDays = remember(
                        allDays,
                        viewportWidthPx,
                        viewportHeightPx,
                        horizontalPaddingPx,
                        gapPx,
                        headerHeightPx,
                        maxDaysCols,
                    ) {
                        takeVisibleDaySections(
                            days = allDays,
                            viewportWidthPx = viewportWidthPx,
                            viewportHeightPx = viewportHeightPx,
                            horizontalPaddingPx = horizontalPaddingPx,
                            gapPx = gapPx,
                            headerHeightPx = headerHeightPx,
                            maxColumnsInBand = maxDaysCols,
                        )
                    }
                    val baseTilePx = tileWidthForColumns(
                        viewportWidthPx = viewportWidthPx,
                        columns = minDaysCols,
                        horizontalPaddingPx = horizontalPaddingPx,
                        gapPx = gapPx,
                    ).roundToInt().coerceAtLeast(1)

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
                    )
                }

                ZoomOverlayBand.DaysToMonths -> {
                    val boundaryCols = remember(zoomState.levels) {
                        val idx = zoomState.levels.zipWithNext().indexOfFirst { (a, b) ->
                            a.grouping == MediaGridGrouping.Days &&
                                b.grouping == MediaGridGrouping.Months
                        }
                        if (idx >= 0) {
                            zoomState.levels[idx].columns to zoomState.levels[idx + 1].columns
                        } else {
                            4 to 6
                        }
                    }
                    val visibleMonths = remember(
                        allMonths,
                        viewportWidthPx,
                        viewportHeightPx,
                        horizontalPaddingPx,
                        gapPx,
                        headerHeightPx,
                        boundaryCols,
                    ) {
                        takeVisibleMonthSections(
                            months = allMonths,
                            viewportWidthPx = viewportWidthPx,
                            viewportHeightPx = viewportHeightPx,
                            horizontalPaddingPx = horizontalPaddingPx,
                            gapPx = gapPx,
                            headerHeightPx = headerHeightPx,
                            maxColumnsInBand = boundaryCols.second,
                        )
                    }
                    val baseTilePx = tileWidthForColumns(
                        viewportWidthPx = viewportWidthPx,
                        columns = boundaryCols.first,
                        horizontalPaddingPx = horizontalPaddingPx,
                        gapPx = gapPx,
                    ).roundToInt().coerceAtLeast(1)

                    DaysToMonthsMorphSections(
                        months = visibleMonths,
                        loColumns = boundaryCols.first,
                        hiColumns = boundaryCols.second,
                        baseTilePx = baseTilePx,
                        gapPx = gapPx,
                        headerHeightPx = headerHeightPx,
                        viewportHeightPx = viewportHeightPx,
                        frameProvider = frameProvider,
                        requestFactory = requestFactory,
                    )
                }

                ZoomOverlayBand.Months -> {
                    val maxMonthsCols = remember(zoomState.levels) {
                        zoomState.levels
                            .filter { it.grouping == MediaGridGrouping.Months }
                            .maxOfOrNull { it.columns } ?: 15
                    }
                    val minMonthsCols = remember(zoomState.levels) {
                        zoomState.levels
                            .filter { it.grouping == MediaGridGrouping.Months }
                            .minOfOrNull { it.columns } ?: 6
                    }
                    val visibleMonths = remember(
                        allMonths,
                        viewportWidthPx,
                        viewportHeightPx,
                        horizontalPaddingPx,
                        gapPx,
                        headerHeightPx,
                        maxMonthsCols,
                    ) {
                        takeVisibleMonthSections(
                            months = allMonths,
                            viewportWidthPx = viewportWidthPx,
                            viewportHeightPx = viewportHeightPx,
                            horizontalPaddingPx = horizontalPaddingPx,
                            gapPx = gapPx,
                            headerHeightPx = headerHeightPx,
                            maxColumnsInBand = maxMonthsCols,
                        )
                    }
                    val baseTilePx = tileWidthForColumns(
                        viewportWidthPx = viewportWidthPx,
                        columns = minMonthsCols,
                        horizontalPaddingPx = horizontalPaddingPx,
                        gapPx = gapPx,
                    ).roundToInt().coerceAtLeast(1)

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
                        loImagePurpose = MediaImagePurpose.TimelineThumbnail,
                        hiImagePurpose = MediaImagePurpose.DenseTimelineThumbnail,
                        maxLoSlotsPerSection = maxSlotsVisibleAtColumns(
                            viewportHeightPx = viewportHeightPx,
                            tileSizePx = baseTilePx.toFloat(),
                            gapPx = gapPx,
                            columns = minMonthsCols,
                        ),
                    )
                }

                ZoomOverlayBand.MonthsToYears -> {
                    val boundaryCols = remember(zoomState.levels) {
                        val idx = zoomState.levels.zipWithNext().indexOfFirst { (a, b) ->
                            a.grouping == MediaGridGrouping.Months &&
                                b.grouping == MediaGridGrouping.Years
                        }
                        if (idx >= 0) {
                            zoomState.levels[idx].columns to zoomState.levels[idx + 1].columns
                        } else {
                            15 to 20
                        }
                    }
                    val visibleMonths = remember(
                        allMonths,
                        viewportWidthPx,
                        viewportHeightPx,
                        horizontalPaddingPx,
                        gapPx,
                        headerHeightPx,
                        boundaryCols,
                    ) {
                        takeVisibleMonthSections(
                            months = allMonths,
                            viewportWidthPx = viewportWidthPx,
                            viewportHeightPx = viewportHeightPx,
                            horizontalPaddingPx = horizontalPaddingPx,
                            gapPx = gapPx,
                            headerHeightPx = headerHeightPx,
                            maxColumnsInBand = boundaryCols.first,
                        )
                    }
                    val baseTilePx = tileWidthForColumns(
                        viewportWidthPx = viewportWidthPx,
                        columns = boundaryCols.first,
                        horizontalPaddingPx = horizontalPaddingPx,
                        gapPx = gapPx,
                    ).roundToInt().coerceAtLeast(1)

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
                    val yearCols = remember(zoomState.levels) {
                        zoomState.levels
                            .filter { it.grouping == MediaGridGrouping.Years }
                            .minOfOrNull { it.columns } ?: 20
                    }
                    val baseTilePx = tileWidthForColumns(
                        viewportWidthPx = viewportWidthPx,
                        columns = yearCols,
                        horizontalPaddingPx = horizontalPaddingPx,
                        gapPx = gapPx,
                    ).roundToInt().coerceAtLeast(1)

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
                        loImagePurpose = MediaImagePurpose.DenseTimelineThumbnail,
                        hiImagePurpose = MediaImagePurpose.DenseTimelineThumbnail,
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
    loImagePurpose: MediaImagePurpose = MediaImagePurpose.TimelineThumbnail,
    hiImagePurpose: MediaImagePurpose = MediaImagePurpose.TimelineThumbnail,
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
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val headerConstraints = Constraints.fixed(constraints.maxWidth, headerHeightInt)
        val bodyConstraints = Constraints.fixed(constraints.maxWidth, viewportHeightInt)
        val placeables = measurables.mapIndexed { index, measurable ->
            if (index % 2 == 0) {
                measurable.measure(headerConstraints)
            } else {
                measurable.measure(bodyConstraints)
            }
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            val frame = frameProvider()
            var currentY = 0f
            for (i in sections.indices) {
                if (currentY >= viewportHeightPx) break
                val headerPlaceable = placeables[i * 2]
                val bodyPlaceable = placeables[i * 2 + 1]
                headerPlaceable.place(x = 0, y = currentY.roundToInt())
                currentY += headerHeightPx
                if (currentY < viewportHeightPx) {
                    bodyPlaceable.place(x = 0, y = currentY.roundToInt())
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
 * Single-crossfade zipper transition between Days (4 cols) and Months (6 cols):
 * - Day labels fade out early (0..0.25) while day gaps zip shut from `headerHeightPx` to `gapPx`
 *   over (0..0.85).
 * - Each strip directly crossfades `lo` (4-col day slots) <-> `hi` (row-aligned slice of the
 *   continuous 6-col month grid), so tiles glide on a single continuous trajectory without a
 *   second merge crossfade.
 * - Month header opens at the top in the late phase (0.72..1.0) and its text fades in (0.82..1.0).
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

    // Flatten into a single Layout: for each month, emit 1 month header + 2 children per strip
    // (day header + clipped morph strip).
    Layout(
        content = {
            monthStrips.forEach { (month, strips) ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawWithContent {
                            val frame = frameProvider()
                            val slotH = headerHeightPx * frame.monthHeaderFraction
                            if (slotH > 0.5f) {
                                clipRect(0f, 0f, size.width, slotH) {
                                    this@drawWithContent.drawContent()
                                }
                            }
                        },
                ) {
                    MediaMonthHeader(
                        monthId = month.monthId,
                        modifier = Modifier.graphicsLayer {
                            val frame = frameProvider()
                            val slotH = headerHeightPx * frame.monthHeaderFraction
                            translationY = slotH - headerHeightPx
                            alpha = frame.monthTextAlpha
                        },
                    )
                }

                strips.forEach { strip ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .drawWithContent {
                                val frame = frameProvider()
                                val slotH = headerHeightPx * frame.dayHeaderFraction
                                if (slotH > 0.5f) {
                                    clipRect(0f, 0f, size.width, slotH) {
                                        this@drawWithContent.drawContent()
                                    }
                                }
                            },
                    ) {
                        MediaDayHeader(
                            dayId = strip.dayId,
                            modifier = Modifier.graphicsLayer {
                                val frame = frameProvider()
                                val slotH = headerHeightPx * frame.dayHeaderFraction
                                translationY = slotH - headerHeightPx
                                alpha = frame.dayTextAlpha
                            },
                        )
                    }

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
                    }
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val headerConstraints = Constraints.fixed(constraints.maxWidth, headerHeightInt)
        val bodyConstraints = Constraints.fixed(constraints.maxWidth, viewportHeightInt)

        val placeables = ArrayList<androidx.compose.ui.layout.Placeable>(measurables.size)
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

/**
 * Direct crossfade between dense Months (15 cols) and sampled Years (20 cols):
 * - Months layer (`lo`) shrinks continuously and fades out; month headers fade out early (0..0.25).
 * - Years layer (`hi`) shrinks into its 20-col target layout and fades in with pre-allocated empty
 *   header slots; year labels (`2026`, `2025`, ...) fade in late (0.72..1.0).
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
    val headerHeightInt = headerHeightPx.roundToInt().coerceAtLeast(1)
    val viewportHeightInt = viewportHeightPx.roundToInt().coerceAtLeast(1)

    Box(modifier = Modifier.fillMaxSize()) {
        // Years layer (`hi`): fades in with late year-header text reveal.
        Layout(
            content = {
                years.forEach { yearSection ->
                    MediaYearHeader(
                        year = yearSection.year,
                        modifier = Modifier.graphicsLayer {
                            alpha = frameProvider().yearTextAlpha
                        },
                    )
                    MorphTileGrid(
                        slots = yearSection.slots,
                        baseTilePx = baseTilePx,
                        gapPx = gapPx,
                        viewportHeightInt = viewportHeightInt,
                        columnsOf = { it.hiLevel.columns },
                        alphaOf = { it.alphaHi },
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
                if (index % 2 == 0) {
                    measurable.measure(headerConstraints)
                } else {
                    measurable.measure(bodyConstraints)
                }
            }
            layout(constraints.maxWidth, constraints.maxHeight) {
                val frame = frameProvider()
                if (frame.alphaHi <= 0.001f) return@layout
                var currentY = 0f
                for (i in years.indices) {
                    if (currentY >= viewportHeightPx) break
                    placeables[i * 2].place(x = 0, y = currentY.roundToInt())
                    currentY += headerHeightPx
                    if (currentY < viewportHeightPx) {
                        placeables[i * 2 + 1].place(x = 0, y = currentY.roundToInt())
                    }
                    currentY += gridBodyHeightPx(
                        itemCount = years[i].slots.size,
                        columns = frame.hiLevel.columns,
                        tileSizePx = frame.tileSizePx,
                        gapPx = gapPx,
                    )
                }
            }
        }

        // Months layer (`lo`): shrinks and fades out; month headers fade out early.
        Layout(
            content = {
                months.forEach { monthSection ->
                    MediaMonthHeader(
                        monthId = monthSection.monthId,
                        modifier = Modifier.graphicsLayer {
                            alpha = frameProvider().dayTextAlpha
                        },
                    )
                    MorphTileGrid(
                        slots = monthSection.slots,
                        baseTilePx = baseTilePx,
                        gapPx = gapPx,
                        viewportHeightInt = viewportHeightInt,
                        columnsOf = { it.loLevel.columns },
                        alphaOf = { it.alphaLo },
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
                if (index % 2 == 0) {
                    measurable.measure(headerConstraints)
                } else {
                    measurable.measure(bodyConstraints)
                }
            }
            layout(constraints.maxWidth, constraints.maxHeight) {
                val frame = frameProvider()
                if (frame.alphaLo <= 0.001f) return@layout
                var currentY = 0f
                for (i in months.indices) {
                    if (currentY >= viewportHeightPx) break
                    placeables[i * 2].place(x = 0, y = currentY.roundToInt())
                    currentY += headerHeightPx
                    if (currentY < viewportHeightPx) {
                        placeables[i * 2 + 1].place(x = 0, y = currentY.roundToInt())
                    }
                    currentY += gridBodyHeightPx(
                        itemCount = months[i].slots.size,
                        columns = frame.loLevel.columns,
                        tileSizePx = frame.tileSizePx,
                        gapPx = gapPx,
                    )
                }
            }
        }
    }
}

/**
 * Custom zero-recomposition, zero-remeasure grid layout.
 *
 * Every tile is measured ONCE at [baseTilePx] and positioned + GPU-scaled from top-left `(0, 0)`
 * in the placement phase using [frameProvider]. Because tiles in a single grid layer never
 * overlap, per-tile alpha avoids allocating any offscreen compositing FBO.
 */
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
private const val ViewportOverscanFactor = 1.15f
private const val ZoomWindowMaxSlots = 240
private const val ZoomWindowMaxYears = 6
