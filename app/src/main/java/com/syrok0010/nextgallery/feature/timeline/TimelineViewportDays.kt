package com.syrok0010.nextgallery.feature.timeline

import com.syrok0010.nextgallery.feature.collection.MediaSlot

/** Translate displayed coordinates before crossing the remote loading seam. */
internal fun List<MediaSlot>.daysForSlots(range: IntRange): List<Int> {
    val start = (range.first - 12).coerceAtLeast(0)
    val end = (range.last + 12).coerceAtMost(lastIndex)
    if (start > end) return emptyList()
    return subList(start, end + 1).map { it.dayId }.distinct()
}
