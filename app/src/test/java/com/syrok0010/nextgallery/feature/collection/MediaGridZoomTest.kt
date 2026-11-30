package com.syrok0010.nextgallery.feature.collection

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.unit.IntRect
import com.syrok0010.nextgallery.core.media.MediaId
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.suspendCancellableCoroutine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaGridZoomTest {
    @Test
    fun `computeGridZoomFrame matches exact tile widths on integer levels`() {
        val viewportWidth = 1080f
        val pad = 4f
        val gap = 2f

        for (level in DefaultGridZoomLevels) {
            val frame = computeGridZoomFrame(
                rawZ = level.index.toFloat(),
                viewportWidthPx = viewportWidth,
                horizontalPaddingPx = pad,
                gapPx = gap,
            )
            val expectedTile = tileWidthForColumns(viewportWidth, level.columns, pad, gap)
            assertEquals(expectedTile, frame.tileSizePx, 0.01f)
            assertEquals(1f, frame.alphaLo, 0.001f)
            assertEquals(0f, frame.alphaHi, 0.001f)
            assertEquals(level, frame.nearestLevel)
        }
    }

    @Test
    fun `computeGridZoomFrame interpolates tile size and symmetric crossfade continuously`() {
        val viewportWidth = 1080f
        val pad = 4f
        val gap = 2f
        val tile3 = tileWidthForColumns(viewportWidth, columns = 3, pad, gap)
        val tile4 = tileWidthForColumns(viewportWidth, columns = 4, pad, gap)

        val mid = computeGridZoomFrame(
            rawZ = 1.5f,
            viewportWidthPx = viewportWidth,
            horizontalPaddingPx = pad,
            gapPx = gap,
        )

        assertEquals(3, mid.loLevel.columns)
        assertEquals(4, mid.hiLevel.columns)
        assertEquals((tile3 + tile4) / 2f, mid.tileSizePx, 0.01f)
        assertEquals(0.5f, mid.alphaLo, 0.001f)
        assertEquals(0.5f, mid.alphaHi, 0.001f)
    }

    @Test
    fun `days to months transition zips day gaps shut before opening month header`() {
        val viewportWidth = 1080f

        // Mid-transition (t = 0.5): day text is already gone, day gap still shrinking, month header closed.
        val mid = computeGridZoomFrame(rawZ = 2.5f, viewportWidth, 4f, 2f)
        assertTrue(mid.dayHeaderFraction in 0.35f..0.45f)
        assertEquals(0f, mid.dayTextAlpha, 0.001f)
        assertEquals(0f, mid.monthHeaderFraction, 0.001f)
        assertEquals(0f, mid.monthTextAlpha, 0.001f)

        // Near Days (t = 0.125): day gap is mostly open, day text is halfway revealed.
        val nearDays = computeGridZoomFrame(rawZ = 2.125f, viewportWidth, 4f, 2f)
        assertTrue(nearDays.dayHeaderFraction > 0.8f)
        assertEquals(0.5f, nearDays.dayTextAlpha, 0.02f)

        // Near Months (t = 0.91): day gaps are fully zipped shut, month header open and text fading in.
        val nearMonths = computeGridZoomFrame(rawZ = 2.91f, viewportWidth, 4f, 2f)
        assertEquals(0f, nearMonths.dayHeaderFraction, 0.001f)
        assertTrue(nearMonths.monthHeaderFraction > 0.65f)
        assertEquals(0.5f, nearMonths.monthTextAlpha, 0.05f)
    }

    @Test
    fun `buildDaysToMonthsStrips partitions month slots with zero duplicates or gaps`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val nov28 = LocalDate.of(2026, 11, 28).toEpochDay().toInt()
        val nov27 = LocalDate.of(2026, 11, 27).toEpochDay().toInt()
        val slots = (0 until 1).map { slot("d1-$it", nov29, it) } +
            (0 until 5).map { slot("d2-$it", nov28, it) } +
            (0 until 13).map { slot("d3-$it", nov27, it) }
        val month = groupSlotsByMonth(groupSlotsByDay(slots)).single()

        val strips = buildDaysToMonthsStrips(month, loColumns = 4, hiColumns = 6)
        assertEquals(3, strips.size)
        val flattened = strips.flatMap { it.monthStripSlots }
        assertEquals(slots.map { it.mediaItem?.mediaId }, flattened.map { it.mediaItem?.mediaId })
    }

    @Test
    fun `years grouping samples large years evenly and tap zoom targets 6-col months`() {
        val jan2026 = LocalDate.of(2026, 1, 10).toEpochDay().toInt()
        val dec2025 = LocalDate.of(2025, 12, 20).toEpochDay().toInt()
        val slots = (0 until 200).map { slot("y26-$it", jan2026, it) } +
            (0 until 10).map { slot("y25-$it", dec2025, it) }

        val items = slots.toMediaGridItems(MediaGridGrouping.Years)
        val headers = items.filterIsInstance<MediaGridItem.YearHeader>()
        assertEquals(listOf(2026, 2025), headers.map { it.year })
        val gridSlots = items.filterIsInstance<MediaGridItem.Slot>()
        assertEquals(MaxSlotsPerYear + 10, gridSlots.size)

        assertEquals(6, DefaultGridZoomLevels[MonthsTapTargetLevelIndex].columns)
        assertTrue(DefaultGridZoomLevels[MonthsTapTargetLevelIndex].opensViewerOnTap)
        assertTrue(!DefaultGridZoomLevels[4].opensViewerOnTap)
        assertTrue(!DefaultGridZoomLevels[5].opensViewerOnTap)

        val zoomState = MediaGridZoomState(initialLevelIndex = 5)
        var openedInViewer = false
        val tappedItem = requireNotNull(slots.first().mediaItem)
        val job = Job()
        val pausedClock = object : MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R =
                suspendCancellableCoroutine { }
        }
        val scope = CoroutineScope(Dispatchers.Unconfined + job + pausedClock)
        try {
            zoomState.onTileTap(
                item = tappedItem,
                slotIndex = 12,
                selectionActive = false,
                scope = scope,
            ) { openedInViewer = true }
            assertTrue(!openedInViewer)
            assertTrue(zoomState.isGestureActive)
            assertEquals(12, zoomState.anchorSlotIndex)
            assertEquals(MonthsTapTargetLevelIndex, zoomState.targetLevelIndex)

            // Initial band on downward tap-zoom from Years (5.0) starts directly in MonthsToYears.
            assertEquals(
                ZoomOverlayBand.MonthsToYears,
                resolveOverlayBand(
                    rawZ = 5.0f,
                    previousBand = null,
                    levels = DefaultGridZoomLevels,
                    preferLowerBandAtBoundary = true,
                ),
            )
            // Initial band on downward tap-zoom from 15-col Months (4.0) starts directly in Months.
            assertEquals(
                ZoomOverlayBand.Months,
                resolveOverlayBand(
                    rawZ = 4.0f,
                    previousBand = null,
                    levels = DefaultGridZoomLevels,
                    preferLowerBandAtBoundary = true,
                ),
            )

            // Once settled at 6-col Months, tapping opens the viewer instead of zooming.
            zoomState.jumpToLevel(MonthsTapTargetLevelIndex)
            zoomState.onTileTap(
                item = tappedItem,
                slotIndex = 0,
                selectionActive = false,
                scope = scope,
            ) { openedInViewer = true }
            assertTrue(openedInViewer)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `rubber band resists beyond min and max zoom levels`() {
        val viewportWidth = 1080f
        val atZero = computeGridZoomFrame(rawZ = 0f, viewportWidth, 4f, 2f)
        val overZoomIn = computeGridZoomFrame(rawZ = -0.2f, viewportWidth, 4f, 2f)
        assertTrue(overZoomIn.tileSizePx > atZero.tileSizePx)

        val maxZ = DefaultGridZoomLevels.lastIndex.toFloat()
        val atMax = computeGridZoomFrame(rawZ = maxZ, viewportWidth, 4f, 2f)
        val overZoomOut = computeGridZoomFrame(rawZ = maxZ + 0.2f, viewportWidth, 4f, 2f)
        assertTrue(overZoomOut.tileSizePx < atMax.tileSizePx)
    }

    @Test
    fun `single pinch gesture can sweep across multiple zoom levels`() {
        val zoomState = MediaGridZoomState(initialLevelIndex = 1)
        zoomState.onPinchStart()
        // Pinching out (zoomChange < 1) increases rawZ through multiple levels in one gesture.
        zoomState.onPinchZoom(0.4f)
        assertTrue(
            "Expected rawZ to sweep past level 3, was ${zoomState.rawZ}",
            zoomState.rawZ > 3.0f,
        )
        assertTrue(zoomState.isGestureActive)
    }

    @Test
    fun `month grouping collapses days in same month and preserves scroll restoration`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val nov20 = LocalDate.of(2026, 11, 20).toEpochDay().toInt()
        val oct15 = LocalDate.of(2026, 10, 15).toEpochDay().toInt()
        val slots = listOf(
            slot("a", nov29, 0),
            slot("b", nov20, 0),
            slot("c", oct15, 0),
        )

        val monthItems = slots.toMediaGridItems(MediaGridGrouping.Months)
        val headers = monthItems.filterIsInstance<MediaGridItem.MonthHeader>()
        assertEquals(2, headers.size)
        assertEquals(dayIdToMonthId(nov29), headers[0].monthId)
        assertEquals(dayIdToMonthId(oct15), headers[1].monthId)

        val daysLayout = MediaGridLayout(slots, MediaGridGrouping.Days) {
            listOf(MeasuredGridItem(gridKey("b"), index = 3, bounds = IntRect(0, 120, 100, 220)))
        }
        val monthsLayout = MediaGridLayout(slots, MediaGridGrouping.Months) { emptyList() }
        val restored = monthsLayout.restorationFrom(daysLayout)
        assertEquals(MediaId("b"), restored?.mediaId)
        assertEquals(monthsLayout.gridIndexOf(MediaId("b")), restored?.gridIndex)
        assertEquals(-120, restored?.scrollOffsetPx)
    }

    @Test
    fun `sliceZoomWindow aligns to start of anchor day and bounds slot count`() {
        val slots = (0 until 10).map { slot("d1-$it", dayId = 20_000, indexInDay = it) } +
            (0 until 10).map { slot("d2-$it", dayId = 19_999, indexInDay = it) }

        val window = sliceZoomWindow(slots, anchorSlotIndex = 5, maxSlots = 12)
        assertEquals("d1-0", window.first().mediaItem?.mediaId?.value)
        assertEquals(12, window.size)

        val days = groupSlotsByDay(window)
        assertEquals(2, days.size)
        assertEquals(10, days[0].slots.size)
        assertEquals(2, days[1].slots.size)
    }

    @Test
    fun `takeVisibleSections bounds composed tiles to viewport height at max band columns`() {
        val hugeDay = ZoomDaySection(
            dayId = 20_000,
            slots = (0 until 120).map { slot("h-$it", dayId = 20_000, indexInDay = it) },
        )
        val nextDay = ZoomDaySection(
            dayId = 19_999,
            slots = (0 until 20).map { slot("n-$it", dayId = 19_999, indexInDay = it) },
        )

        val visible = takeVisibleSections(
            sections = listOf(hugeDay, nextDay),
            slotsOf = { it.slots },
            truncate = { day, sliced -> day.copy(slots = sliced) },
            viewportWidthPx = 400f,
            viewportHeightPx = 800f,
            horizontalPaddingPx = 2f,
            gapPx = 1f,
            headerHeightPx = 44f,
            maxColumnsInBand = 4,
        )

        assertEquals(1, visible.size)
        assertTrue(visible[0].slots.size in 36..48)
    }

    @Test
    fun `resolveOverlayBand keeps active band at integer boundaries to avoid snap flicker`() {
        val levels = DefaultGridZoomLevels
        // Snapping 4 Days -> 6 Months lands on z = 3.0; must stay in DaysToMonths at t = 1.0.
        assertEquals(
            ZoomOverlayBand.DaysToMonths,
            resolveOverlayBand(
                rawZ = 3.0f,
                previousBand = ZoomOverlayBand.DaysToMonths,
                levels = levels,
            ),
        )
        val settledInBand = computeGridZoomFrame(
            rawZ = 3.0f,
            viewportWidthPx = 1080f,
            horizontalPaddingPx = 4f,
            gapPx = 2f,
            levels = levels,
            bandLevelRange = overlayBandRange(ZoomOverlayBand.DaysToMonths, levels),
        )
        assertEquals(4, settledInBand.loLevel.columns)
        assertEquals(6, settledInBand.hiLevel.columns)
        assertEquals(1f, settledInBand.t, 0.001f)
        assertEquals(1f, settledInBand.alphaHi, 0.001f)
        assertEquals(0f, settledInBand.alphaLo, 0.001f)

        // Crossing past 3.0 into Months switches cleanly to Months.
        assertEquals(
            ZoomOverlayBand.Months,
            resolveOverlayBand(
                rawZ = 3.05f,
                previousBand = ZoomOverlayBand.DaysToMonths,
                levels = levels,
            ),
        )
        // Snapping back from Months -> 6 Months (z = 3.0) stays in Months.
        assertEquals(
            ZoomOverlayBand.Months,
            resolveOverlayBand(
                rawZ = 3.0f,
                previousBand = ZoomOverlayBand.Months,
                levels = levels,
            ),
        )
    }

    @Test
    fun `anchorGridIndexForSlot includes leading section header`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val oct15 = LocalDate.of(2026, 10, 15).toEpochDay().toInt()
        val slots = listOf(
            slot("a", nov29, 0),
            slot("b", nov29, 1),
            slot("c", oct15, 0),
        )
        val layout = MediaGridLayout(slots, MediaGridGrouping.Months) { emptyList() }
        // Items: [MonthHeader(Nov), Slot(0), Slot(1), MonthHeader(Oct), Slot(2)]
        assertEquals(0, anchorGridIndexForSlot(layout, targetSlotIndex = 0))
        assertEquals(2, anchorGridIndexForSlot(layout, targetSlotIndex = 1))
        assertEquals(3, anchorGridIndexForSlot(layout, targetSlotIndex = 2))
    }
}
