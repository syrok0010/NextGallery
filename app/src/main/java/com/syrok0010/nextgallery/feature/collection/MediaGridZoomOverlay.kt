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
import java.time.YearMonth
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import org.koin.compose.koinInject

internal sealed interface MorphHeaderKey {
    data class Day(val dayId: Int) : MorphHeaderKey
    data class Month(val month: YearMonth) : MorphHeaderKey
}

internal enum class MorphHeaderMode {
    Slide,
    FadeOut,
    FadeIn,
}

internal data class MorphHeader(
    val key: MorphHeaderKey,
    val fromY: Float,
    val toY: Float,
    val mode: MorphHeaderMode,
)

internal data class MorphCell(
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

internal data class MorphPlan(
    val fromLevel: MediaGridZoomLevel,
    val toLevel: MediaGridZoomLevel,
    val fromTileSizePx: Float,
    val toTileSizePx: Float,
    val cells: List<MorphCell>,
    val headers: List<MorphHeader>,
)

internal data class MorphFrame(
    val t: Float,
    val tileSizePx: Float,
    val alphaFrom: Float,
    val alphaTo: Float,
    val headerFadeOutAlpha: Float,
    val headerFadeInAlpha: Float,
)

private data class GridRowSnapshot(val relRow: Int, val topYPx: Float, val slots: List<MediaSlot>)

private data class GridHeaderSnapshot(val key: MorphHeaderKey, val topYPx: Float)

private data class GridLevelSnapshot(
    val columns: Int,
    val tileSizePx: Float,
    val stepPx: Float,
    val rows: Map<Int, GridRowSnapshot>,
    val minRelRow: Int,
    val maxRelRow: Int,
    val headers: List<GridHeaderSnapshot>,
) {
    fun rowY(relRow: Int): Float {
        rows[relRow]?.let { return it.topYPx }
        return if (relRow < minRelRow) {
            val firstY = rows.getValue(minRelRow).topYPx
            firstY - (minRelRow - relRow) * stepPx
        } else {
            val lastY = rows.getValue(maxRelRow).topYPx
            lastY + (relRow - maxRelRow) * stepPx
        }
    }

    fun slotAt(relRow: Int, localCol: Int): MediaSlot? {
        if (localCol < 0 || localCol >= columns) return null
        return rows[relRow]?.slots?.getOrNull(localCol)
    }
}

@VisibleForTesting
internal fun tileWidthForColumns(
    viewportWidthPx: Float,
    columns: Int,
    horizontalPaddingPx: Float,
    gapPx: Float,
): Float {
    val usable = (viewportWidthPx - horizontalPaddingPx * 2f - gapPx * (columns - 1))
        .coerceAtLeast(1f)
    return usable / columns
}

/**
 * Resolves the active adjacent level segment `[segment, segment + 1]` with boundary hysteresis so
 * snapping onto an integer level never swaps the composed morph plan right before handoff.
 */
@VisibleForTesting
internal fun resolveMorphSegment(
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
        if (rawZ in minAllowed..maxAllowed) {
            return previousSegment
        }
    }

    val maxZ = MediaGridZoomLevel.entries.lastIndex.toFloat()
    val effectiveZ = if (preferLowerAtBoundary && rawZ > 0f && rawZ <= maxZ) {
        (rawZ - SegmentBoundaryEpsilon * 2f).coerceAtLeast(0f)
    } else {
        rawZ
    }
    val clampedZ = effectiveZ.coerceIn(0f, maxZ)
    return floor(clampedZ).toInt().coerceIn(0, lastSegment)
}

