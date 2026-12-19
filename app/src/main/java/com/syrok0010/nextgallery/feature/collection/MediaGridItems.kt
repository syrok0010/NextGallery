package com.syrok0010.nextgallery.feature.collection

import java.time.YearMonth

internal sealed interface MediaGridItem {
    val key: String

    data class DayHeader(val dayId: Int) : MediaGridItem {
        override val key: String = "day-header:$dayId"
    }

    data class MonthHeader(val month: YearMonth) : MediaGridItem {
        override val key: String = "month-header:$month"
    }

    data class Slot(val slotIndex: Int, val slot: MediaSlot) : MediaGridItem {
        override val key: String = slot.mediaItem
            ?.let { "media:${it.mediaId.value}" }
            ?: "slot:${slot.key.dayId}:${slot.key.indexInDay}"
    }
}

internal fun List<MediaSlot>.toMediaGridItems(
    grouping: MediaGridGrouping = MediaGridGrouping.Days,
): List<MediaGridItem> {
    if (isEmpty()) return emptyList()
    val indexed = withIndex()
    return when (grouping) {
        MediaGridGrouping.None -> indexed.map { (slotIndex, slot) ->
            MediaGridItem.Slot(slotIndex = slotIndex, slot = slot)
        }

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
    }
}
