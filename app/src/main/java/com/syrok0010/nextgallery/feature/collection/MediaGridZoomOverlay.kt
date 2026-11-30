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

private enum class ZoomOverlayBand {
    Days,
    DaysToMonths,
    Months,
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
 * Limits composed day sections (and truncates an overly large trailing day) to what can actually
 * fit in [viewportHeightPx] at [maxColumnsInBand]. Because fewer columns produce taller rows,
 * filling the viewport at [maxColumnsInBand] guarantees full coverage for every coarser level
 * in the same band while avoiding offscreen composition and image decoding.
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

        lo.grouping == MediaGridGrouping.Months && hi.grouping == MediaGridGrouping.Months ->
            ZoomOverlayBand.Months

        else -> ZoomOverlayBand.DaysToMonths
    }
}

/**
 * Per-section morphing overlay shown only while a pinch gesture or its snap animation is active.
 *
 * Performance architecture:
 * - [MediaGridZoomState.rawZ] is NEVER read in Composition while moving within a band
 *   (`Days`, `DaysToMonths`, or `Months`); it is read only in Placement and Draw phases.
 * - Every tile is measured ONCE at a fixed `baseTilePx` (so Coil never re-resolves sizes or
 *   re-measures during pinch) and resized smoothly via GPU `placeWithLayer` scaling from `(0, 0)`.
 * - Composed sections are bounded to the viewport height for the active band.
 */
