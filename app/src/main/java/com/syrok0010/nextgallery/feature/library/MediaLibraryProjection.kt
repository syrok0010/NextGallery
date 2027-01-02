package com.syrok0010.nextgallery.feature.library

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityBindings
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.core.media.remoteCopy
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentHashMapOf

/** Local slots keep their capture time until Memories supplies a slot for the cloud copy. */
internal data class TimelinePosition(val mediaId: MediaId, val dayId: Int, val takenAt: Long?) {
    constructor(item: MediaItem) : this(item.mediaId, item.dayId, item.takenAtEpochSeconds)
}

internal class MediaLibraryStructure(
    val timeline: List<TimelinePosition> = emptyList(),
    val byFileId: Map<Long, MediaId> = emptyMap(),
    val localItems: List<MediaItem> = emptyList(),
)

/** A publication has reference identity. Equality of large maps is never on the update path. */
internal class CanonicalMediaLibrary(
    val structure: MediaLibraryStructure = MediaLibraryStructure(),
    val byId: PersistentMap<MediaId, MediaItem> = persistentHashMapOf(),
) {
    val timeline get() = structure.timeline
    val byFileId get() = structure.byFileId
    val localItems get() = structure.localItems

    fun findByRemoteFileId(fileId: Long): MediaItem? = byFileId[fileId]?.let(byId::get)

    fun timelineItems(): List<MediaItem> = timeline.map { position ->
        val item = byId.getValue(position.mediaId)
        if (item.dayId == position.dayId && item.takenAtEpochSeconds == position.takenAt) item
        else item.copy(dayId = position.dayId, takenAtEpochSeconds = position.takenAt)
    }

    fun withMetadata(file: MediaItem): CanonicalMediaLibrary {
        val old = findByRemoteFileId(requireNotNull(file.remoteFileId)) ?: return this
        val updated = old.copy(etag = file.etag, isFavorite = file.isFavorite)
        return CanonicalMediaLibrary(structure, byId.put(old.mediaId, updated))
    }
}

/** Structural projection. Only the registry may assign or change a copy's MediaId. */
internal object MediaLibraryProjection {
    fun project(
        localItems: List<MediaItem>,
        files: Map<Long, MediaItem>,
        timelineIds: List<Long>,
        bindings: MediaIdentityBindings,
        previous: CanonicalMediaLibrary = CanonicalMediaLibrary(),
    ): CanonicalMediaLibrary {
        val local = localItems.mapNotNull(bindings::current)
        val known = local.associateByTo(persistentHashMapOf<MediaId, MediaItem>().builder()) { it.mediaId }
        val remote = buildMap {
            for ((fileId, copy) in files) {
                val item = bindings.current(copy) ?: continue
                val phone = known[item.mediaId]?.localCopy
                known[item.mediaId] = if (phone == null) item else item.copy(
                    assetRef = MediaAssetRef.LocalFirst(phone, requireNotNull(item.remoteCopy)),
                )
                put(fileId, item.mediaId)
            }
        }
        val slots = timelineIds.mapNotNull(remote::get)
        val slotted = slots.toHashSet()
        val timeline = buildList {
            for (id in slots) add(TimelinePosition(known.getValue(id)))
            for (item in local) if (item.mediaId !in slotted) add(TimelinePosition(item))
        }
        val sameSlots = timeline == previous.timeline && timeline.all { position ->
            val item = known[position.mediaId]
            val old = previous.byId[position.mediaId]
            item?.remoteFileId == old?.remoteFileId && (item?.localCopy == null) == (old?.localCopy == null)
        }
        val sameRemote = remote == previous.byFileId
        val projectedLocal = local.map { known.getValue(it.mediaId) }
        val sameLocal = projectedLocal.size == previous.localItems.size &&
            projectedLocal.indices.all { index ->
                val next = projectedLocal[index]
                val prev = previous.localItems[index]
                next.mediaId == prev.mediaId &&
                    next.dayId == prev.dayId &&
                    next.takenAtEpochSeconds == prev.takenAtEpochSeconds &&
                    next.isVideo == prev.isVideo &&
                    next.assetRef == prev.assetRef
            }
        val structure = if (sameSlots && sameRemote && sameLocal) {
            previous.structure
        } else {
            MediaLibraryStructure(
                timeline = if (sameSlots) previous.timeline else timeline,
                byFileId = if (sameRemote) previous.byFileId else remote,
                localItems = if (sameLocal) previous.localItems else projectedLocal,
            )
        }
        return CanonicalMediaLibrary(structure, known.build())
    }
}
