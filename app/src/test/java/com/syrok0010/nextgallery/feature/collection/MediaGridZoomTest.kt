package com.syrok0010.nextgallery.feature.collection

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntRect
import com.syrok0010.nextgallery.core.media.MediaId
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaGridZoomTest {
    @Test
    fun `pinch from mid-screen anchors slot under fingers and preserves viewport offset on handoff`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val oct15 = LocalDate.of(2026, 10, 15).toEpochDay().toInt()
        val slots = listOf(
            slot("a", nov29, 0),
            slot("b", nov29, 1),
            slot("c", oct15, 0),
        )
        // Header + row 1 at y=100..200, row 2 (slot "c") at y=360..460 under the user's fingers.
        val measured = listOf(
            MeasuredGridItem("day-header:$nov29", index = 0, bounds = IntRect(0, 0, 1080, 62)),
            MeasuredGridItem(gridKey("a"), index = 1, bounds = IntRect(0, 100, 360, 200)),
            MeasuredGridItem(gridKey("b"), index = 2, bounds = IntRect(360, 100, 720, 200)),
            MeasuredGridItem(gridKey("c"), index = 4, bounds = IntRect(0, 360, 360, 460)),
        )

        withZoomHarness(
            initialSlots = slots,
            measured = { measured },
            initialLevel = MediaGridZoomLevel.Days3,
        ) { harness ->
            harness.state.onPinchStart(focalYPx = 410f)
            assertEquals(MediaGridZoomAnchor(slotIndex = 2, viewportTopPx = 360), harness.state.anchor)
            assertEquals(62f, harness.state.measuredHeaderHeightPx)

            // Pinching out sweeps past Days4 into Months.
            harness.state.onPinchZoom(0.45f)
            assertTrue(harness.state.isGestureActive)
            assertTrue(
                "Expected rawZ to sweep into Months, was ${harness.state.rawZ}",
                harness.state.rawZ > MediaGridZoomLevel.Days4.ordinal,
            )

            harness.state.onPinchEnd()
            harness.advancePastAnimation(durationMs = 300)
            // Derived layout updates immediately without any external `layout = ...` writeback.
            assertEquals(MediaGridGrouping.Months, harness.state.settledLevel.grouping)
            assertEquals(MediaGridGrouping.Months, harness.state.layout.grouping)

            harness.advanceHandoffFrames()
            assertFalse(harness.state.isGestureActive)
            // Months items: [MonthHeader(2026-11)=0, a=1, b=2, MonthHeader(2026-10)=3, c=4]
            // Mid-screen anchor preserves its exact viewportTopPx (-360 scroll offset) on slot "c".
            assertEquals(listOf(4 to -360), harness.scrolledTo)
        }
    }

    @Test
    fun `pinch at top of screen includes leading header on handoff`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val oct15 = LocalDate.of(2026, 10, 15).toEpochDay().toInt()
        val slots = listOf(
            slot("a", nov29, 0),
            slot("b", nov29, 1),
            slot("c", oct15, 0),
        )
        val measured = listOf(
            MeasuredGridItem(gridKey("c"), index = 4, bounds = IntRect(0, 0, 100, 100)),
        )

        withZoomHarness(
            initialSlots = slots,
            measured = { measured },
            initialLevel = MediaGridZoomLevel.Days3,
        ) { harness ->
            harness.state.onPinchStart(focalYPx = null)
            assertEquals(MediaGridZoomAnchor(slotIndex = 2, viewportTopPx = 0), harness.state.anchor)
            harness.state.onPinchZoom(0.45f)
            harness.state.onPinchEnd()
            harness.advancePastAnimation(durationMs = 300)
            harness.advanceHandoffFrames()

            // Viewport top = 0 includes MonthHeader(2026-10) at index 3.
            assertEquals(listOf(3 to 0), harness.scrolledTo)
        }
    }

    @Test
    fun `pinch that stays on same level snaps back without scrolling`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val slots = (0 until 6).map { slot("a-$it", nov29, it) }

        withZoomHarness(
            initialSlots = slots,
            initialLevel = MediaGridZoomLevel.Days3,
        ) { harness ->
            harness.state.onPinchStart()
            harness.state.onPinchZoom(0.92f)
            harness.state.onPinchEnd()
            harness.advancePastAnimation(durationMs = 300)

            assertFalse(harness.state.isGestureActive)
            assertEquals(MediaGridZoomLevel.Days3, harness.state.settledLevel)
            assertTrue(harness.scrolledTo.isEmpty())
        }
    }

    @Test
    fun `pinch overscroll is bounded and snaps back to outermost levels`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val slots = listOf(slot("a", nov29, 0))

        withZoomHarness(
            initialSlots = slots,
            initialLevel = MediaGridZoomLevel.Days2,
        ) { harness ->
            harness.state.onPinchStart()
            harness.state.onPinchZoom(10f)
            assertTrue(harness.state.rawZ < 0f)
            harness.state.onPinchEnd()
            harness.advancePastAnimation(durationMs = 300)

            assertEquals(MediaGridZoomLevel.Days2, harness.state.settledLevel)
            assertEquals(0f, harness.state.rawZ, 0.001f)
            assertFalse(harness.state.isGestureActive)
        }

        withZoomHarness(
            initialSlots = slots,
            initialLevel = MediaGridZoomLevel.Years20,
        ) { harness ->
            val maxZ = MediaGridZoomLevel.Years20.ordinal.toFloat()
            harness.state.onPinchStart()
            harness.state.onPinchZoom(0.05f)
            assertTrue(harness.state.rawZ > maxZ)
            harness.state.onPinchEnd()
            harness.advancePastAnimation(durationMs = 300)

            assertEquals(MediaGridZoomLevel.Years20, harness.state.settledLevel)
            assertEquals(maxZ, harness.state.rawZ, 0.001f)
            assertFalse(harness.state.isGestureActive)
        }
    }

    @Test
    fun `tap on dense overview animates zoom to 6-col months and scrolls to tapped item`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val oct15 = LocalDate.of(2026, 10, 15).toEpochDay().toInt()
        val slots = listOf(
            slot("a", nov29, 0),
            slot("b", nov29, 1),
            slot("c", oct15, 0),
        )

        withZoomHarness(
            initialSlots = slots,
            initialLevel = MediaGridZoomLevel.Years20,
        ) { harness ->
            var openedInViewer = false
            val tappedItem = requireNotNull(slots[2].mediaItem)
            harness.state.onTileTap(
                item = tappedItem,
                selectionActive = false,
            ) { openedInViewer = true }

            assertFalse(openedInViewer)
            assertTrue(harness.state.isGestureActive)
            assertEquals(MediaGridZoomAnchor(slotIndex = 2, viewportTopPx = 0), harness.state.anchor)

            harness.advancePastAnimation(durationMs = 500)
            assertEquals(MediaGridZoomLevel.Months6, harness.state.settledLevel)
            assertEquals(MediaGridGrouping.Months, harness.state.layout.grouping)

            harness.advanceHandoffFrames()
            assertFalse(harness.state.isGestureActive)
            // Months items: [MonthHeader(2026-11)=0, a=1, b=2, MonthHeader(2026-10)=3, c=4]
            assertEquals(listOf(3 to 0), harness.scrolledTo)

            // Once settled at 6-col Months, tapping opens the viewer instead of zooming.
            harness.state.onTileTap(
                item = tappedItem,
                selectionActive = false,
            ) { openedInViewer = true }
            assertTrue(openedInViewer)
        }
    }

    @Test
    fun `tap on dense overview during active selection delegates instead of zooming`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val slots = listOf(slot("a", nov29, 0))

        withZoomHarness(
            initialSlots = slots,
            initialLevel = MediaGridZoomLevel.Months15,
        ) { harness ->
            var delegated = false
            harness.state.onTileTap(
                item = requireNotNull(slots.first().mediaItem),
                selectionActive = true,
            ) { delegated = true }

            assertTrue(delegated)
            assertFalse(harness.state.isGestureActive)
            assertEquals(MediaGridZoomLevel.Months15, harness.state.settledLevel)
        }
    }

    @Test
    fun `interrupting tap zoom with pinch preserves mid-flight rawZ and settles cleanly`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val slots = (0 until 6).map { slot("a-$it", nov29, it) }

        withZoomHarness(
            initialSlots = slots,
            initialLevel = MediaGridZoomLevel.Years20,
        ) { harness ->
            harness.state.onTileTap(
                item = requireNotNull(slots.first().mediaItem),
                selectionActive = false,
            ) {}
            harness.sendFrameMs(0)
            harness.sendFrameMs(180)
            val midZ = harness.state.rawZ
            assertTrue("Expected mid-flight rawZ between 3 and 5, was $midZ", midZ in 3.1f..4.9f)

            // User catches the animation with a pinch; cancelled snap must NOT jump rawZ to 3.0.
            harness.state.onPinchStart()
            assertEquals(midZ, harness.state.rawZ, 0.001f)
            assertEquals(MediaGridZoomLevel.Years20, harness.state.settledLevel)
            assertTrue(harness.state.isGestureActive)

            harness.state.onPinchEnd()
            harness.advancePastAnimation(durationMs = 300)
            harness.advanceHandoffFrames()
            assertFalse(harness.state.isGestureActive)
        }
    }

    @Test
    fun `external slot updates flow into zoomState layout automatically`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val initial = listOf(slot("a", nov29, 0))
        val updated = listOf(slot("a", nov29, 0), slot("b", nov29, 1))

        withZoomHarness(initialSlots = initial) { harness ->
            assertEquals(1, harness.state.layout.gridIndexOf(MediaId("a")))
            assertNull(harness.state.layout.gridIndexOf(MediaId("b")))

            harness.slots = updated
            assertEquals(2, harness.state.layout.gridIndexOf(MediaId("b")))
        }
    }

    @Test
    fun `layout anchorAt picks slot at focalY or nearest row and reads header height`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val slots = (0 until 4).map { slot("s$it", nov29, it) }
        val measured = listOf(
            MeasuredGridItem("day-header:$nov29", index = 0, bounds = IntRect(0, 0, 400, 58)),
            MeasuredGridItem(gridKey("s0"), index = 1, bounds = IntRect(0, 60, 200, 160)),
            MeasuredGridItem(gridKey("s2"), index = 3, bounds = IntRect(0, 260, 200, 360)),
        )
        val layout = MediaGridLayout(slots, MediaGridGrouping.Days) { measured }

        assertEquals(MediaGridZoomAnchor(0, 60), layout.anchorAt(focalYPx = null))
        assertEquals(MediaGridZoomAnchor(2, 260), layout.anchorAt(focalYPx = 300f))
        // Between rows (y=230 is closer to s2's center 310 than s0's center 110).
        assertEquals(MediaGridZoomAnchor(2, 260), layout.anchorAt(focalYPx = 230f))
        assertEquals(58f, layout.measuredHeaderHeightPx())

        val noHeaderLayout = MediaGridLayout(slots, MediaGridGrouping.Days) {
            listOf(MeasuredGridItem(gridKey("s0"), index = 1, bounds = IntRect(0, 0, 200, 100)))
        }
        assertNull(noHeaderLayout.measuredHeaderHeightPx())
    }

    @Test
    fun `sliceAnchoredWindow bounds slots around mid-section anchor and preserves column alignment`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val slots = (0 until 300).map { slot("m-$it", nov29, it) }
        // Anchor at slot 152 (152 % 6 == 2 in a 6-col grid), mid-screen at y=400 in an 800px viewport.
        val anchor = MediaGridZoomAnchor(slotIndex = 152, viewportTopPx = 400)

        val window = sliceAnchoredWindow(
            slots = slots,
            anchor = anchor,
            viewportWidthPx = 400f,
            viewportHeightPx = 800f,
            horizontalPaddingPx = 2f,
            gapPx = 1f,
            headerHeightPx = 44f,
            loColumns = 6,
            maxColumnsInBand = 6,
            sectionKeyOf = { it.dayId },
        )

        // Window includes slots both above and below the anchor, without loading all 300 slots.
        assertTrue(window.startSlotIndex > 0)
        assertTrue(window.startSlotIndex < anchor.slotIndex)
        assertTrue(window.startSlotIndex + window.slots.size > anchor.slotIndex)
        assertTrue(
            "Expected tight per-band budget (< 120 slots), got ${window.slots.size}",
            window.slots.size < 120,
        )
        // Local index of anchor preserves its exact column (152 % 6 == 2).
        val localAnchor = anchor.slotIndex - window.startSlotIndex
        assertEquals(anchor.slotIndex % 6, localAnchor % 6)
    }

    @Test
    fun `month grouping collapses days in same YearMonth and preserves scroll restoration`() {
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
        assertEquals(
            listOf(YearMonth.of(2026, 11), YearMonth.of(2026, 10)),
            headers.map { it.month },
        )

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
    fun `years grouping samples large years evenly and fast scroll works across full range`() {
        val jan2026 = LocalDate.of(2026, 1, 10).toEpochDay().toInt()
        val dec2025 = LocalDate.of(2025, 12, 20).toEpochDay().toInt()
        val slots = (0 until 200).map { slot("y26-$it", jan2026, it) } +
            (0 until 10).map { slot("y25-$it", dec2025, it) }

        val layout = MediaGridLayout(slots, MediaGridGrouping.Years) { emptyList() }
        val headers = layout.items.filterIsInstance<MediaGridItem.YearHeader>()
        assertEquals(listOf(2026, 2025), headers.map { it.year })
        val gridSlots = layout.items.filterIsInstance<MediaGridItem.Slot>()
        assertEquals(MaxSlotsPerYear + 10, gridSlots.size)

        val topIdx = layout.gridIndexAt(0f)
        val midIdx = layout.gridIndexAt(0.5f)
        val endIdx = layout.gridIndexAt(1f)
        assertNotNull(topIdx)
        assertNotNull(midIdx)
        assertNotNull(endIdx)
        assertTrue(topIdx!! < midIdx!!)
        assertTrue(midIdx < endIdx!!)
    }

    @Test
    fun `computeGridZoomFrame matches exact tile widths on all levels and interpolates continuously`() {
        val viewportWidth = 1080f
        val pad = 4f
        val gap = 2f

        for (level in MediaGridZoomLevel.entries) {
            val rawZ = level.ordinal.toFloat()
            val band = resolveOverlayBand(rawZ = rawZ, previousBand = null)
            val frame = computeGridZoomFrame(
                rawZ = rawZ,
                viewportWidthPx = viewportWidth,
                horizontalPaddingPx = pad,
                gapPx = gap,
                band = band,
            )
            val expectedTile = tileWidthForColumns(viewportWidth, level.columns, pad, gap)
            assertEquals(expectedTile, frame.tileSizePx, 0.01f)
            assertEquals(level, frame.nearestLevel)
        }

        val tile3 = tileWidthForColumns(viewportWidth, columns = 3, pad, gap)
        val tile4 = tileWidthForColumns(viewportWidth, columns = 4, pad, gap)
        val mid = computeGridZoomFrame(
            rawZ = 1.5f,
            viewportWidthPx = viewportWidth,
            horizontalPaddingPx = pad,
            gapPx = gap,
            band = ZoomOverlayBand.Days,
        )
        assertEquals(MediaGridZoomLevel.Days3, mid.loLevel)
        assertEquals(MediaGridZoomLevel.Days4, mid.hiLevel)
        assertEquals((tile3 + tile4) / 2f, mid.tileSizePx, 0.01f)
        assertEquals(0.5f, mid.alphaLo, 0.001f)
        assertEquals(0.5f, mid.alphaHi, 0.001f)
    }

    @Test
    fun `computeGridZoomFrame applies rubber band resistance beyond outermost levels`() {
        val viewportWidth = 1080f
        val atZero = computeGridZoomFrame(0f, viewportWidth, 4f, 2f, ZoomOverlayBand.Days)
        val overZoomIn = computeGridZoomFrame(-0.2f, viewportWidth, 4f, 2f, ZoomOverlayBand.Days)
        assertTrue(overZoomIn.tileSizePx > atZero.tileSizePx)

        val maxZ = MediaGridZoomLevel.Years20.ordinal.toFloat()
        val atMax = computeGridZoomFrame(maxZ, viewportWidth, 4f, 2f, ZoomOverlayBand.Years)
        val overZoomOut =
            computeGridZoomFrame(maxZ + 0.2f, viewportWidth, 4f, 2f, ZoomOverlayBand.Years)
        assertTrue(overZoomOut.tileSizePx < atMax.tileSizePx)
    }

    @Test
    fun `days to months header metrics zip day gaps shut before opening month header`() {
        val mid = daysToMonthsHeaderMetrics(t = 0.5f)
        assertTrue(mid.dayHeaderFraction in 0.35f..0.45f)
        assertEquals(0f, mid.leavingHeaderAlpha, 0.001f)
        assertEquals(0f, mid.monthHeaderFraction, 0.001f)
        assertEquals(0f, mid.monthTextAlpha, 0.001f)

        val nearDays = daysToMonthsHeaderMetrics(t = 0.125f)
        assertTrue(nearDays.dayHeaderFraction > 0.8f)
        assertEquals(0.5f, nearDays.leavingHeaderAlpha, 0.02f)

        val nearMonths = daysToMonthsHeaderMetrics(t = 0.91f)
        assertEquals(0f, nearMonths.dayHeaderFraction, 0.001f)
        assertTrue(nearMonths.monthHeaderFraction > 0.65f)
        assertEquals(0.5f, nearMonths.monthTextAlpha, 0.05f)
    }

    @Test
    fun `resolveOverlayBand keeps active band at integer boundaries to avoid snap flicker`() {
        assertEquals(
            ZoomOverlayBand.DaysToMonths,
            resolveOverlayBand(rawZ = 3.0f, previousBand = ZoomOverlayBand.DaysToMonths),
        )
        val settledInBand =
            computeGridZoomFrame(3.0f, 1080f, 4f, 2f, ZoomOverlayBand.DaysToMonths)
        assertEquals(MediaGridZoomLevel.Days4, settledInBand.loLevel)
        assertEquals(MediaGridZoomLevel.Months6, settledInBand.hiLevel)
        assertEquals(1f, settledInBand.t, 0.001f)
        assertEquals(1f, settledInBand.alphaHi, 0.001f)
        assertEquals(0f, settledInBand.alphaLo, 0.001f)

        assertEquals(
            ZoomOverlayBand.Months,
            resolveOverlayBand(rawZ = 3.05f, previousBand = ZoomOverlayBand.DaysToMonths),
        )
        assertEquals(
            ZoomOverlayBand.Months,
            resolveOverlayBand(rawZ = 3.0f, previousBand = ZoomOverlayBand.Months),
        )
        assertEquals(
            ZoomOverlayBand.MonthsToYears,
            resolveOverlayBand(rawZ = 5.0f, previousBand = null, preferLowerBandAtBoundary = true),
        )
        assertEquals(
            ZoomOverlayBand.Months,
            resolveOverlayBand(rawZ = 4.0f, previousBand = null, preferLowerBandAtBoundary = true),
        )
    }

    @Test
    fun `partitionDaysToMonthsStrips partitions month slots with zero duplicates or gaps`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val nov28 = LocalDate.of(2026, 11, 28).toEpochDay().toInt()
        val nov27 = LocalDate.of(2026, 11, 27).toEpochDay().toInt()
        val dayGroups = listOf(
            (0 until 1).map { slot("d1-$it", nov29, it) },
            (0 until 5).map { slot("d2-$it", nov28, it) },
            (0 until 13).map { slot("d3-$it", nov27, it) },
        )

        val strips = partitionDaysToMonthsStrips(dayGroups, loColumns = 4, hiColumns = 6)
        assertEquals(3, strips.size)
        val expectedIds = dayGroups.flatten().map { it.mediaItem?.mediaId }
        val actualIds = strips.flatten().map { it.mediaItem?.mediaId }
        assertEquals(expectedIds, actualIds)
    }

    private class ZoomHarness(
        initialSlots: List<MediaSlot>,
        measured: () -> List<MeasuredGridItem>,
        initialLevel: MediaGridZoomLevel,
    ) {
        var slots by mutableStateOf(initialSlots)
        val scrolledTo = mutableListOf<Pair<Int, Int>>()
        private val clock = BroadcastFrameClock()
        private val job = Job()
        private var currentTimeMs = 0L

        val state = MediaGridZoomState(
            scope = CoroutineScope(Dispatchers.Unconfined + job + clock),
            slotsProvider = { slots },
            measured = measured,
            scrollToGridItem = { index, offsetPx -> scrolledTo += index to offsetPx },
            initialLevel = initialLevel,
        )

        fun sendFrameMs(timeMs: Long) {
            currentTimeMs = timeMs
            clock.sendFrame(timeMs * 1_000_000L)
        }

        fun advancePastAnimation(durationMs: Long) {
            sendFrameMs(currentTimeMs)
            sendFrameMs(currentTimeMs + durationMs)
        }

        fun advanceHandoffFrames() {
            sendFrameMs(currentTimeMs + 16)
            sendFrameMs(currentTimeMs + 32)
        }

        fun close() {
            job.cancel()
        }
    }

    private fun withZoomHarness(
        initialSlots: List<MediaSlot>,
        measured: () -> List<MeasuredGridItem> = { emptyList() },
        initialLevel: MediaGridZoomLevel = MediaGridZoomLevel.Default,
        block: (ZoomHarness) -> Unit,
    ) {
        val harness = ZoomHarness(initialSlots, measured, initialLevel)
        try {
            block(harness)
        } finally {
            harness.close()
        }
    }
}