@Composable
internal fun MediaGridZoomOverlay(
    windowSlots: List<MediaSlot>,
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

                ZoomOverlayBand.Months -> {
                    val maxMonthsCols = remember(zoomState.levels) {
                        zoomState.levels
                            .filter { it.grouping == MediaGridGrouping.Months }
                            .maxOfOrNull { it.columns } ?: 10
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
                    )
                }

                ZoomOverlayBand.DaysToMonths -> {
                    val boundaryCols = remember(zoomState.levels) {
                        val boundaryIdx = zoomState.levels
                            .zipWithNext()
                            .indexOfFirst { (a, b) -> a.grouping != b.grouping }
                        if (boundaryIdx >= 0) {
                            zoomState.levels[boundaryIdx].columns to
                                zoomState.levels[boundaryIdx + 1].columns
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
                        baseTilePx = baseTilePx,
                        gapPx = gapPx,
                        headerHeightPx = headerHeightPx,
                        viewportHeightPx = viewportHeightPx,
                        frameProvider = frameProvider,
                        requestFactory = requestFactory,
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
) {
    val headerHeightInt = headerHeightPx.roundToInt().coerceAtLeast(1)
    val viewportHeightInt = viewportHeightPx.roundToInt().coerceAtLeast(1)

    Layout(
        content = {
            sections.forEach { section ->
                val slots = slotsOf(section)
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
                    )
                    MorphTileGrid(
                        slots = slots,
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

@Composable
private fun DaysToMonthsMorphSections(
    months: List<ZoomMonthSection>,
    baseTilePx: Int,
    gapPx: Float,
    headerHeightPx: Float,
    viewportHeightPx: Float,
    frameProvider: () -> MediaGridZoomFrame,
    requestFactory: MediaImageRequestFactory,
) {
    val headerHeightInt = headerHeightPx.roundToInt().coerceAtLeast(1)
    val viewportHeightInt = viewportHeightPx.roundToInt().coerceAtLeast(1)
    val surfaceColor = MaterialTheme.colorScheme.surface

    Layout(
        content = {
            months.forEach { month ->
                // Month header slot opens smoothly; text fades in once the empty slot is open.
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

                // Month body: merges split days into one continuous 6-col month block.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawWithContent {
                            val frame = frameProvider()
                            val totalBodyHeight = computeDaysToMonthsBodyHeightPx(
                                month = month,
                                frame = frame,
                                gapPx = gapPx,
                                headerHeightPx = headerHeightPx,
                            )
                            if (totalBodyHeight > 0f) {
                                clipRect(0f, 0f, size.width, totalBodyHeight) {
                                    this@drawWithContent.drawContent()
                                }
                            }
                        },
                ) {
                    MorphTileGrid(
                        slots = month.slots,
                        baseTilePx = baseTilePx,
                        gapPx = gapPx,
                        viewportHeightInt = viewportHeightInt,
                        columnsOf = { it.hiLevel.columns },
                        alphaOf = { it.monthMergeFraction },
                        frameProvider = frameProvider,
                        requestFactory = requestFactory,
                    )

                    SplitDaysLayer(
                        days = month.days,
                        baseTilePx = baseTilePx,
                        gapPx = gapPx,
                        headerHeightPx = headerHeightPx,
                        viewportHeightPx = viewportHeightPx,
                        surfaceColor = surfaceColor,
                        frameProvider = frameProvider,
                        requestFactory = requestFactory,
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
            val monthHeaderH = headerHeightPx * frame.monthHeaderFraction
            var currentY = 0f
            for (i in months.indices) {
                if (currentY >= viewportHeightPx) break
                val headerPlaceable = placeables[i * 2]
                val bodyPlaceable = placeables[i * 2 + 1]
                if (monthHeaderH > 0.5f) {
                    headerPlaceable.place(x = 0, y = currentY.roundToInt())
                }
                currentY += monthHeaderH
                if (currentY < viewportHeightPx) {
                    bodyPlaceable.place(x = 0, y = currentY.roundToInt())
                }
                currentY += computeDaysToMonthsBodyHeightPx(
                    month = months[i],
                    frame = frame,
                    gapPx = gapPx,
                    headerHeightPx = headerHeightPx,
                )
            }
        }
    }
}

@Composable
private fun SplitDaysLayer(
    days: List<ZoomDaySection>,
    baseTilePx: Int,
    gapPx: Float,
    headerHeightPx: Float,
    viewportHeightPx: Float,
    surfaceColor: androidx.compose.ui.graphics.Color,
    frameProvider: () -> MediaGridZoomFrame,
    requestFactory: MediaImageRequestFactory,
) {
    val headerHeightInt = headerHeightPx.roundToInt().coerceAtLeast(1)
    val viewportHeightInt = viewportHeightPx.roundToInt().coerceAtLeast(1)

    Layout(
        content = {
            days.forEach { day ->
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
                        dayId = day.dayId,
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
                            val dhLo = gridBodyHeightPx(
                                day.slots.size,
                                frame.loLevel.columns,
                                frame.tileSizePx,
                                gapPx,
                            )
                            val dhHi = gridBodyHeightPx(
                                day.slots.size,
                                frame.hiLevel.columns,
                                frame.tileSizePx,
                                gapPx,
                            )
                            val dh = (dhLo + (dhHi - dhLo) * frame.t).coerceAtLeast(0f)
                            if (dh > 0f) {
                                clipRect(0f, 0f, size.width, dh) {
                                    this@drawWithContent.drawContent()
                                }
                            }
                        },
                ) {
                    MorphTileGrid(
                        slots = day.slots,
                        baseTilePx = baseTilePx,
                        gapPx = gapPx,
                        viewportHeightInt = viewportHeightInt,
                        columnsOf = { it.hiLevel.columns },
                        alphaOf = { it.alphaHi },
                        frameProvider = frameProvider,
                        requestFactory = requestFactory,
                    )
                    MorphTileGrid(
                        slots = day.slots,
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
        },
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = 1f - frameProvider().monthMergeFraction
            }.background(surfaceColor),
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
            if (1f - frame.monthMergeFraction <= 0.001f) return@layout
            val dayGapH = headerHeightPx * frame.dayHeaderFraction
            var currentY = 0f
            for (i in days.indices) {
                if (currentY >= viewportHeightPx) break
                val headerPlaceable = placeables[i * 2]
                val bodyPlaceable = placeables[i * 2 + 1]
                if (dayGapH > 0.5f) {
                    headerPlaceable.place(x = 0, y = currentY.roundToInt())
                }
                currentY += dayGapH
                if (currentY < viewportHeightPx) {
                    bodyPlaceable.place(x = 0, y = currentY.roundToInt())
                }
                val count = days[i].slots.size
                val dhLo = gridBodyHeightPx(count, frame.loLevel.columns, frame.tileSizePx, gapPx)
                val dhHi = gridBodyHeightPx(count, frame.hiLevel.columns, frame.tileSizePx, gapPx)
                currentY += (dhLo + (dhHi - dhLo) * frame.t).coerceAtLeast(0f)
            }
        }
    }
}

private fun computeDaysToMonthsBodyHeightPx(
    month: ZoomMonthSection,
    frame: MediaGridZoomFrame,
    gapPx: Float,
    headerHeightPx: Float,
): Float {
    val dayGapHeightPx = headerHeightPx * frame.dayHeaderFraction
    var splitHeightPx = 0f
    for (day in month.days) {
        val dhLo = gridBodyHeightPx(day.slots.size, frame.loLevel.columns, frame.tileSizePx, gapPx)
        val dhHi = gridBodyHeightPx(day.slots.size, frame.hiLevel.columns, frame.tileSizePx, gapPx)
        splitHeightPx += dayGapHeightPx + dhLo + (dhHi - dhLo) * frame.t
    }
    val continuousMonthsHeightPx = gridBodyHeightPx(
        itemCount = month.slots.size,
        columns = frame.hiLevel.columns,
        tileSizePx = frame.tileSizePx,
        gapPx = gapPx,
    )
    return (splitHeightPx + (continuousMonthsHeightPx - splitHeightPx) * frame.monthMergeFraction)
        .coerceAtLeast(0f)
}

/**
 * Custom zero-recomposition, zero-remeasure grid layout.
 *
 * Every tile is measured ONCE at [baseTilePx] and positioned + GPU-scaled from top-left `(0, 0)`
 * in the placement phase using [frameProvider]. Because tiles in a single grid layer never
 * overlap, per-tile alpha avoids allocating any offscreen compositing FBO.
 */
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
) {
    Layout(
        content = {
            slots.forEach { slot ->
                MorphTile(slot = slot, requestFactory = requestFactory)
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
private fun MorphTile(slot: MediaSlot, requestFactory: MediaImageRequestFactory) {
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
            purpose = MediaImagePurpose.TimelineThumbnail,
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
private const val ZoomWindowMaxSlots = 180
