package com.syrok0010.nextgallery.feature.collection

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.toIntRect
import com.syrok0010.nextgallery.core.media.MediaId
import kotlin.math.abs
import kotlin.math.hypot

/**
 * A grid item the lazy grid has measured on screen: its [key], its [index] in the list the grid
 * measured, which may be an earlier one, and its [bounds] from the top of the screen.
 */
internal data class MeasuredGridItem(val key: String, val index: Int, val bounds: IntRect)

/** A media tile under the finger. */
internal data class MediaGridTile(val key: String, val mediaId: MediaId)

/**
 * Where the lazy grid scrolls so that it shows [mediaId], or the top of the list when null, with
 * its top [scrollOffsetPx] above the top of the screen.
 */
internal data class MediaScrollRestoration(
    val mediaId: MediaId?,
    val gridIndex: Int,
    val scrollOffsetPx: Int,
)

/** How far down the list the screen is, and the day at its top. */
internal data class MediaScrollPosition(val dayId: Int?, val fraction: Float)

/** The slot anchored under the user's fingers and its top offset in viewport pixels. */
internal data class MediaGridZoomAnchor(val slotIndex: Int, val viewportTopPx: Int)

/**
 * The media grid as it is shown: the list of [slots] and what the lazy grid has [measured] of it.
 *
 * Answers about the screen are given in objects and days. Grid indexes come out only as places for
 * the lazy grid to scroll to. For a frame after the list changes, the measurement still describes
 * the earlier list; only keys mean the same in both, so during that frame the answers describe
 * what is still drawn.
 */
