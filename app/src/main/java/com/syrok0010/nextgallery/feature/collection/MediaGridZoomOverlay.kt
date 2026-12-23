package com.syrok0010.nextgallery.feature.collection

import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.lerp
import com.syrok0010.nextgallery.feature.images.MediaAssetImage
import com.syrok0010.nextgallery.feature.images.MediaImagePurpose
import com.syrok0010.nextgallery.feature.images.MediaImageRequestFactory
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import org.koin.compose.koinInject

internal data class ZoomTransitionHeader(
    val item: MediaGridItem,
    val fromY: Float?,
    val toY: Float?,
)

internal data class ZoomTransitionCell(
    val fromSlot: MediaSlot?,
    val toSlot: MediaSlot?,
    val fromX: Float,
    val fromY: Float,
    val toX: Float,
    val toY: Float,
) {
    val hasSameMedia: Boolean
        get() {
            val fromId = fromSlot?.mediaItem?.mediaId ?: return false
            return fromId == toSlot?.mediaItem?.mediaId
        }
}

internal data class ZoomTransitionPlan(
    val fromLevel: MediaGridZoomLevel,
    val toLevel: MediaGridZoomLevel,
    val fromTileSizePx: Float,
    val toTileSizePx: Float,
    val cells: List<ZoomTransitionCell>,
    val headers: List<ZoomTransitionHeader>,
)

internal data class ZoomViewport(
    val widthPx: Float,
    val heightPx: Float,
    val horizontalPaddingPx: Float,
    val gapPx: Float,
    val headerHeightPx: Float,
)

internal data class ZoomTransitionInput(
    val slots: List<MediaSlot>,
    val fromLevel: MediaGridZoomLevel,
    val toLevel: MediaGridZoomLevel,
    val anchor: MediaGridZoomAnchor,
    val viewport: ZoomViewport,
    val groupingPolicy: MediaGridGroupingPolicy,
)

private class LevelSnapshot(
    val columns: Int,
    val tileSizePx: Float,
    val stepPx: Float,
    val rows: Map<Int, Pair<Float, List<MediaSlot>>>,
    val minRelRow: Int,
    val maxRelRow: Int,
    val headers: List<Pair<MediaGridItem, Float>>,
) {
    fun rowY(relRow: Int): Float {
        rows[relRow]?.let { return it.first }
        return if (relRow < minRelRow) {
            rows.getValue(minRelRow).first - (minRelRow - relRow) * stepPx
        } else {
            rows.getValue(maxRelRow).first + (relRow - maxRelRow) * stepPx
        }
    }

    fun slotAt(relRow: Int, localCol: Int): MediaSlot? {
        if (localCol < 0 || localCol >= columns) return null
        return rows[relRow]?.second?.getOrNull(localCol)
    }
}

private fun tileWidthForColumns(
    viewportWidthPx: Float,
    columns: Int,
    horizontalPaddingPx: Float,
    gapPx: Float,
): Float =
    (viewportWidthPx - horizontalPaddingPx * 2f - gapPx * (columns - 1)).coerceAtLeast(1f) / columns

/**
 * Resolves the active adjacent level segment `[segment, segment + 1]` with boundary hysteresis so
 * snapping onto an integer level never swaps the composed plan right before handoff.
 */
@VisibleForTesting
internal fun resolveZoomSegment(
    rawZ: Float,
    previousSegment: Int?,
    preferLowerAtBoundary: Boolean = false,
): Int {
    val lastSegment = MediaGridZoomLevel.entries.lastIndex - 1
    if (previousSegment != null) {
        val minAllowed = if (previousSegment == 0) {
            Float.NEGATIVE_INFINITY
        } else {
            previousSegment.toFloat() - SegmentBoundaryEpsilon
        }
        val maxAllowed = if (previousSegment == lastSegment) {
            Float.POSITIVE_INFINITY
        } else {
            (previousSegment + 1).toFloat() + SegmentBoundaryEpsilon
        }
        if (rawZ in minAllowed..maxAllowed) return previousSegment
    }

    val maxZ = MediaGridZoomLevel.entries.lastIndex.toFloat()
    val effectiveZ = if (preferLowerAtBoundary && rawZ > 0f && rawZ <= maxZ) {
        (rawZ - SegmentBoundaryEpsilon * 2f).coerceAtLeast(0f)
    } else {
        rawZ
    }
    return floor(effectiveZ.coerceIn(0f, maxZ)).toInt().coerceIn(0, lastSegment)
}

