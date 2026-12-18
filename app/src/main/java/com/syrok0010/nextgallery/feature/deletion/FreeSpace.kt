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

internal fun MediaItem.freeSpaceDateEpochSeconds(): Long? =
    takenAtEpochSeconds ?: localCopy?.modifiedAtEpochSeconds

internal fun sortFreeSpaceCandidates(
    items: Collection<MediaItem>,
    sort: FreeSpaceSort,
): List<MediaItem> =
    freeSpaceCandidates(items).sortedWith(
        when (sort) {
            FreeSpaceSort.SizeDescending ->
                compareByDescending<MediaItem> { it.localCopy?.sizeBytes ?: 0L }
                    .thenByDescending { it.freeSpaceDateEpochSeconds() ?: Long.MIN_VALUE }
                    .thenBy { it.mediaId.value }

            FreeSpaceSort.DateOldest ->
                compareBy<MediaItem> { it.freeSpaceDateEpochSeconds() ?: Long.MAX_VALUE }
                    .thenByDescending { it.localCopy?.sizeBytes ?: 0L }
                    .thenBy { it.mediaId.value }

            FreeSpaceSort.DateNewest ->
                compareByDescending<MediaItem> { it.freeSpaceDateEpochSeconds() ?: Long.MIN_VALUE }
                    .thenByDescending { it.localCopy?.sizeBytes ?: 0L }
                    .thenBy { it.mediaId.value }
        },
    )

internal fun freeSpaceDeleteChunks(
    items: Collection<MediaItem>,
    maxPerRequest: Int = MAX_DELETE_REQUEST,
): List<DeletionTargets> {
    require(maxPerRequest > 0) { "maxPerRequest must be positive" }
    return items
        .distinctBy(MediaItem::mediaId)
        .mapNotNull { item ->
            val local = item.localCopy ?: return@mapNotNull null
            val requestUri = mediaStoreItemUri(local.contentUri, item.isVideo)
            Triple(requestUri, local.contentUri, item.mediaId.value)
        }.chunked(maxPerRequest)
        .map { chunk ->
            DeletionTargets(
                contentUris = chunk.map { it.first },
                fileIds = emptyList(),
                phoneSources = chunk.associate { it.first to it.second },
                mediaIds = chunk.map { it.third },
            )
        }
}

internal const val MAX_DELETE_REQUEST = 2000