@VisibleForTesting
internal fun computeMorphFrame(
    rawZ: Float,
    segment: Int,
    fromTileSizePx: Float,
    toTileSizePx: Float,
): MorphFrame {
    val maxZ = MediaGridZoomLevel.entries.lastIndex.toFloat()
    val t = (rawZ - segment.toFloat()).coerceIn(0f, 1f)
    var tileSize = lerp(fromTileSizePx, toTileSizePx, t)

    // Soft rubber-band resistance past the outermost discrete levels.
    if (rawZ < 0f) {
        tileSize *= 1f + min(0.14f, -rawZ * 0.45f)
    } else if (rawZ > maxZ) {
        tileSize *= 1f - min(0.10f, (rawZ - maxZ) * 0.35f)
    }

    return MorphFrame(
        t = t,
        tileSizePx = tileSize,
        alphaFrom = 1f - t,
        alphaTo = t,
        headerFadeOutAlpha = (1f - t / HeaderFadeWindow).coerceIn(0f, 1f),
        headerFadeInAlpha = ((t - (1f - HeaderFadeWindow)) / HeaderFadeWindow).coerceIn(0f, 1f),
    )
}

/**
 * Builds the unified cell-matrix morph plan between [fromLevel] and [toLevel] (Samsung Gallery V3
 * model):
 * - Both levels anchor the focal row at `relRow = 0` (`anchor.viewportTopPx`), counting data rows
 *   independent of headers so `Days <-> Months` gaps automatically collapse/expand via `lerp(fromY, toY, t)`.
 * - Horizontal columns align around `anchor.focalXFraction`, with off-screen rows and columns
 *   extrapolated so denser grids slide cleanly in from all four edges with 100% cell alignment.
 */
@VisibleForTesting
internal fun buildMorphPlan(
    slots: List<MediaSlot>,
    fromLevel: MediaGridZoomLevel,
    toLevel: MediaGridZoomLevel,
    anchor: MediaGridZoomAnchor,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    horizontalPaddingPx: Float,
    gapPx: Float,
    headerHeightPx: Float,
): MorphPlan {
    if (slots.isEmpty() || viewportWidthPx <= 0f || viewportHeightPx <= 0f) {
        return MorphPlan(
            fromLevel = fromLevel,
            toLevel = toLevel,
            fromTileSizePx = 1f,
            toTileSizePx = 1f,
            cells = emptyList(),
            headers = emptyList(),
        )
    }

    val fromSnap = buildGridLevelSnapshot(
        slots = slots,
        level = fromLevel,
        anchor = anchor,
        viewportWidthPx = viewportWidthPx,
        viewportHeightPx = viewportHeightPx,
        horizontalPaddingPx = horizontalPaddingPx,
        gapPx = gapPx,
        headerHeightPx = headerHeightPx,
    )
    val toSnap = buildGridLevelSnapshot(
        slots = slots,
        level = toLevel,
        anchor = anchor,
        viewportWidthPx = viewportWidthPx,
        viewportHeightPx = viewportHeightPx,
        horizontalPaddingPx = horizontalPaddingPx,
        gapPx = gapPx,
        headerHeightPx = headerHeightPx,
    )

    val maxCols = maxOf(fromLevel.columns, toLevel.columns)
    val fingerCol = (anchor.focalXFraction * maxCols).toInt().coerceIn(0, maxCols - 1)
    val fromStartOffset = (fingerCol - fromLevel.columns / 2)
        .coerceIn(0, maxCols - fromLevel.columns)
    val toStartOffset = (fingerCol - toLevel.columns / 2)
        .coerceIn(0, maxCols - toLevel.columns)

    val minRelRow = minOf(fromSnap.minRelRow, toSnap.minRelRow)
    val maxRelRow = maxOf(fromSnap.maxRelRow, toSnap.maxRelRow)

    val cells = ArrayList<MorphCell>((maxRelRow - minRelRow + 1) * maxCols)
    for (relRow in minRelRow..maxRelRow) {
        val fromY = fromSnap.rowY(relRow)
        val toY = toSnap.rowY(relRow)
        for (col in 0 until maxCols) {
            val localFromCol = col - fromStartOffset
            val localToCol = col - toStartOffset
            val fromSlot = fromSnap.slotAt(relRow, localFromCol)
            val toSlot = toSnap.slotAt(relRow, localToCol)
            if (fromSlot == null && toSlot == null) continue
            cells += MorphCell(
                fromSlot = fromSlot,
                toSlot = toSlot,
                fromX = localFromCol * fromSnap.stepPx,
                fromY = fromY,
                toX = localToCol * toSnap.stepPx,
                toY = toY,
            )
        }
    }

    val headers = buildMorphHeaders(
        sameGrouping = fromLevel.grouping == toLevel.grouping,
        fromHeaders = fromSnap.headers,
        toHeaders = toSnap.headers,
    )

    return MorphPlan(
        fromLevel = fromLevel,
        toLevel = toLevel,
        fromTileSizePx = fromSnap.tileSizePx,
        toTileSizePx = toSnap.tileSizePx,
        cells = cells,
        headers = headers,
    )
}

