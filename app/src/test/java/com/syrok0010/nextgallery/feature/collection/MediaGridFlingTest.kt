package com.syrok0010.nextgallery.feature.collection

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaGridFlingTest {
    @Test
    fun `slow browsing never enters fast fling`() {
        val tracker = FastFlingTracker()
        assertFalse(tracker.onScrollSample(firstVisibleItemIndex = 0, columns = 12, nowMillis = 0L))
        // 1 row in 100ms = 10 rows/s (normal browsing).
        assertFalse(
            tracker.onScrollSample(firstVisibleItemIndex = 12, columns = 12, nowMillis = 100L),
        )
        assertFalse(
            tracker.onScrollSample(firstVisibleItemIndex = 24, columns = 12, nowMillis = 200L),
        )
    }

    @Test
    fun `fast fling enters on large jump and exits when decelerating`() {
        val tracker = FastFlingTracker()
        assertFalse(tracker.onScrollSample(firstVisibleItemIndex = 0, columns = 12, nowMillis = 0L))
        // 4 rows (48 items) in 50ms = 80 rows/s -> enters fast fling.
        assertTrue(
            tracker.onScrollSample(firstVisibleItemIndex = 48, columns = 12, nowMillis = 50L),
        )
        // Still moving at 20 rows/s (above 18 rows/s exit hysteresis) -> stays in fast fling.
        assertTrue(
            tracker.onScrollSample(firstVisibleItemIndex = 72, columns = 12, nowMillis = 150L),
        )
        // Decelerates to 10 rows/s (below 18 rows/s) -> exits fast fling early on coasting tail.
        assertFalse(
            tracker.onScrollSample(firstVisibleItemIndex = 84, columns = 12, nowMillis = 250L),
        )
    }

    @Test
    fun `fling anchor tiles sample sparsely across every column`() {
        val columns = 12
        val anchors = (0 until columns * 11).filter { isFlingAnchorTile(it, columns) }
        assertTrue(anchors.size == 12)
        val coveredColumns = anchors.map { it % columns }.toSet()
        assertTrue(coveredColumns.size == columns)
        assertFalse(isFlingAnchorTile(-1, columns))
    }

    @Test
    fun `reset clears active fling state`() {
        val tracker = FastFlingTracker()
        tracker.onScrollSample(firstVisibleItemIndex = 0, columns = 12, nowMillis = 0L)
        assertTrue(
            tracker.onScrollSample(firstVisibleItemIndex = 60, columns = 12, nowMillis = 50L),
        )
        tracker.reset()
        assertFalse(tracker.isFastFling)
    }
}