@VisibleForTesting
internal fun zoomTileSizePx(
    rawZ: Float,
    segment: Int,
    fromTileSizePx: Float,
    toTileSizePx: Float,
): Float {
    val maxZ = MediaGridZoomLevel.entries.lastIndex.toFloat()
    val t = (rawZ - segment.toFloat()).coerceIn(0f, 1f)
    var tileSize = lerp(fromTileSizePx, toTileSizePx, t)
    if (rawZ < 0f) {
        tileSize *= 1f + min(0.14f, -rawZ * 0.45f)
    } else if (rawZ > maxZ) {
        tileSize *= 1f - min(0.10f, (rawZ - maxZ) * 0.35f)
    }
    return tileSize
}

/**
 * Builds the cell-matrix transition plan between [fromLevel] and [toLevel]:
 * - Both levels anchor the focal row at `relRow = 0` (`anchor.viewportTopPx`), counting data rows
 *   independent of headers so `Days <-> Months` gaps collapse/expand via `lerp(fromY, toY, t)`.
 * - Off-screen rows and columns are extrapolated so denser grids slide in cleanly from all edges.
 */
@VisibleForTesting
internal fun buildZoomTransitionPlan(input: ZoomTransitionInput): ZoomTransitionPlan {
    val slots = input.slots
    val fromLevel = input.fromLevel
    val toLevel = input.toLevel
    val anchor = input.anchor
    val viewport = input.viewport
    val fromGrouping = input.groupingPolicy.groupingFor(fromLevel)
    val toGrouping = input.groupingPolicy.groupingFor(toLevel)
    if (slots.isEmpty() || viewport.widthPx <= 0f || viewport.heightPx <= 0f) {
        return ZoomTransitionPlan(fromLevel, toLevel, 1f, 1f, emptyList(), emptyList())
    }

    val fromSnap = buildLevelSnapshot(
        slots,
        fromLevel,
        anchor,
        viewport.widthPx,
        viewport.heightPx,
        viewport.horizontalPaddingPx,
        viewport.gapPx,
        viewport.headerHeightPx,
        fromGrouping,
    )
    val toSnap = buildLevelSnapshot(
        slots,
        toLevel,
        anchor,
        viewport.widthPx,
        viewport.heightPx,
        viewport.horizontalPaddingPx,
        viewport.gapPx,
        viewport.headerHeightPx,
        toGrouping,
    )

    val maxCols = maxOf(fromLevel.columns, toLevel.columns)
    val fromStartOffset = (maxCols - fromLevel.columns) / 2
    val toStartOffset = (maxCols - toLevel.columns) / 2

    val minRelRow = minOf(fromSnap.minRelRow, toSnap.minRelRow)
    val maxRelRow = maxOf(fromSnap.maxRelRow, toSnap.maxRelRow)

    val cells = ArrayList<ZoomTransitionCell>((maxRelRow - minRelRow + 1) * maxCols)
    for (relRow in minRelRow..maxRelRow) {
        val fromY = fromSnap.rowY(relRow)
        val toY = toSnap.rowY(relRow)
        for (col in 0 until maxCols) {
            val localFromCol = col - fromStartOffset
            val localToCol = col - toStartOffset
            val fromSlot = fromSnap.slotAt(relRow, localFromCol)
            val toSlot = toSnap.slotAt(relRow, localToCol)
            if (fromSlot == null && toSlot == null) continue
            cells += ZoomTransitionCell(
                fromSlot = fromSlot,
                toSlot = toSlot,
                fromX = localFromCol * fromSnap.stepPx,
                fromY = fromY,
                toX = localToCol * toSnap.stepPx,
                toY = toY,
            )
        }
    }

    val headers = buildTransitionHeaders(
        sameGrouping = fromGrouping == toGrouping,
        fromHeaders = fromSnap.headers,
        toHeaders = toSnap.headers,
    )

    return ZoomTransitionPlan(
        fromLevel = fromLevel,
        toLevel = toLevel,
        fromTileSizePx = fromSnap.tileSizePx,
        toTileSizePx = toSnap.tileSizePx,
        cells = cells,
        headers = headers,
    )
}