private fun buildMorphHeaders(
    sameGrouping: Boolean,
    fromHeaders: List<GridHeaderSnapshot>,
    toHeaders: List<GridHeaderSnapshot>,
): List<MorphHeader> {
    if (!sameGrouping) {
        val result = ArrayList<MorphHeader>(fromHeaders.size + toHeaders.size)
        fromHeaders.forEach {
            result += MorphHeader(it.key, it.topYPx, it.topYPx, MorphHeaderMode.FadeOut)
        }
        toHeaders.forEach {
            result += MorphHeader(it.key, it.topYPx, it.topYPx, MorphHeaderMode.FadeIn)
        }
        return result
    }

    val toByKey = toHeaders.associateBy { it.key }
    val seen = HashSet<MorphHeaderKey>(fromHeaders.size + toHeaders.size)
    val result = ArrayList<MorphHeader>(fromHeaders.size + toHeaders.size)
    fromHeaders.forEach { from ->
        seen += from.key
        val to = toByKey[from.key]
        if (to != null) {
            result += MorphHeader(from.key, from.topYPx, to.topYPx, MorphHeaderMode.Slide)
        } else {
            result += MorphHeader(from.key, from.topYPx, from.topYPx, MorphHeaderMode.FadeOut)
        }
    }
    toHeaders.forEach { to ->
        if (to.key !in seen) {
            result += MorphHeader(to.key, to.topYPx, to.topYPx, MorphHeaderMode.FadeIn)
        }
    }
    return result
}

