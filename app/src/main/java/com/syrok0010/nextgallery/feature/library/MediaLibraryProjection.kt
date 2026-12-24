package com.syrok0010.nextgallery.feature.library

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityBindings
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.core.media.remoteCopy

internal data class CanonicalMediaLibrary(
    /** Materialized timeline items, including local slots with their original dates. */
    val items: List<MediaItem> = emptyList(),
    /** All known items, including files outside the loaded timeline. */
    val byId: Map<MediaId, MediaItem> = items.associateBy { it.mediaId },
    val byFileId: Map<Long, MediaItem> = buildMap {
        for (item in byId.values) item.remoteFileId?.let { put(it, item) }
    },
)

/** Joins copies by their registry IDs before applying timeline membership and dates. */
internal class MediaLibraryProjection {
    private var previousItems: List<MediaItem> = emptyList()

    fun project(
        localItems: List<MediaItem>,
        files: Map<Long, MediaItem>,
        timelineIds: List<Long>,
        bindings: MediaIdentityBindings,
    ): CanonicalMediaLibrary {
        val local = localItems.mapNotNull(bindings::current)
        val known = local.associateByTo(mutableMapOf()) { it.mediaId }
        val remote = buildMap {
            for ((fileId, copy) in files) {
                val item = bindings.current(copy) ?: continue
                val phone = known[item.mediaId]?.localCopy
                val canonical = if (phone == null) {
                    item
                } else {
                    item.copy(
                        assetRef = MediaAssetRef.LocalFirst(phone, requireNotNull(item.remoteCopy)),
                    )
                }
                known[item.mediaId] = canonical
                put(fileId, canonical)
            }
        }
        val slots = timelineIds.mapNotNull(remote::get)
        val slotted = slots.mapTo(HashSet()) { it.mediaId }
        val items = slots +
            local.mapNotNull { item ->
                if (item.mediaId in slotted) return@mapNotNull null
                val indexed = known.getValue(item.mediaId)
                // An album or upload can supply a cloud copy without moving the local slot.
                if (item === indexed) {
                    item
                } else {
                    indexed.copy(
                        dayId = item.dayId,
                        takenAtEpochSeconds = item.takenAtEpochSeconds,
                    )
                }
            }
        if (items != previousItems) previousItems = items
        return CanonicalMediaLibrary(previousItems, known, remote)
    }
}
