package com.syrok0010.nextgallery.feature.collection

import kotlin.math.roundToInt

internal sealed interface MediaGridItem {
    val key: String

    data class DayHeader(val dayId: Int) : MediaGridItem {
        override val key: String = "day-header:$dayId"
    }

    data class MonthHeader(val monthId: Int) : MediaGridItem {
        override val key: String = "month-header:$monthId"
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
    if (grouping == MediaGridGrouping.Years) {
        val result = mutableListOf<MediaGridItem>()
        var currentYear = dayIdToYear(first().dayId)
        var bucket = mutableListOf<IndexedValue<MediaSlot>>()

        fun flushYear() {
            if (bucket.isEmpty()) return
            result += MediaGridItem.YearHeader(currentYear)
            sampleEvenly(bucket, MaxSlotsPerYear).forEach { (slotIndex, slot) ->
                result += MediaGridItem.Slot(slotIndex = slotIndex, slot = slot)
            }
        }

        forEachIndexed { slotIndex, slot ->
            val year = dayIdToYear(slot.dayId)
            if (year != currentYear) {
                flushYear()
                currentYear = year
                bucket = mutableListOf()
            }
            bucket += IndexedValue(slotIndex, slot)
        }
        flushYear()
        return result
    }

    val result = mutableListOf<MediaGridItem>()
    var previousHeaderId: Int? = null

    forEachIndexed { slotIndex, slot ->
        when (grouping) {
            MediaGridGrouping.Days -> {
                if (slot.dayId != previousHeaderId) {
                    result += MediaGridItem.DayHeader(slot.dayId)
                    previousHeaderId = slot.dayId
                }
            }

            MediaGridGrouping.Months -> {
                val monthId = dayIdToMonthId(slot.dayId)
                if (monthId != previousHeaderId) {
                    result += MediaGridItem.MonthHeader(monthId)
                    previousHeaderId = monthId
                }
            }

            MediaGridGrouping.Years -> Unit
        }
        result += MediaGridItem.Slot(slotIndex = slotIndex, slot = slot)
    }

    return result
}

internal const val MaxSlotsPerYear = 120
