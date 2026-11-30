package com.syrok0010.nextgallery.feature.collection

import java.time.YearMonth
import kotlin.math.roundToInt

internal sealed interface MediaGridItem {
    val key: String

    data class DayHeader(val dayId: Int) : MediaGridItem {
        override val key: String = "day-header:$dayId"
    }

    data class MonthHeader(val month: YearMonth) : MediaGridItem {
        override val key: String = "month-header:$month"
    }

    data class YearHeader(val year: Int) : MediaGridItem {
        override val key: String = "year-header:$year"
    }

    data class Slot(val slotIndex: Int, val slot: MediaSlot) : MediaGridItem {
        override val key: String = slot.mediaItem
            ?.let { "media:${it.mediaId.value}" }
            ?: "slot:${slot.key.dayId}:${slot.key.indexInDay}"
    }
}

internal fun <T> sampleEvenly(items: List<T>, maxCount: Int): List<T> {
    if (items.size <= maxCount || maxCount <= 0) return items
    if (maxCount == 1) return listOf(items.first())
    val lastIndex = items.lastIndex
    return List(maxCount) { i ->
        val index = ((i.toDouble() * lastIndex) / (maxCount - 1)).roundToInt().coerceIn(
            0,
            lastIndex,
        )
        items[index]
    }
}

internal fun List<MediaSlot>.toMediaGridItems(
    grouping: MediaGridGrouping = MediaGridGrouping.Days,
): List<MediaGridItem> {
    if (isEmpty()) return emptyList()
    val indexed = withIndex()
    return when (grouping) {
        MediaGridGrouping.Days -> buildList {
            indexed.groupBy { it.value.dayId }.forEach { (dayId, daySlots) ->
                add(MediaGridItem.DayHeader(dayId))
                daySlots.forEach { (slotIndex, slot) ->
                    add(MediaGridItem.Slot(slotIndex = slotIndex, slot = slot))
                }
            }
        }

        MediaGridGrouping.Months -> buildList {
            indexed
                .groupBy { dayIdToYearMonth(it.value.dayId) }
                .forEach { (month, monthSlots) ->
                    add(MediaGridItem.MonthHeader(month))
                    monthSlots.forEach { (slotIndex, slot) ->
                        add(MediaGridItem.Slot(slotIndex = slotIndex, slot = slot))
                    }
                }
        }

        MediaGridGrouping.Years -> buildList {
            indexed.groupBy { dayIdToYear(it.value.dayId) }.forEach { (year, yearSlots) ->
                add(MediaGridItem.YearHeader(year))
                sampleEvenly(yearSlots, MaxSlotsPerYear).forEach { (slotIndex, slot) ->
                    add(MediaGridItem.Slot(slotIndex = slotIndex, slot = slot))
                }
            }
        }
    }
}

internal const val MaxSlotsPerYear = 120
