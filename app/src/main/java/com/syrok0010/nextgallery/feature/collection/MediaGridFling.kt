package com.syrok0010.nextgallery.feature.collection

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * Tracks whether a grid scroll is moving fast enough that transient tiles will leave the viewport
 * within a frame or two. Uses hysteresis so normal browsing stays `false` while high-velocity
 * flings flip to `true` and immediately settle back to `false` as speed drops.
 */
internal class FastFlingTracker(
    private val enterRowsPerSecond: Double = ENTER_ROWS_PER_SECOND,
    private val exitRowsPerSecond: Double = EXIT_ROWS_PER_SECOND,
    private val minEnterRows: Int = MIN_ENTER_ROWS,
) {
    private var lastIndex: Int? = null
    private var lastTimeMillis: Long = 0L
    var isFastFling: Boolean = false
        private set

    fun onScrollSample(firstVisibleItemIndex: Int, columns: Int, nowMillis: Long): Boolean {
        val safeColumns = columns.coerceAtLeast(1)
        val previousIndex = lastIndex
        if (previousIndex == null) {
            lastIndex = firstVisibleItemIndex
            lastTimeMillis = nowMillis
            return isFastFling
        }
        val deltaItems = abs(firstVisibleItemIndex - previousIndex)
        if (deltaItems == 0) {
            return isFastFling
        }
        val deltaMillis = (nowMillis - lastTimeMillis).coerceAtLeast(1L)
        val rowsPerSecond = (deltaItems.toDouble() / safeColumns) * 1_000.0 / deltaMillis
        if (!isFastFling) {
            if (deltaItems >= safeColumns * minEnterRows && rowsPerSecond >= enterRowsPerSecond) {
                isFastFling = true
            }
        } else if (rowsPerSecond < exitRowsPerSecond) {
            isFastFling = false
        }
        lastIndex = firstVisibleItemIndex
        lastTimeMillis = nowMillis
        return isFastFling
    }

    fun reset() {
        lastIndex = null
        lastTimeMillis = 0L
        isFastFling = false
    }

    private companion object {
        const val ENTER_ROWS_PER_SECOND = 28.0
        const val EXIT_ROWS_PER_SECOND = 18.0
        const val MIN_ENTER_ROWS = 3
    }
}

/**
 * Selects roughly 1 in [columns] - 1 tiles as live anchors during fast fling so the grid shows
 * sparse orientation photos evenly distributed across every column instead of a solid grey wall,
 * while keeping ~90% of tiles deferred.
 */
internal fun isFlingAnchorTile(gridIndex: Int, columns: Int): Boolean {
    if (gridIndex < 0) return false
    val stride = (columns - 1).coerceAtLeast(1)
    return gridIndex % stride == 0
}

@Composable
internal fun rememberMediaGridFastFling(gridState: LazyGridState, columns: Int): State<Boolean> {
    val fastFling = remember(gridState) { mutableStateOf(false) }
    val tracker = remember(gridState) { FastFlingTracker() }

    LaunchedEffect(gridState, columns) {
        snapshotFlow { gridState.isScrollInProgress }.collectLatest { scrolling ->
            if (!scrolling) {
                tracker.reset()
                fastFling.value = false
                return@collectLatest
            }
            snapshotFlow { gridState.firstVisibleItemIndex }.collectLatest { index ->
                val active = tracker.onScrollSample(
                    firstVisibleItemIndex = index,
                    columns = columns,
                    nowMillis = System.nanoTime() / 1_000_000L,
                )
                fastFling.value = active
                if (active) {
                    delay(FAST_FLING_SETTLE_DELAY_MILLIS)
                    tracker.reset()
                    fastFling.value = false
                }
            }
        }
    }

    return fastFling
}

private const val FAST_FLING_SETTLE_DELAY_MILLIS = 40L
