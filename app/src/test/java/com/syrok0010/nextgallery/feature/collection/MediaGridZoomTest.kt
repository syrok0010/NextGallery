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
            harness.state.onPinchStart(focalYPx = 410f, focalXFraction = 0.25f)
            assertEquals(
                MediaGridZoomAnchor(slotIndex = 2, viewportTopPx = 360, focalXFraction = 0.25f),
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
        assertEquals(MediaGridZoomLevel.Days3, resolveSnapTarget(rawZ = 1.15f, lastDeltaZ = 0.05f))
        assertEquals(MediaGridZoomLevel.Days4, resolveSnapTarget(rawZ = 1.25f, lastDeltaZ = 0.05f))

        // Reversing (moving back towards sparser lo level): reverts while t <= 0.8.
        assertEquals(MediaGridZoomLevel.Days3, resolveSnapTarget(rawZ = 1.75f, lastDeltaZ = -0.05f))
        assertEquals(MediaGridZoomLevel.Days4, resolveSnapTarget(rawZ = 1.85f, lastDeltaZ = -0.05f))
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
            val tappedItem = requireNotNull(slots[2].mediaItem)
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
                item = requireNotNull(slots.first().mediaItem),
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
                item = requireNotNull(slots.first().mediaItem),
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
    fun `resolveMorphSegment keeps active segment at integer boundaries to avoid snap flicker`() {
        assertEquals(2, resolveMorphSegment(rawZ = 3.0f, previousSegment = 2))
        assertEquals(3, resolveMorphSegment(rawZ = 3.05f, previousSegment = 2))
        assertEquals(3, resolveMorphSegment(rawZ = 3.0f, previousSegment = 3))
        assertEquals(2, resolveMorphSegment(rawZ = 3.0f, previousSegment = null, preferLowerAtBoundary = true))
    }

    @Test
    fun `computeMorphFrame interpolates tile size, rubber-band overscroll, and 15 percent header fades`() {
        val mid = computeMorphFrame(rawZ = 1.5f, segment = 1, fromTileSizePx = 300f, toTileSizePx = 200f)
        assertEquals(0.5f, mid.t, 0.001f)
        assertEquals(250f, mid.tileSizePx, 0.01f)
        assertEquals(0.5f, mid.alphaFrom, 0.001f)
        assertEquals(0.5f, mid.alphaTo, 0.001f)
        assertEquals(0f, mid.headerFadeOutAlpha, 0.001f)
        assertEquals(0f, mid.headerFadeInAlpha, 0.001f)

        val early = computeMorphFrame(rawZ = 2.075f, segment = 2, fromTileSizePx = 200f, toTileSizePx = 120f)
        assertEquals(0.5f, early.headerFadeOutAlpha, 0.02f)
        assertEquals(0f, early.headerFadeInAlpha, 0.001f)

        val late = computeMorphFrame(rawZ = 2.925f, segment = 2, fromTileSizePx = 200f, toTileSizePx = 120f)
        assertEquals(0f, late.headerFadeOutAlpha, 0.001f)
        assertEquals(0.5f, late.headerFadeInAlpha, 0.02f)

        val overIn = computeMorphFrame(rawZ = -0.2f, segment = 0, fromTileSizePx = 1000f, toTileSizePx = 330f)
        assertTrue(overIn.tileSizePx > 1000f)

        val maxZ = MediaGridZoomLevel.Months12.ordinal.toFloat()
        val overOut = computeMorphFrame(
            rawZ = maxZ + 0.2f,
            segment = MediaGridZoomLevel.entries.lastIndex - 1,
            fromTileSizePx = 150f,
            toTileSizePx = 90f,
        )
        assertTrue(overOut.tileSizePx < 90f)
    }

    @Test
    fun `buildMorphPlan aligns Days4 to Months7 headers as fade out and fade in and zips day gaps`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val nov28 = LocalDate.of(2026, 11, 28).toEpochDay().toInt()
        val slots = (0 until 4).map { slot("d1-$it", nov29, it) } +
            (0 until 10).map { slot("d2-$it", nov28, it) }

        val plan = buildMorphPlan(
            slots = slots,
            fromLevel = MediaGridZoomLevel.Days4,
            toLevel = MediaGridZoomLevel.Months7,
            anchor = MediaGridZoomAnchor(slotIndex = 0, viewportTopPx = 44, focalXFraction = 0.5f),
            viewportWidthPx = 700f,
            viewportHeightPx = 1000f,
            horizontalPaddingPx = 0f,
            gapPx = 0f,
            headerHeightPx = 44f,
        )

        val dayHeaders = plan.headers.filter { it.key is MorphHeaderKey.Day }
        val monthHeaders = plan.headers.filter { it.key is MorphHeaderKey.Month }
        assertTrue(dayHeaders.isNotEmpty())
        assertTrue(monthHeaders.isNotEmpty())
        assertTrue(dayHeaders.all { it.mode == MorphHeaderMode.FadeOut })
        assertTrue(monthHeaders.all { it.mode == MorphHeaderMode.FadeIn })

        // Row +1 in Days4 starts after nov28's DayHeader (44 + 175 + 44 = 263),
        // while in Months7 it is immediately below row 0 (44 + 100 = 144) — gap zips shut!
        val row1Cell = plan.cells.first { it.fromSlot?.mediaItem?.mediaId == MediaId("d2-0") }
        assertTrue("Expected row 1 to move up as day gap collapses", row1Cell.toY < row1Cell.fromY)
    }

    @Test
    fun `buildMorphPlan extrapolates off-screen columns and rows for Months7 to Months12`() {
        val nov29 = LocalDate.of(2026, 11, 29).toEpochDay().toInt()
        val slots = (0 until 240).map { slot("m-$it", nov29, it) }

        val plan = buildMorphPlan(
            slots = slots,
            fromLevel = MediaGridZoomLevel.Months7,
            toLevel = MediaGridZoomLevel.Months12,
            anchor = MediaGridZoomAnchor(slotIndex = 100, viewportTopPx = 400, focalXFraction = 0.5f),
            viewportWidthPx = 720f,
            viewportHeightPx = 1000f,
            horizontalPaddingPx = 0f,
            gapPx = 0f,
            headerHeightPx = 44f,
        )

        // Centered around focalXFraction = 0.5: Months7 sits inside Months12 with off-screen
        // columns on both left (fromX < 0) and right (fromX >= viewportWidth) sliding in.
        assertTrue(plan.cells.any { it.fromX < 0f && it.toX >= 0f })
        assertTrue(plan.cells.any { it.fromX >= 720f && it.toX < 720f })
        // Same grouping: any matched month header slides cleanly.
        assertTrue(plan.headers.all { it.mode != MorphHeaderMode.Slide || it.key is MorphHeaderKey.Month })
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