internal class MediaGridLayout(
    private val slots: List<MediaSlot>,
    val grouping: MediaGridGrouping = MediaGridGrouping.Days,
    private val measured: () -> List<MeasuredGridItem>,
) {
    /** What the lazy grid draws, in order: a header before every day or month, then its slots. */
    val items: List<MediaGridItem> = slots.toMediaGridItems(grouping)
    private val gridIndexes: Map<String, Int> =
        items.withIndex().associate { (index, item) -> item.key to index }
    private val slotGridIndexes: List<Int> =
        items.indices.filter { items[it] is MediaGridItem.Slot }

    /** Slots from the first visible to the last; null while nothing measured is in the list. */
    fun visibleSlots(): IntRange? {
        val indexes = measuredSlots().map { it.slotIndex }
        val first = indexes.minOrNull() ?: return null
        return first..indexes.max()
    }

    /** Up to [limit] media items after [slotIndex] in timeline order matching [predicate]. */
    fun mediaAfter(
        slotIndex: Int,
        limit: Int,
        predicate: (MediaSlot) -> Boolean = { true },
        scanLimit: Int = Int.MAX_VALUE,
    ): List<MediaId> =
        if (slots.isEmpty() || scanLimit <= 0) {
            emptyList()
        } else {
            val start = (slotIndex + 1).coerceAtLeast(0)
            val end = (start.toLong() + scanLimit - 1)
                .coerceAtMost(
                    slots.lastIndex.toLong(),
                ).toInt()
            mediaIn(start..end, limit, predicate)
        }

    /** Up to [limit] media items before [slotIndex] in reverse timeline order matching [predicate]. */
    fun mediaBefore(
        slotIndex: Int,
        limit: Int,
        predicate: (MediaSlot) -> Boolean = { true },
        scanLimit: Int = Int.MAX_VALUE,
    ): List<MediaId> =
        if (slots.isEmpty() || scanLimit <= 0) {
            emptyList()
        } else {
            val start = (slotIndex - 1).coerceAtMost(slots.lastIndex)
            val end = (start.toLong() - scanLimit + 1).coerceAtLeast(0).toInt()
            mediaIn(start downTo end, limit, predicate)
        }

    private fun mediaIn(
        range: IntProgression,
        limit: Int,
        predicate: (MediaSlot) -> Boolean,
    ): List<MediaId> {
        if (limit <= 0 || slots.isEmpty()) return emptyList()
        val result = ArrayList<MediaId>(limit.coerceAtMost(slots.size))
        for (index in range) {
            if (result.size >= limit) break
            val slot = slots[index]
            val id = slot.mediaId ?: continue
            if (predicate(slot)) result += id
        }
        return result
    }

    /**
     * Resolves the visible slot anchored at ([focalXPx], [focalYPx]) (or the top-most visible slot
     * when scrolled to the top of the timeline or when coordinates are null), along with its
     * current top offset in viewport pixels so pinch zoom starts without jumping.
     */
    fun anchorAt(focalYPx: Float?, focalXPx: Float? = null): MediaGridZoomAnchor? {
        val shown = measured()
        val visible = shown.mapNotNull { measuredItem ->
            val slot = gridIndexes[measuredItem.key]?.let(items::get) as? MediaGridItem.Slot
                ?: return@mapNotNull null
            slot to measuredItem.bounds
        }
        if (visible.isEmpty()) return null
        val firstKey = items.firstOrNull()?.key
        val atTimelineTop = firstKey != null &&
            shown.any {
                it.key == firstKey && it.bounds.top >= 0
            }
        val chosen = when {
            focalYPx == null || atTimelineTop -> visible.minBy { it.first.slotIndex }

            focalXPx != null -> visible.firstOrNull { (_, bounds) ->
                focalXPx >= bounds.left &&
                    focalXPx <= bounds.right &&
                    focalYPx >= bounds.top &&
                    focalYPx <= bounds.bottom
            } ?: visible.minBy { (_, bounds) ->
                hypot(
                    (bounds.left + bounds.right) * 0.5f - focalXPx,
                    (bounds.top + bounds.bottom) * 0.5f - focalYPx,
                )
            }

            else -> visible.firstOrNull { (_, bounds) ->
                focalYPx >= bounds.top && focalYPx <= bounds.bottom
            } ?: visible.minBy { (_, bounds) ->
                abs((bounds.top + bounds.bottom) * 0.5f - focalYPx)
            }
        }
        return MediaGridZoomAnchor(
            slotIndex = chosen.first.slotIndex,
            viewportTopPx = chosen.second.top,
        )
    }

    /** Measured height of a visible section header in pixels, respecting system font scale. */
    fun measuredHeaderHeightPx(): Float? =
        measured().firstNotNullOfOrNull { measuredItem ->
            val item = gridIndexes[measuredItem.key]?.let(items::get)
            val isHeader = item is MediaGridItem.DayHeader || item is MediaGridItem.MonthHeader
            measuredItem.bounds.height.takeIf { isHeader && it > 0 }?.toFloat()
        }

    fun scrollPosition(): MediaScrollPosition {
        val top = measuredSlots().minByOrNull { it.slotIndex }
        val fraction = if (top == null || slots.size <= 1) {
            0f
        } else {
            top.slotIndex.toFloat() / (slots.size - 1)
        }
        return MediaScrollPosition(top?.slot?.dayId, fraction.coerceIn(0f, 1f))
    }

    /** The day [fraction] of the way down the list. */
    fun dayAt(fraction: Float): Int? = slots.getOrNull(slotAt(fraction))?.dayId

    /** Where the lazy grid scrolls to show the slot [fraction] of the way down. */
    fun gridIndexAt(fraction: Float): Int? = slotGridIndexes.getOrNull(slotAt(fraction))

    /** Where the lazy grid scrolls to show [mediaId]; null when the list does not hold it. */
    fun gridIndexOf(mediaId: MediaId): Int? = gridIndexes["media:${mediaId.value}"]

    /** Index of [mediaId] in the full timeline slots; null when this layout does not hold it. */
    fun slotIndexOf(mediaId: MediaId): Int? =
        (gridIndexOf(mediaId)?.let(items::get) as? MediaGridItem.Slot)?.slotIndex

    /** Resolves [mediaId]'s slot index and current top offset in viewport pixels (0 if unmeasured). */
    fun anchorFor(mediaId: MediaId): MediaGridZoomAnchor? {
        val slotIndex = slotIndexOf(mediaId) ?: return null
        val key = "media:${mediaId.value}"
        val topPx = measured().firstOrNull { it.key == key }?.bounds?.top ?: 0
        return MediaGridZoomAnchor(slotIndex = slotIndex, viewportTopPx = topPx)
    }

    /**
     * Where the lazy grid scrolls so that [anchor] stays at its [MediaGridZoomAnchor.viewportTopPx],
     * or includes its leading section header when anchored at the top of the viewport.
     */
    fun scrollTargetFor(anchor: MediaGridZoomAnchor): Pair<Int, Int> {
        if (items.isEmpty()) return 0 to 0
        val itemIndex = items.indexOfFirst { item ->
            item is MediaGridItem.Slot && item.slotIndex >= anchor.slotIndex
        }
        if (itemIndex < 0) return 0 to 0
        return if (anchor.viewportTopPx == 0) {
            includeLeadingHeader(itemIndex) to 0
        } else {
            itemIndex to -anchor.viewportTopPx
        }
    }

    private fun includeLeadingHeader(itemIndex: Int): Int {
        if (itemIndex <= 0) return 0
        return when (items[itemIndex - 1]) {
            is MediaGridItem.DayHeader,
            is MediaGridItem.MonthHeader,
            -> itemIndex - 1

            is MediaGridItem.Slot -> itemIndex
        }
    }

    /**
     * The media tile under [point]. Unless [exact], over a header, a gap or the empty end of a row
     * the last tile before the point in reading order stands in, so a drag follows the finger
     * without jumps.
     */
    fun tileAt(point: IntOffset, exact: Boolean): MediaGridTile? {
        val tiles = measured().mapNotNull { measuredItem ->
            val item = gridIndexes[measuredItem.key]?.let(items::get) as? MediaGridItem.Slot
            val mediaId = item?.slot?.mediaId ?: return@mapNotNull null
            measuredItem.bounds to MediaGridTile(measuredItem.key, mediaId)
        }
        tiles.firstOrNull { (bounds, _) -> bounds.contains(point) }?.let { return it.second }
        if (exact) return null
        val before = tiles.lastOrNull { (bounds, _) ->
            bounds.top <= point.y && (bounds.bottom <= point.y || bounds.left <= point.x)
        }
        return (before ?: tiles.firstOrNull())?.second
    }

    /** Objects from tile [fromKey] to tile [toKey] in reading order; null when one is gone. */
    fun mediaIdsBetween(fromKey: String, toKey: String): Set<MediaId>? {
        val from = gridIndexes[fromKey] ?: return null
        val to = gridIndexes[toKey] ?: return null
        return items
            .subList(minOf(from, to), maxOf(from, to) + 1)
            .mapNotNullTo(HashSet()) { (it as? MediaGridItem.Slot)?.slot?.mediaId }
    }

    /** Whether the lazy grid has measured this list yet, not an earlier one. */
    fun isMeasured(): Boolean = measured().all { items.getOrNull(it.index)?.key == it.key }

    /**
     * Where the lazy grid scrolls to keep the screen as it was in [previous], the list it last
     * measured: the object at the top at the same height, or, when it is gone, the object nearest
     * to it in time (or nearest by slot index for ungrouped grids). At the very top of the list
     * the screen stays at the top.
     */
    fun restorationFrom(previous: MediaGridLayout): MediaScrollRestoration? {
        val shown = previous.measured()
        val first = previous.items.firstOrNull()?.key
        if (shown.any { it.key == first && it.bounds.top >= 0 }) {
            return MediaScrollRestoration(mediaId = null, gridIndex = 0, scrollOffsetPx = 0)
        }
        val (anchorItem, top) = shown.firstNotNullOfOrNull { measuredItem ->
            previous.mediaSlotItemAt(measuredItem.key)?.let { it to measuredItem.bounds.top }
        } ?: return null
        val anchor = anchorItem.slot
        val candidates = items.withIndex().mapNotNull { (index, item) ->
            (item as? MediaGridItem.Slot)?.takeIf { it.slot.mediaId != null }?.let { index to it }
        }
        val (gridIndex, target) = candidates.firstOrNull {
            it.second.slot.mediaId == anchor.mediaId
        }
            ?: if (grouping == MediaGridGrouping.None) {
                candidates.minByOrNull { abs(it.second.slotIndex - anchorItem.slotIndex) }
            } else {
                candidates.minByOrNull { abs(it.second.slot.canonicalTime - anchor.canonicalTime) }
            }
            ?: return null
        return MediaScrollRestoration(target.slot.mediaId, gridIndex, scrollOffsetPx = -top)
    }

    private fun mediaSlotItemAt(key: String): MediaGridItem.Slot? =
        (
            gridIndexes[key]?.let(
                items::get,
            ) as? MediaGridItem.Slot
            )?.takeIf { it.slot.mediaId != null }

    private fun measuredSlots(): List<MediaGridItem.Slot> =
        measured().mapNotNull { gridIndexes[it.key]?.let(items::get) as? MediaGridItem.Slot }

    private fun slotAt(fraction: Float): Int =
        ((slots.size - 1) * fraction.coerceIn(0f, 1f)).toInt()
}

/** What [this] grid has measured; read inside a snapshot observer, it follows scrolling. */
internal fun LazyGridState.measuredItems(): List<MeasuredGridItem> =
    layoutInfo.visibleItemsInfo.map {
        // The grid has no padding above, so its offsets start at the top of the screen.
        MeasuredGridItem(it.key as String, it.index, it.size.toIntRect().translate(it.offset))
    }

/** When the object was taken; an object without a time counts from the start of its day. */
private val MediaSlot.canonicalTime: Long
    get() = takenAtEpochSeconds ?: (dayId.toLong() * SECONDS_PER_DAY)

private const val SECONDS_PER_DAY = 86_400L