private fun buildTransitionHeaders(
    sameGrouping: Boolean,
    fromHeaders: List<Pair<MediaGridItem, Float>>,
    toHeaders: List<Pair<MediaGridItem, Float>>,
): List<ZoomTransitionHeader> {
    if (!sameGrouping) {
        return buildList(fromHeaders.size + toHeaders.size) {
            fromHeaders.forEach { (item, y) ->
                add(
                    ZoomTransitionHeader(item, fromY = y, toY = null),
                )
            }
            toHeaders.forEach { (item, y) ->
                add(
                    ZoomTransitionHeader(item, fromY = null, toY = y),
                )
            }
        }
    }

    val toByKey = toHeaders.associate { (item, y) -> item.key to y }
    val seen = HashSet<String>(fromHeaders.size + toHeaders.size)
    return buildList(fromHeaders.size + toHeaders.size) {
        fromHeaders.forEach { (item, fromY) ->
            seen += item.key
            add(ZoomTransitionHeader(item, fromY = fromY, toY = toByKey[item.key]))
        }
        toHeaders.forEach { (item, toY) ->
            if (item.key !in seen) {
                add(ZoomTransitionHeader(item, fromY = null, toY = toY))
            }
        }
    }
}

private fun buildLevelSnapshot(
    slots: List<MediaSlot>,
    level: MediaGridZoomLevel,
    anchor: MediaGridZoomAnchor,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    horizontalPaddingPx: Float,
    gapPx: Float,
    headerHeightPx: Float,
    grouping: MediaGridGrouping,
): LevelSnapshot {
    val cols = level.columns
    val tileSize = tileWidthForColumns(viewportWidthPx, cols, horizontalPaddingPx, gapPx)
    val step = tileSize + gapPx
    val clampedAnchor = anchor.slotIndex.coerceIn(0, slots.lastIndex)
    val (anchorSecStart, anchorSecEnd) = sectionBoundsContaining(
        slots,
        clampedAnchor,
        grouping,
    )
    val anchorRowInSec = (clampedAnchor - anchorSecStart) / cols

    val rows = LinkedHashMap<Int, Pair<Float, List<MediaSlot>>>()
    val headers = ArrayList<Pair<MediaGridItem, Float>>()
    var timelineTopHeaderY: Float? = null

    fun rowSlice(secStart: Int, secEnd: Int, rowInSec: Int): List<MediaSlot> {
        val from = secStart + rowInSec * cols
        return slots.subList(from, min(secEnd, from + cols))
    }

    val anchorY = anchor.viewportTopPx.toFloat()
    rows[0] = anchorY to rowSlice(anchorSecStart, anchorSecEnd, anchorRowInSec)

    // Walk UP from relRow = 0 until above viewport (or start of timeline).
    var upSecStart = anchorSecStart
    var upSecEnd = anchorSecEnd
    var upRowInSec = anchorRowInSec
    var upY = anchorY
    var minRelRow = 0
    while (true) {
        if (upRowInSec > 0) {
            upRowInSec--
            upY -= step
            minRelRow--
            rows[minRelRow] = upY to rowSlice(upSecStart, upSecEnd, upRowInSec)
            if (upY + tileSize <= 0f && !(upSecStart == 0 && upRowInSec == 0)) break
        } else {
            val hasHeader = grouping != MediaGridGrouping.None
            val headerY = upY - if (hasHeader) headerHeightPx else 0f
            if (hasHeader) headers += headerItemFor(slots[upSecStart], grouping) to headerY
            if (upSecStart == 0) {
                if (hasHeader) timelineTopHeaderY = headerY
                break
            }
            if (hasHeader && headerY <= 0f) break
            val (prevStart, prevEnd) = sectionBoundsContaining(
                slots,
                upSecStart - 1,
                grouping,
            )
            upSecStart = prevStart
            upSecEnd = prevEnd
            upRowInSec = (prevEnd - prevStart + cols - 1) / cols - 1
            upY = if (hasHeader) headerY - step else upY - step
            minRelRow--
            rows[minRelRow] = upY to rowSlice(upSecStart, upSecEnd, upRowInSec)
            if (upY + tileSize <= 0f && !(upSecStart == 0 && upRowInSec == 0)) break
        }
    }

    // Walk DOWN from relRow = 0 until past viewport (accounting for any top-of-timeline shift).
    val topShift = timelineTopHeaderY?.takeIf { it > 0f } ?: 0f
    var downSecStart = anchorSecStart
    var downSecEnd = anchorSecEnd
    var downRowInSec = anchorRowInSec
    var downY = anchorY
    var maxRelRow = 0
    while (downY + tileSize < viewportHeightPx + topShift) {
        val secRows = (downSecEnd - downSecStart + cols - 1) / cols
        if (downRowInSec + 1 < secRows) {
            downRowInSec++
            downY += step
            maxRelRow++
            rows[maxRelRow] = downY to rowSlice(downSecStart, downSecEnd, downRowInSec)
        } else {
            if (downSecEnd >= slots.size) break
            val hasHeader = grouping != MediaGridGrouping.None
            val headerY = downY + step
            val (nextStart, nextEnd) = sectionBoundsContaining(
                slots,
                downSecEnd,
                grouping,
            )
            if (hasHeader) headers += headerItemFor(slots[nextStart], grouping) to headerY
            if (hasHeader && headerY >= viewportHeightPx + topShift) break
            downSecStart = nextStart
            downSecEnd = nextEnd
            downRowInSec = 0
            downY = if (hasHeader) headerY + headerHeightPx else headerY
            maxRelRow++
            rows[maxRelRow] = downY to rowSlice(downSecStart, downSecEnd, downRowInSec)
        }
    }

    if (topShift > 0f) {
        val shiftedRows = LinkedHashMap<Int, Pair<Float, List<MediaSlot>>>(rows.size)
        for ((rel, entry) in rows) {
            shiftedRows[rel] = (entry.first - topShift) to entry.second
        }
        return LevelSnapshot(
            columns = cols,
            tileSizePx = tileSize,
            stepPx = step,
            rows = shiftedRows,
            minRelRow = minRelRow,
            maxRelRow = maxRelRow,
            headers = headers.map { (item, y) -> item to (y - topShift) },
        )
    }

    return LevelSnapshot(cols, tileSize, step, rows, minRelRow, maxRelRow, headers)
}