private fun buildGridLevelSnapshot(
    slots: List<MediaSlot>,
    level: MediaGridZoomLevel,
    anchor: MediaGridZoomAnchor,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    horizontalPaddingPx: Float,
    gapPx: Float,
    headerHeightPx: Float,
): GridLevelSnapshot {
    val cols = level.columns
    val tileSize = tileWidthForColumns(viewportWidthPx, cols, horizontalPaddingPx, gapPx)
    val step = tileSize + gapPx
    val clampedAnchor = anchor.slotIndex.coerceIn(0, slots.lastIndex)
    val (anchorSecStart, anchorSecEnd) = sectionBoundsContaining(
        slots,
        clampedAnchor,
        level.grouping,
    )
    val anchorRowInSec = (clampedAnchor - anchorSecStart) / cols

    val rows = LinkedHashMap<Int, GridRowSnapshot>()
    val headers = ArrayList<GridHeaderSnapshot>()
    var timelineTopHeaderY: Float? = null

    fun rowSlice(secStart: Int, secEnd: Int, rowInSec: Int): List<MediaSlot> {
        val from = secStart + rowInSec * cols
        val to = min(secEnd, from + cols)
        return slots.subList(from, to)
    }

    // RelRow 0: anchored row pinned at anchor.viewportTopPx.
    val anchorY = anchor.viewportTopPx.toFloat()
    rows[0] = GridRowSnapshot(
        relRow = 0,
        topYPx = anchorY,
        slots = rowSlice(anchorSecStart, anchorSecEnd, anchorRowInSec),
    )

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
            rows[minRelRow] = GridRowSnapshot(
                relRow = minRelRow,
                topYPx = upY,
                slots = rowSlice(upSecStart, upSecEnd, upRowInSec),
            )
            if (upY + tileSize <= 0f && !(upSecStart == 0 && upRowInSec == 0)) break
        } else {
            val headerY = upY - headerHeightPx
            headers += GridHeaderSnapshot(
                key = headerKeyFor(slots[upSecStart], level.grouping),
                topYPx = headerY,
            )
            if (upSecStart == 0) {
                timelineTopHeaderY = headerY
                break
            }
            if (headerY <= 0f) break
            val (prevStart, prevEnd) = sectionBoundsContaining(
                slots,
                upSecStart - 1,
                level.grouping,
            )
            upSecStart = prevStart
            upSecEnd = prevEnd
            val prevRows = (prevEnd - prevStart + cols - 1) / cols
            upRowInSec = prevRows - 1
            upY = headerY - step
            minRelRow--
            rows[minRelRow] = GridRowSnapshot(
                relRow = minRelRow,
                topYPx = upY,
                slots = rowSlice(upSecStart, upSecEnd, upRowInSec),
            )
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
            rows[maxRelRow] = GridRowSnapshot(
                relRow = maxRelRow,
                topYPx = downY,
                slots = rowSlice(downSecStart, downSecEnd, downRowInSec),
            )
        } else {
            if (downSecEnd >= slots.size) break
            val headerY = downY + step
            val (nextStart, nextEnd) = sectionBoundsContaining(slots, downSecEnd, level.grouping)
            headers += GridHeaderSnapshot(
                key = headerKeyFor(slots[nextStart], level.grouping),
                topYPx = headerY,
            )
            if (headerY >= viewportHeightPx) break
            downSecStart = nextStart
            downSecEnd = nextEnd
            downRowInSec = 0
            downY = headerY + headerHeightPx
            maxRelRow++
            rows[maxRelRow] = GridRowSnapshot(
                relRow = maxRelRow,
                topYPx = downY,
                slots = rowSlice(downSecStart, downSecEnd, downRowInSec),
            )
        }
    }

    // Never leave empty space above the very top of the timeline.
    if (topShift > 0f) {
        val shiftedRows = LinkedHashMap<Int, GridRowSnapshot>(rows.size)
        for ((rel, row) in rows) {
            shiftedRows[rel] = row.copy(topYPx = row.topYPx - topShift)
        }
        val shiftedHeaders = headers.map { it.copy(topYPx = it.topYPx - topShift) }
        return GridLevelSnapshot(
            columns = cols,
            tileSizePx = tileSize,
            stepPx = step,
            rows = shiftedRows,
            minRelRow = minRelRow,
            maxRelRow = maxRelRow,
            headers = shiftedHeaders,
        )
    }

    return GridLevelSnapshot(
        columns = cols,
        tileSizePx = tileSize,
        stepPx = step,
        rows = rows,
        minRelRow = minRelRow,
        maxRelRow = maxRelRow,
        headers = headers,
    )
}

private fun sectionBoundsContaining(
    slots: List<MediaSlot>,
    index: Int,
    grouping: MediaGridGrouping,
): Pair<Int, Int> {
    val key = headerKeyFor(slots[index], grouping)
    var start = index
    while (start > 0 && headerKeyFor(slots[start - 1], grouping) == key) {
        start--
    }
    var end = index + 1
    while (end < slots.size && headerKeyFor(slots[end], grouping) == key) {
        end++
    }
    return start to end
}

private fun headerKeyFor(slot: MediaSlot, grouping: MediaGridGrouping): MorphHeaderKey =
    when (grouping) {
        MediaGridGrouping.Days -> MorphHeaderKey.Day(slot.dayId)
        MediaGridGrouping.Months -> MorphHeaderKey.Month(dayIdToYearMonth(slot.dayId))
    }

