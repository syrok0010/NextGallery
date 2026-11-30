package com.syrok0010.nextgallery.feature.collection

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
import androidx.compose.ui.unit.dp
import com.syrok0010.nextgallery.feature.images.MediaAssetImage
import com.syrok0010.nextgallery.feature.images.MediaImagePurpose
import com.syrok0010.nextgallery.feature.images.MediaImageRequestFactory
import kotlin.math.ceil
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

@Immutable
private data class MorphOverlayContext(
    val viewportWidthPx: Float,
    val viewportHeightPx: Float,
    val horizontalPaddingPx: Float,
    val gapPx: Float,
    val headerHeightPx: Float,
    val baseTilePx: Int,
    val frameProvider: () -> MediaGridZoomFrame,
    val requestFactory: MediaImageRequestFactory,
) {
    val headerHeightInt: Int get() = headerHeightPx.roundToInt().coerceAtLeast(1)
    val viewportHeightInt: Int get() = viewportHeightPx.roundToInt().coerceAtLeast(1)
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

/**
 * Per-section morphing overlay shown only while [zoomState] has an active pinch or tap-zoom.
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
    val activeBand = zoomState.activeBand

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

        val activeBandRange = remember(activeBand) {
            overlayBandRange(activeBand)
        }
        val loBandLevel = DefaultGridZoomLevels[activeBandRange.first]
        val hiBandLevel = DefaultGridZoomLevels[activeBandRange.last]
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
            activeBandRange,
            requestFactory,
        ) {
            MorphOverlayContext(
                viewportWidthPx = viewportWidthPx,
                viewportHeightPx = viewportHeightPx,
                horizontalPaddingPx = horizontalPaddingPx,
                gapPx = gapPx,
                headerHeightPx = headerHeightPx,
                baseTilePx = baseTilePx,
                frameProvider = {
                    computeGridZoomFrame(
                        rawZ = zoomState.rawZ,
                        viewportWidthPx = viewportWidthPx,
                        horizontalPaddingPx = horizontalPaddingPx,
                        gapPx = gapPx,
                        bandLevelRange = activeBandRange,
                    )
                },
                requestFactory = requestFactory,
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = GridHorizontalPadding),
        ) {
            when (activeBand) {
                ZoomOverlayBand.Days -> {
                    val visibleDays = remember(allDays, ctx, hiBandLevel.columns) {
                        takeVisibleSections(
                            sections = allDays,
                            slotsOf = { it.slots },
                            truncate = { day, sliced -> day.copy(slots = sliced) },
                            viewportWidthPx = ctx.viewportWidthPx,
                            viewportHeightPx = ctx.viewportHeightPx,
                            horizontalPaddingPx = ctx.horizontalPaddingPx,
                            gapPx = ctx.gapPx,
                            headerHeightPx = ctx.headerHeightPx,
                            maxColumnsInBand = hiBandLevel.columns,
                        )
                    }
                    SameGroupingMorphSections(
                        sections = visibleDays,
                        slotsOf = { it.slots },
                        headerContent = { MediaDayHeader(it.dayId) },
                        ctx = ctx,
                        loImagePurpose = loBandLevel.imagePurpose,
                        hiImagePurpose = hiBandLevel.imagePurpose,
                    )
                }

                ZoomOverlayBand.DaysToMonths -> {
                    val visibleMonths = rememberVisibleMonths(allMonths, ctx, hiBandLevel.columns)
                    DaysToMonthsMorphSections(
                        months = visibleMonths,
                        loColumns = loBandLevel.columns,
                        hiColumns = hiBandLevel.columns,
                        ctx = ctx,
                    )
                }

                ZoomOverlayBand.Months -> {
                    val visibleMonths = rememberVisibleMonths(allMonths, ctx, hiBandLevel.columns)
                    SameGroupingMorphSections(
                        sections = visibleMonths,
                        slotsOf = { it.slots },
                        headerContent = { MediaMonthHeader(it.monthId) },
                        ctx = ctx,
                        loImagePurpose = loBandLevel.imagePurpose,
                        hiImagePurpose = hiBandLevel.imagePurpose,
                        maxLoSlotsPerSection = maxSlotsVisibleAtColumns(
                            viewportHeightPx = ctx.viewportHeightPx,
                            tileSizePx = ctx.baseTilePx.toFloat(),
                            gapPx = ctx.gapPx,
                            columns = loBandLevel.columns,
                        ),
                    )
                }

                ZoomOverlayBand.MonthsToYears -> {
                    val visibleMonths = rememberVisibleMonths(allMonths, ctx, loBandLevel.columns)
                    MonthsToYearsMorphSections(
                        months = visibleMonths,
                        years = yearSections,
                        ctx = ctx,
                    )
                }

                ZoomOverlayBand.Years -> {
                    SameGroupingMorphSections(
                        sections = yearSections,
                        slotsOf = { it.slots },
                        headerContent = { MediaYearHeader(it.year) },
                        ctx = ctx,
                        loImagePurpose = loBandLevel.imagePurpose,
                        hiImagePurpose = hiBandLevel.imagePurpose,
                    )
                }
            }
        }
    }
}

@Composable
private fun rememberVisibleMonths(
    allMonths: List<ZoomMonthSection>,
    ctx: MorphOverlayContext,
    maxColumns: Int,
): List<ZoomMonthSection> =
    remember(allMonths, ctx, maxColumns) {
        takeVisibleSections(
            sections = allMonths,
            slotsOf = { it.slots },
            truncate = { month, sliced ->
                ZoomMonthSection(month.monthId, groupSlotsByDay(sliced), sliced)
            },
            viewportWidthPx = ctx.viewportWidthPx,
            viewportHeightPx = ctx.viewportHeightPx,
            horizontalPaddingPx = ctx.horizontalPaddingPx,
            gapPx = ctx.gapPx,
            headerHeightPx = ctx.headerHeightPx,
            maxColumnsInBand = maxColumns,
        )
    }

private fun interpolatedBodyHeight(
    loCount: Int,
    hiCount: Int,
    frame: MediaGridZoomFrame,
    gapPx: Float,
): Float {
    val hLo = gridBodyHeightPx(loCount, frame.loLevel.columns, frame.tileSizePx, gapPx)
    val hHi = gridBodyHeightPx(hiCount, frame.hiLevel.columns, frame.tileSizePx, gapPx)
    return (hLo + (hHi - hLo) * frame.t).coerceAtLeast(0f)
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
    slotsOf: (T) -> List<MediaSlot>,
    headerContent: @Composable (T) -> Unit,
    ctx: MorphOverlayContext,
    loImagePurpose: MediaImagePurpose,
    hiImagePurpose: MediaImagePurpose,
    maxLoSlotsPerSection: Int = Int.MAX_VALUE,
) {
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
                        .clipToMorphBodyHeight(slots.size, slots.size, ctx),
                ) {
                    MorphTileGrid(
                        slots = loSlots,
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
        val placeables = measurables.mapIndexed { index, measurable ->
            measurable.measure(if (index % 2 == 0) headerConstraints else bodyConstraints)
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            val frame = ctx.frameProvider()
            var currentY = 0f
            for (i in sections.indices) {
                if (currentY >= ctx.viewportHeightPx) break
                placeables[i * 2].place(x = 0, y = currentY.roundToInt())
                currentY += ctx.headerHeightPx
                if (currentY < ctx.viewportHeightPx) {
                    placeables[i * 2 + 1].place(x = 0, y = currentY.roundToInt())
                }
                val count = slotsOf(sections[i]).size
                currentY += interpolatedBodyHeight(count, count, frame, ctx.gapPx)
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
            monthStrips.forEach { (month, strips) ->
                SlidingHeaderSlot(
                    ctx = ctx,
                    heightFractionOf = { it.monthHeaderFraction },
                    textAlphaOf = { it.monthTextAlpha },
                ) { modifier -> MediaMonthHeader(month.monthId, modifier = modifier) }

                strips.forEach { strip ->
                    SlidingHeaderSlot(
                        ctx = ctx,
                        heightFractionOf = { it.dayHeaderFraction },
                        textAlphaOf = { it.leavingHeaderAlpha },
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
        monthStrips.forEach { (_, strips) ->
            placeables += measurables[cursor++].measure(headerConstraints)
            repeat(strips.size) {
                placeables += measurables[cursor++].measure(headerConstraints)
                placeables += measurables[cursor++].measure(bodyConstraints)
            }
        }

        layout(constraints.maxWidth, constraints.maxHeight) {
            val frame = ctx.frameProvider()
            val monthHeaderH = ctx.headerHeightPx * frame.monthHeaderFraction
            val dayGapH = ctx.headerHeightPx * frame.dayHeaderFraction
            var currentY = 0f
            var pIdx = 0

            for ((_, strips) in monthStrips) {
                if (currentY >= ctx.viewportHeightPx) break
                val monthHeaderPlaceable = placeables[pIdx++]
                if (monthHeaderH > 0.5f) {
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
                        ctx.gapPx + (ctx.headerHeightPx - ctx.gapPx) * frame.dayHeaderFraction
                    }
                    if (dayGapH > 0.5f) {
                        dayHeaderPlaceable.place(x = 0, y = currentY.roundToInt())
                    }
                    currentY += gapBeforeStrip

                    val strip = strips[stripIndex]
                    if (currentY < ctx.viewportHeightPx) {
                        stripBodyPlaceable.place(x = 0, y = currentY.roundToInt())
                    }
                    currentY += interpolatedBodyHeight(
                        strip.daySlots.size,
                        strip.monthStripSlots.size,
                        frame,
                        ctx.gapPx,
                    )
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
            slotsOf = { it.slots },
            headerContent = { month, modifier -> MediaMonthHeader(month.monthId, modifier) },
            ctx = ctx,
            columnsOf = { it.loLevel.columns },
            layerAlphaOf = { it.alphaLo },
            headerAlphaOf = { it.leavingHeaderAlpha },
        )
        MorphStaticLayer(
            sections = years,
            slotsOf = { it.slots },
            headerContent = { year, modifier -> MediaYearHeader(year.year, modifier) },
            ctx = ctx,
            columnsOf = { it.hiLevel.columns },
            layerAlphaOf = { it.alphaHi },
            headerAlphaOf = { it.yearTextAlpha },
        )
    }
}

@Composable
private fun <T> MorphStaticLayer(
    sections: List<T>,
    slotsOf: (T) -> List<MediaSlot>,
    headerContent: @Composable (T, Modifier) -> Unit,
    ctx: MorphOverlayContext,
    columnsOf: (MediaGridZoomFrame) -> Int,
    layerAlphaOf: (MediaGridZoomFrame) -> Float,
    headerAlphaOf: (MediaGridZoomFrame) -> Float,
) {
    Layout(
        content = {
            sections.forEach { section ->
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
        val placeables = measurables.mapIndexed { index, measurable ->
            measurable.measure(if (index % 2 == 0) headerConstraints else bodyConstraints)
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            val frame = ctx.frameProvider()
            if (layerAlphaOf(frame) <= 0.001f) return@layout
            val cols = columnsOf(frame)
            var currentY = 0f
            for (i in sections.indices) {
                if (currentY >= ctx.viewportHeightPx) break
                placeables[i * 2].place(x = 0, y = currentY.roundToInt())
                currentY += ctx.headerHeightPx
                if (currentY < ctx.viewportHeightPx) {
                    placeables[i * 2 + 1].place(x = 0, y = currentY.roundToInt())
                }
                currentY += gridBodyHeightPx(
                    itemCount = slotsOf(sections[i]).size,
                    columns = cols,
                    tileSizePx = frame.tileSizePx,
                    gapPx = ctx.gapPx,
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
    ctx: MorphOverlayContext,
    columnsOf: (MediaGridZoomFrame) -> Int,
    alphaOf: (MediaGridZoomFrame) -> Float,
    imagePurpose: MediaImagePurpose,
) {
    Layout(
        content = {
            slots.forEach { slot ->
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
        val placeables = measurables.map { it.measure(tileConstraints) }
        layout(constraints.maxWidth, ctx.viewportHeightInt) {
            val frame = ctx.frameProvider()
            val layerAlpha = alphaOf(frame)
            if (layerAlpha <= 0.001f) return@layout
            val columns = columnsOf(frame).coerceAtLeast(1)
            val scale = frame.tileSizePx / ctx.baseTilePx.toFloat()
            val step = frame.tileSizePx + ctx.gapPx
            val maxVisibleY = ctx.viewportHeightInt.toFloat()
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
