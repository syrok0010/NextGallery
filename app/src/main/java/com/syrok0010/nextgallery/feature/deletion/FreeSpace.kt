package com.syrok0010.nextgallery.feature.deletion

import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.core.media.remoteCopy

/** The order in which the free-space screen presents confirmed local/cloud pairs. */
internal enum class FreeSpaceSort {
    SizeDescending,
    DateOldest,
    DateNewest,
}

internal data class FreeSpaceSelection(val items: List<MediaItem>) {
    val count: Int get() = items.size
    val sizeBytes: Long get() = items.sumOf { it.localCopy?.sizeBytes ?: 0L }
    val mediaIds: Set<MediaId> get() = items.mapTo(linkedSetOf(), MediaItem::mediaId)
}

/** Only a local copy with a confirmed Memories copy can be safely offered here. */
internal fun freeSpaceCandidates(items: Collection<MediaItem>): List<MediaItem> =
    items.filter { it.localCopy != null && it.remoteCopy != null }

internal fun sortFreeSpaceCandidates(
    items: Collection<MediaItem>,
    sort: FreeSpaceSort,
): List<MediaItem> {
    val largestFirst = compareByDescending<MediaItem> { it.localCopy?.sizeBytes }
    val newestFirst = compareByDescending<MediaItem> { it.dayId }
        .thenByDescending { it.takenAtEpochSeconds }
    val order = when (sort) {
        FreeSpaceSort.SizeDescending -> largestFirst.then(newestFirst)

        FreeSpaceSort.DateNewest -> newestFirst.then(largestFirst)

        FreeSpaceSort.DateOldest -> compareBy<MediaItem> { it.dayId }
            .thenBy(nullsLast(), MediaItem::takenAtEpochSeconds)
            .then(largestFirst)
    }
    return freeSpaceCandidates(items).sortedWith(order.thenBy { it.mediaId.value })
}

internal fun freeSpaceDeleteChunks(
    items: Collection<MediaItem>,
    maxPerRequest: Int = MAX_MEDIASTORE_REQUEST,
): List<DeletionTargets> {
    require(maxPerRequest > 0) { "maxPerRequest must be positive" }
    return freeSpaceCandidates(items)
        .distinctBy(MediaItem::mediaId)
        .chunked(maxPerRequest)
        .map { chunk ->
            checkNotNull(
                DeletionPreparation.of(chunk),
            ).confirm(DeletionScope.PhoneOnly, cloudAllowed = false)
        }
}