private fun sectionBoundsContaining(
    slots: List<MediaSlot>,
    index: Int,
    grouping: MediaGridGrouping,
): Pair<Int, Int> {
    if (grouping == MediaGridGrouping.None) return 0 to slots.size
    val key = headerItemFor(slots[index], grouping).key
    var start = index
    while (start > 0 && headerItemFor(slots[start - 1], grouping).key == key) start--
    var end = index + 1
    while (end < slots.size && headerItemFor(slots[end], grouping).key == key) end++
    return start to end
}

private fun headerItemFor(slot: MediaSlot, grouping: MediaGridGrouping): MediaGridItem =
    when (grouping) {
        MediaGridGrouping.None -> error("An ungrouped grid has no section headers")
        MediaGridGrouping.Days -> MediaGridItem.DayHeader(slot.dayId)
        MediaGridGrouping.Months -> MediaGridItem.MonthHeader(dayIdToYearMonth(slot.dayId))
    }

/**
 * Pinch-to-zoom transition overlay mounted only while [zoomState] has an active gesture.
 * Reads [MediaGridZoomState.rawZ] only in Placement so moving within a level pair triggers
 * zero recompositions and zero tile re-measurements.
 */
@Composable
internal fun MediaGridZoomOverlay(
    zoomState: MediaGridZoomState,
    requestFactory: MediaImageRequestFactory = koinInject(),
) {
    val slots = zoomState.slots
    if (!zoomState.isGestureActive || slots.isEmpty()) return

    val activeSegment by remember(zoomState) {
        var previousSegment: Int? = null
        var previousRawZ: Float? = null
        derivedStateOf {
            val rawZ = zoomState.rawZ
            val preferLower = previousRawZ?.let { rawZ < it } ?: false
            val next = resolveZoomSegment(
                rawZ = rawZ,
                previousSegment = previousSegment,
                preferLowerAtBoundary = preferLower,
            )
            previousSegment = next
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

        val levels = MediaGridZoomLevel.entries
        val fromLevel = levels[activeSegment]
        val toLevel = levels[activeSegment + 1]
        val input = ZoomTransitionInput(
            slots = slots,
            fromLevel = fromLevel,
            toLevel = toLevel,
            anchor = anchor,
            viewport = ZoomViewport(
                widthPx = viewportWidthPx,
                heightPx = viewportHeightPx,
                horizontalPaddingPx = horizontalPaddingPx,
                gapPx = gapPx,
                headerHeightPx = headerHeightPx,
            ),
            groupingPolicy = zoomState.groupingPolicy,
        )

        val plan = remember(
            input,
        ) {
            buildZoomTransitionPlan(input)
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = MediaGridMetrics.HorizontalPadding),
        ) {
            ZoomTransitionView(
                plan = plan,
                headerHeightPx = headerHeightPx,
                segment = activeSegment,
                rawZProvider = { zoomState.rawZ },
                requestFactory = requestFactory,
            )
        }
    }
}

