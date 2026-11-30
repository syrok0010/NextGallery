package com.syrok0010.nextgallery.feature.collection

internal sealed interface MediaGridItem {
    val key: String

    data class DayHeader(val dayId: Int) : MediaGridItem {
        override val key: String = "day-header:$dayId"
    }

    data class MonthHeader(val monthId: Int) : MediaGridItem {
        override val key: String = "month-header:$monthId"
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
        }
        result += MediaGridItem.Slot(slotIndex = slotIndex, slot = slot)
    }

    return result
}