/**
 * Unified cell-matrix pinch-to-zoom overlay shown only while [zoomState] has an active gesture.
 *
 * Performance architecture:
 * - [MediaGridZoomState.rawZ] is NEVER read directly in Composition; [activeSegment] is derived
 *   with boundary hysteresis so moving within a level pair triggers zero recompositions.
 * - Every tile is measured ONCE at `baseTilePx` and smoothly positioned/scaled via GPU
 *   `placeWithLayer` (`pivot = (0, 0)`).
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
            val next = resolveMorphSegment(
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

        val plan = remember(
            slots,
            fromLevel,
            toLevel,
            anchor,
            viewportWidthPx,
            viewportHeightPx,
            horizontalPaddingPx,
            gapPx,
            headerHeightPx,
        ) {
            buildMorphPlan(
                slots = slots,
                fromLevel = fromLevel,
                toLevel = toLevel,
                anchor = anchor,
                viewportWidthPx = viewportWidthPx,
                viewportHeightPx = viewportHeightPx,
                horizontalPaddingPx = horizontalPaddingPx,
                gapPx = gapPx,
                headerHeightPx = headerHeightPx,
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = MediaGridMetrics.HorizontalPadding),
        ) {
            MorphPlanView(
                plan = plan,
                headerHeightPx = headerHeightPx,
                frameProvider = {
                    computeMorphFrame(
                        rawZ = zoomState.rawZ,
                        segment = activeSegment,
                        fromTileSizePx = plan.fromTileSizePx,
                        toTileSizePx = plan.toTileSizePx,
                    )
                },
                requestFactory = requestFactory,
            )
        }
    }
}

@Composable
private fun MorphPlanView(
    plan: MorphPlan,
    headerHeightPx: Float,
    frameProvider: () -> MorphFrame,
    requestFactory: MediaImageRequestFactory,
) {
    val baseTilePx = maxOf(plan.fromTileSizePx, plan.toTileSizePx).roundToInt().coerceAtLeast(1)
    val headerHeightInt = headerHeightPx.roundToInt().coerceAtLeast(1)

    Layout(
        content = {
            plan.cells.fastForEach { cell ->
                if (cell.hasSameMedia) {
                    MorphTile(
                        slot = requireNotNull(cell.fromSlot),
                        imagePurpose = plan.fromLevel.imagePurpose,
                        requestFactory = requestFactory,
                    )
                } else {
                    cell.fromSlot?.let { slot ->
                        MorphTile(
                            slot = slot,
                            imagePurpose = plan.fromLevel.imagePurpose,
                            requestFactory = requestFactory,
                        )
                    }
                    cell.toSlot?.let { slot ->
                        MorphTile(
                            slot = slot,
                            imagePurpose = plan.toLevel.imagePurpose,
                            requestFactory = requestFactory,
                        )
                    }
                }
            }
            plan.headers.fastForEach { header ->
                when (val key = header.key) {
                    is MorphHeaderKey.Day -> MediaDayHeader(key.dayId)
                    is MorphHeaderKey.Month -> MediaMonthHeader(key.month)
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
            val frame = frameProvider()
            val t = frame.t
            val tileSize = frame.tileSizePx
            val scale = tileSize / baseTilePx.toFloat()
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
                        if (visible && frame.alphaFrom > 0.001f) {
                            placeable.placeWithLayer(x = x.roundToInt(), y = y.roundToInt()) {
                                transformOrigin = TransformOrigin(0f, 0f)
                                scaleX = scale
                                scaleY = scale
                                alpha = frame.alphaFrom
                            }
                        }
                    }
                    if (cell.toSlot != null) {
                        val placeable = placeables[pIdx++]
                        if (visible && frame.alphaTo > 0.001f) {
                            placeable.placeWithLayer(x = x.roundToInt(), y = y.roundToInt()) {
                                transformOrigin = TransformOrigin(0f, 0f)
                                scaleX = scale
                                scaleY = scale
                                alpha = frame.alphaTo
                            }
                        }
                    }
                }
            }

            for (i in plan.headers.indices) {
                val header = plan.headers[i]
                val placeable = placeables[pIdx++]
                val headerAlpha = when (header.mode) {
                    MorphHeaderMode.Slide -> 1f
                    MorphHeaderMode.FadeOut -> frame.headerFadeOutAlpha
                    MorphHeaderMode.FadeIn -> frame.headerFadeInAlpha
                }
                if (headerAlpha <= 0.001f) continue
                val y = lerp(header.fromY, header.toY, t)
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

private const val SegmentBoundaryEpsilon = 0.001f
private const val HeaderFadeWindow = 0.15f
