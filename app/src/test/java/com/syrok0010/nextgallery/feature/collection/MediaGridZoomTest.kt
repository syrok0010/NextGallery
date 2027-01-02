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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaGridZoomTest {
    private val full = MediaGridZoomRange.Full

    @Test
    fun `pinch from mid-screen anchors slot under fingers and preserves viewport offset on handoff`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val oct15 = LocalDate.of(2026, 10, 15).toEpochDay().toInt()
        val slots = listOf(
            slot("a", nov29, 0),
            slot("b", nov29, 1),
            slot("c", oct15, 0),
        )
        val measured = listOf(
            MeasuredGridItem("day-header:$nov29", index = 0, bounds = IntRect(0, -120, 1080, -58)),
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
            assertEquals(
                MediaGridZoomAnchor(slotIndex = 2, viewportTopPx = 360),
                harness.state.anchor,
            )
            assertEquals(62f, harness.state.measuredHeaderHeightPx)

            // Pinching in (negative span delta) sweeps from Days3 (1) past Days4 (2) into Months7 (3).
            repeat(12) {
                harness.state.onPinchSpanDelta(spanDeltaPx = -80f, viewportWidthPx = 1000f)
            }
            assertTrue(harness.state.isGestureActive)
            assertTrue(
                "Expected rawZ to sweep into Months, was ${harness.state.rawZ}",
                harness.state.rawZ > MediaGridZoomLevel.Days4.ordinal,
            )

            harness.state.onPinchEnd()
            harness.advancePastAnimation(durationMs = 400)
            assertEquals(MediaGridGrouping.Months, harness.state.settledLevel.grouping)
            assertEquals(MediaGridGrouping.Months, harness.state.layout.grouping)

            harness.advanceHandoffFrames()
            assertFalse(harness.state.isGestureActive)
            // Months items: [MonthHeader(2026-11)=0, a=1, b=2, MonthHeader(2026-10)=3, c=4]
            assertEquals(listOf(4 to -360), harness.scrolledTo)
        }
    }

    @Test
    fun `pinch while scrolled to top of timeline pins slot 0 even if fingers are mid-screen`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val oct15 = LocalDate.of(2026, 10, 15).toEpochDay().toInt()
        val slots = listOf(
            slot("a", nov29, 0),
            slot("b", nov29, 1),
            slot("c", oct15, 0),
        )
        val measured = listOf(
            MeasuredGridItem("day-header:$nov29", index = 0, bounds = IntRect(0, 0, 1080, 62)),
            MeasuredGridItem(gridKey("a"), index = 1, bounds = IntRect(0, 62, 360, 422)),
            MeasuredGridItem(gridKey("c"), index = 4, bounds = IntRect(0, 500, 360, 860)),
        )

        withZoomHarness(
            initialSlots = slots,
            measured = { measured },
            initialLevel = MediaGridZoomLevel.Days3,
        ) { harness ->
            harness.state.onPinchStart(focalYPx = 600f)
            assertEquals(MediaGridZoomAnchor(slotIndex = 0, viewportTopPx = 62), harness.state.anchor)
        }
    }

    @Test
    fun `pinch anchors exact tile under focalX and focalY instead of leftmost column`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val slots = (0 until 7).map { slot("m-$it", nov29, it) }
        val measured = listOf(
            MeasuredGridItem("month-header:2026-11", index = 0, bounds = IntRect(0, -100, 700, -56)),
        ) + slots.mapIndexed { idx, s ->
            MeasuredGridItem(
                key = gridKey("m-$idx"),
                index = idx + 1,
                bounds = IntRect(idx * 100, 400, (idx + 1) * 100, 500),
            )
        }

        withZoomHarness(
            initialSlots = slots,
            measured = { measured },
            initialLevel = MediaGridZoomLevel.Months7,
        ) { harness ->
            // Pinch over column 5 (x=550, y=450), not column 0.
            harness.state.onPinchStart(focalYPx = 450f, focalXPx = 550f)
            assertEquals(MediaGridZoomAnchor(slotIndex = 5, viewportTopPx = 400), harness.state.anchor)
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
            repeat(12) {
                harness.state.onPinchSpanDelta(spanDeltaPx = -80f, viewportWidthPx = 1000f)
            }
            harness.state.onPinchEnd()
            harness.advancePastAnimation(durationMs = 400)
            harness.advanceHandoffFrames()

            assertEquals(listOf(3 to 0), harness.scrolledTo)
        }
    }

    @Test
    fun `pinch that stays below commit threshold snaps back without scrolling`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val slots = (0 until 6).map { slot("a-$it", nov29, it) }

        withZoomHarness(
            initialSlots = slots,
            initialLevel = MediaGridZoomLevel.Days3,
        ) { harness ->
            harness.state.onPinchStart()
            // Move only 10% (< 20% commit threshold).
            harness.state.onPinchSpanDelta(spanDeltaPx = -40f, viewportWidthPx = 1000f)
            harness.state.onPinchEnd()
            harness.advancePastAnimation(durationMs = 400)

            assertFalse(harness.state.isGestureActive)
            assertEquals(MediaGridZoomLevel.Days3, harness.state.settledLevel)
            assertTrue(harness.scrolledTo.isEmpty())
        }
    }

    @Test
    fun `resolveSnapTarget applies Samsung 20 percent commit and 80 percent revert hysteresis`() {
        // Moving forward (towards denser hi level): commits at >= 0.2.
        assertEquals(MediaGridZoomLevel.Days3, full.resolveSnapTarget(rawZ = 1.15f, lastDeltaZ = 0.05f))
        assertEquals(MediaGridZoomLevel.Days4, full.resolveSnapTarget(rawZ = 1.25f, lastDeltaZ = 0.05f))

        // Reversing (moving back towards sparser lo level): reverts while t <= 0.8.
        assertEquals(MediaGridZoomLevel.Days3, full.resolveSnapTarget(rawZ = 1.75f, lastDeltaZ = -0.05f))
        assertEquals(MediaGridZoomLevel.Days4, full.resolveSnapTarget(rawZ = 1.85f, lastDeltaZ = -0.05f))
    }

    @Test
    fun `four column limit applies during pinch and after settling and allows zooming back in`() {
        val range = MediaGridZoomRange.UpToFourColumns
        withZoomHarness(initialSlots = listOf(slot("a", 1, 0)), zoomRange = range) { harness ->
            val state = harness.state
            state.onPinchStart()
            repeat(12) {
                state.onPinchSpanDelta(spanDeltaPx = -80f, viewportWidthPx = 1000f)
            }
            val segment = state.zoomRange.resolveZoomSegment(state.rawZ, previousSegment = null)
            assertEquals(4, MediaGridZoomLevel.entries[segment + 1].columns)
            assertTrue(state.zoomRange.zoomTileSizePx(state.rawZ, segment, 300f, 225f) < 225f)

            state.onPinchEnd()
            harness.advancePastAnimation(400)
            harness.advanceHandoffFrames()
            assertEquals(4, state.settledLevel.columns)

            state.onPinchStart()
            repeat(5) {
                state.onPinchSpanDelta(spanDeltaPx = 80f, viewportWidthPx = 1000f)
            }
            state.onPinchEnd()
            harness.advancePastAnimation(400)
            harness.advanceHandoffFrames()
            assertEquals(3, state.settledLevel.columns)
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
            repeat(4) {
                harness.state.onPinchSpanDelta(spanDeltaPx = 80f, viewportWidthPx = 1000f)
            }
            assertTrue(harness.state.rawZ < 0f)
            harness.state.onPinchEnd()
            harness.advancePastAnimation(durationMs = 400)

            assertEquals(MediaGridZoomLevel.Days2, harness.state.settledLevel)
            assertEquals(0f, harness.state.rawZ, 0.001f)
            assertFalse(harness.state.isGestureActive)
        }

        withZoomHarness(
            initialSlots = slots,
            initialLevel = MediaGridZoomLevel.Months12,
        ) { harness ->
            val maxZ = MediaGridZoomLevel.Months12.ordinal.toFloat()
            harness.state.onPinchStart()
            repeat(4) {
                harness.state.onPinchSpanDelta(spanDeltaPx = -80f, viewportWidthPx = 1000f)
            }
            assertTrue(harness.state.rawZ > maxZ)
            harness.state.onPinchEnd()
            harness.advancePastAnimation(durationMs = 400)

            assertEquals(MediaGridZoomLevel.Months12, harness.state.settledLevel)
            assertEquals(maxZ, harness.state.rawZ, 0.001f)
            assertFalse(harness.state.isGestureActive)
        }
    }

    @Test
    fun `tap on dense overview animates zoom to 7-col months anchored at tapped tile viewport offset`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val oct15 = LocalDate.of(2026, 10, 15).toEpochDay().toInt()
        val slots = listOf(
            slot("a", nov29, 0),
            slot("b", nov29, 1),
            slot("c", oct15, 0),
        )
        val measured = listOf(
            MeasuredGridItem(gridKey("c"), index = 4, bounds = IntRect(0, 420, 90, 510)),
        )

        withZoomHarness(
            initialSlots = slots,
            measured = { measured },
            initialLevel = MediaGridZoomLevel.Months12,
        ) { harness ->
            var openedInViewer = false
            val tappedItem = media(requireNotNull(slots[2].mediaId).value, slots[2].dayId)
            harness.state.onTileTap(
                item = tappedItem,
                selectionActive = false,
            ) { openedInViewer = true }

            assertFalse(openedInViewer)
            assertTrue(harness.state.isGestureActive)
            assertEquals(2, harness.state.anchor.slotIndex)
            assertEquals(420, harness.state.anchor.viewportTopPx)

            harness.advancePastAnimation(durationMs = 300)
            assertEquals(MediaGridZoomLevel.Months7, harness.state.settledLevel)
            assertEquals(MediaGridGrouping.Months, harness.state.layout.grouping)

            harness.advanceHandoffFrames()
            assertFalse(harness.state.isGestureActive)
            assertEquals(listOf(4 to -420), harness.scrolledTo)

            // Once settled at 7-col Months, tapping opens the viewer instead of zooming.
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
            initialLevel = MediaGridZoomLevel.Months12,
        ) { harness ->
            var delegated = false
            harness.state.onTileTap(
                item = media(requireNotNull(slots.first().mediaId).value, slots.first().dayId),
                selectionActive = true,
            ) { delegated = true }

            assertTrue(delegated)
            assertFalse(harness.state.isGestureActive)
            assertEquals(MediaGridZoomLevel.Months12, harness.state.settledLevel)
        }
    }

    @Test
    fun `interrupting tap zoom with pinch preserves mid-flight rawZ and settles cleanly`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val slots = (0 until 6).map { slot("a-$it", nov29, it) }

        withZoomHarness(
            initialSlots = slots,
            initialLevel = MediaGridZoomLevel.Months12,
        ) { harness ->
            harness.state.onTileTap(
                item = media(requireNotNull(slots.first().mediaId).value, slots.first().dayId),
                selectionActive = false,
            ) {}
            harness.sendFrameMs(0)
            harness.sendFrameMs(125)
            val midZ = harness.state.rawZ
            assertTrue("Expected mid-flight rawZ between 3 and 4, was $midZ", midZ in 3.05f..3.95f)

            harness.state.onPinchStart()
            assertEquals(midZ, harness.state.rawZ, 0.001f)
            assertEquals(MediaGridZoomLevel.Months12, harness.state.settledLevel)
            assertTrue(harness.state.isGestureActive)

            harness.state.onPinchEnd()
            harness.advancePastAnimation(durationMs = 400)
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
    fun `resolveZoomSegment keeps active segment at integer boundaries to avoid snap flicker`() {
        assertEquals(2, full.resolveZoomSegment(rawZ = 3.0f, previousSegment = 2))
        assertEquals(3, full.resolveZoomSegment(rawZ = 3.05f, previousSegment = 2))
        assertEquals(3, full.resolveZoomSegment(rawZ = 3.0f, previousSegment = 3))
        assertEquals(
            2,
            full.resolveZoomSegment(rawZ = 3.0f, previousSegment = null, preferLowerAtBoundary = true),
        )
    }

    @Test
    fun `zoomTileSizePx interpolates linearly and applies rubber-band overscroll`() {
        assertEquals(250f, full.zoomTileSizePx(1.5f, segment = 1, 300f, 200f), 0.01f)
        assertTrue(full.zoomTileSizePx(-0.2f, segment = 0, 500f, 330f) > 500f)

        val maxZ = MediaGridZoomLevel.Months12.ordinal.toFloat()
        assertTrue(
            full.zoomTileSizePx(
                rawZ = maxZ + 0.2f,
                segment = MediaGridZoomLevel.entries.lastIndex - 1,
                fromTileSizePx = 150f,
                toTileSizePx = 90f,
            ) < 90f,
        )
    }

    @Test
    fun `buildZoomTransitionPlan aligns Days4 to Months7 headers and zips day gaps`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val nov28 = LocalDate.of(2026, 11, 28).toEpochDay().toInt()
        val slots = (0 until 4).map { slot("d1-$it", nov29, it) } +
            (0 until 10).map { slot("d2-$it", nov28, it) }

        val plan = buildZoomTransitionPlan(
            ZoomTransitionInput(
                slots = slots,
                fromLevel = MediaGridZoomLevel.Days4,
                toLevel = MediaGridZoomLevel.Months7,
                anchor = MediaGridZoomAnchor(slotIndex = 0, viewportTopPx = 44),
                viewport = ZoomViewport(
                    widthPx = 700f,
                    heightPx = 1000f,
                    horizontalPaddingPx = 0f,
                    gapPx = 0f,
                    headerHeightPx = 44f,
                ),
                grouped = true,
            ),
        )

        val dayHeaders = plan.headers.filter { it.item is MediaGridItem.DayHeader }
        val monthHeaders = plan.headers.filter { it.item is MediaGridItem.MonthHeader }
        assertTrue(dayHeaders.isNotEmpty())
        assertTrue(monthHeaders.isNotEmpty())
        assertTrue(dayHeaders.all { it.fromY != null && it.toY == null })
        assertTrue(monthHeaders.all { it.fromY == null && it.toY != null })

        val row1Cell = plan.cells.first { it.fromSlot?.mediaId == MediaId("d2-0") }
        assertTrue("Expected row 1 to move up as day gap collapses", row1Cell.toY < row1Cell.fromY)
    }

    @Test
    fun `buildZoomTransitionPlan extrapolates off-screen columns and rows for Months7 to Months12`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val slots = (0 until 240).map { slot("m-$it", nov29, it) }

        val plan = buildZoomTransitionPlan(
            ZoomTransitionInput(
                slots = slots,
                fromLevel = MediaGridZoomLevel.Months7,
                toLevel = MediaGridZoomLevel.Months12,
                anchor = MediaGridZoomAnchor(slotIndex = 100, viewportTopPx = 400),
                viewport = ZoomViewport(
                    widthPx = 720f,
                    heightPx = 1000f,
                    horizontalPaddingPx = 0f,
                    gapPx = 0f,
                    headerHeightPx = 44f,
                ),
                grouped = true,
            ),
        )

        assertTrue(plan.cells.any { it.fromX < 0f && it.toX >= 0f })
        assertTrue(plan.cells.any { it.fromX >= 720f && it.toX < 720f })
        assertTrue(plan.headers.all { it.item is MediaGridItem.MonthHeader })
    }

    @Test
    fun `buildZoomTransitionPlan clamps row zero to viewport top when ungrouped`() {
        val day = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val slots = (0 until 20).map { slot("u-$it", day, it) }

        val plan = buildZoomTransitionPlan(
            ZoomTransitionInput(
                slots = slots,
                fromLevel = MediaGridZoomLevel.Days3,
                toLevel = MediaGridZoomLevel.Days4,
                anchor = MediaGridZoomAnchor(slotIndex = 3, viewportTopPx = 120),
                viewport = ZoomViewport(
                    widthPx = 360f,
                    heightPx = 800f,
                    horizontalPaddingPx = 0f,
                    gapPx = 0f,
                    headerHeightPx = 44f,
                ),
                grouped = false,
            ),
        )

        assertTrue(plan.headers.isEmpty())
        val firstRowToY = plan.cells.first { it.toSlot?.mediaId == MediaId("u-0") }.toY
        assertEquals(0f, firstRowToY, 0.01f)
    }

    private class ZoomHarness(
        initialSlots: List<MediaSlot>,
        measured: () -> List<MeasuredGridItem>,
        initialLevel: MediaGridZoomLevel,
        zoomRange: MediaGridZoomRange,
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
            zoomRange = zoomRange,
            groupedProvider = { true },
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
        zoomRange: MediaGridZoomRange = full,
        block: (ZoomHarness) -> Unit,
    ) {
        val harness = ZoomHarness(initialSlots, measured, initialLevel, zoomRange)
        try {
            block(harness)
        } finally {
            harness.close()
        }
    }
}