@Composable
private fun ZoomTransitionView(
    plan: ZoomTransitionPlan,
    headerHeightPx: Float,
    segment: Int,
    rawZProvider: () -> Float,
    requestFactory: MediaImageRequestFactory,
) {
    val baseTilePx = maxOf(plan.fromTileSizePx, plan.toTileSizePx).roundToInt().coerceAtLeast(1)
    val headerHeightInt = headerHeightPx.roundToInt().coerceAtLeast(1)

    Layout(
        content = {
            plan.cells.fastForEach { cell ->
                if (cell.hasSameMedia) {
                    ZoomTile(
                        requireNotNull(cell.fromSlot),
                        plan.fromLevel.imagePurpose,
                        requestFactory,
                    )
                } else {
                    cell.fromSlot?.let { ZoomTile(it, plan.fromLevel.imagePurpose, requestFactory) }
                    cell.toSlot?.let { ZoomTile(it, plan.toLevel.imagePurpose, requestFactory) }
                }
            }
            plan.headers.fastForEach { header ->
                when (val item = header.item) {
                    is MediaGridItem.DayHeader -> MediaDayHeader(item.dayId)
                    is MediaGridItem.MonthHeader -> MediaMonthHeader(item.month)
                    is MediaGridItem.Slot -> Unit
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val tileConstraints = Constraints.fixed(baseTilePx, baseTilePx)
        val headerConstraints = Constraints.fixed(constraints.maxWidth, headerHeightInt)

        val tileCount = measurables.size - plan.headers.size
        val placeables = ArrayList<Placeable>(measurables.size)
        for (i in 0 until tileCount) {
            placeables += measurables[i].measure(tileConstraints)
        }
        for (i in tileCount until measurables.size) {
            placeables += measurables[i].measure(headerConstraints)
        }

        layout(constraints.maxWidth, constraints.maxHeight) {
            val rawZ = rawZProvider()
            val t = (rawZ - segment.toFloat()).coerceIn(0f, 1f)
            val tileSize = zoomTileSizePx(rawZ, segment, plan.fromTileSizePx, plan.toTileSizePx)
            val scale = tileSize / baseTilePx.toFloat()
            val alphaFrom = 1f - t
            val alphaTo = t
            val fadeOutAlpha = (1f - t / HeaderFadeWindow).coerceIn(0f, 1f)
            val fadeInAlpha = ((t - (1f - HeaderFadeWindow)) / HeaderFadeWindow).coerceIn(0f, 1f)
            val viewportW = constraints.maxWidth.toFloat()
            val viewportH = constraints.maxHeight.toFloat()

            var pIdx = 0
            for (i in plan.cells.indices) {
                val cell = plan.cells[i]
                val x = lerp(cell.fromX, cell.toX, t)
                val y = lerp(cell.fromY, cell.toY, t)
                val visible = x + tileSize > 0f &&
                    x < viewportW &&
                    y + tileSize > 0f &&
                    y < viewportH

                if (cell.hasSameMedia) {
                    val placeable = placeables[pIdx++]
                    if (visible) {
                        placeable.placeWithLayer(x = x.roundToInt(), y = y.roundToInt()) {
                            transformOrigin = TransformOrigin(0f, 0f)
                            scaleX = scale
                            scaleY = scale
                        }
                    }
                } else {
                    if (cell.fromSlot != null) {
                        val placeable = placeables[pIdx++]
                        if (visible && alphaFrom > 0.001f) {
                            placeable.placeWithLayer(x = x.roundToInt(), y = y.roundToInt()) {
                                transformOrigin = TransformOrigin(0f, 0f)
                                scaleX = scale
                                scaleY = scale
                                alpha = alphaFrom
                            }
                        }
                    }
                    if (cell.toSlot != null) {
                        val placeable = placeables[pIdx++]
                        if (visible && alphaTo > 0.001f) {
                            placeable.placeWithLayer(x = x.roundToInt(), y = y.roundToInt()) {
                                transformOrigin = TransformOrigin(0f, 0f)
                                scaleX = scale
                                scaleY = scale
                                alpha = alphaTo
                            }
                        }
                    }
                }
            }

            for (i in plan.headers.indices) {
                val header = plan.headers[i]
                val placeable = placeables[pIdx++]
                val fromY = header.fromY
                val toY = header.toY
                val headerAlpha: Float
                val y: Float
                when {
                    fromY != null && toY != null -> {
                        headerAlpha = 1f
                        y = lerp(fromY, toY, t)
                    }

                    fromY != null -> {
                        headerAlpha = fadeOutAlpha
                        y = fromY
                    }

                    toY != null -> {
                        headerAlpha = fadeInAlpha
                        y = toY
                    }

                    else -> continue
                }
                if (headerAlpha <= 0.001f) continue
                if (y + headerHeightPx > 0f && y < viewportH) {
                    placeable.placeWithLayer(x = 0, y = y.roundToInt()) {
                        alpha = headerAlpha
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomTile(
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

private const val SegmentBoundaryEpsilon = 0.001f
private const val HeaderFadeWindow = 0.15f
