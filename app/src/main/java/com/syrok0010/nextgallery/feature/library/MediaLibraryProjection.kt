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
)

/** A publication has reference identity. Equality of large maps is never on the update path. */
internal class CanonicalMediaLibrary(
    val structure: MediaLibraryStructure = MediaLibraryStructure(),
    val byId: PersistentMap<MediaId, MediaItem> = persistentHashMapOf(),
) {
    val timeline get() = structure.timeline
    val byFileId get() = structure.byFileId

    fun findByRemoteFileId(fileId: Long): MediaItem? = byFileId[fileId]?.let(byId::get)

    fun timelineItems(): List<MediaItem> = timeline.map { position ->
        val item = byId.getValue(position.mediaId)
        if (item.dayId == position.dayId && item.takenAtEpochSeconds == position.takenAt) item
        else item.copy(dayId = position.dayId, takenAtEpochSeconds = position.takenAt)
    }

    fun withMetadata(files: CloudFiles, changed: Set<Long>): CanonicalMediaLibrary {
        var next = byId
        for (fileId in changed) {
            val old = findByRemoteFileId(fileId) ?: continue
            val file = files.byFileId.getValue(fileId)
            if (old.etag != file.etag || old.isFavorite != file.isFavorite) {
                next = next.put(old.mediaId, old.copy(etag = file.etag, isFavorite = file.isFavorite))
            }
        }
        return if (next === byId) this else CanonicalMediaLibrary(structure, next)
    }
}

internal class MediaLibraryProjection {
    private var previousLocal: List<MediaItem>? = null
    private var previousBindings: MediaIdentityBindings? = null
    private var previousTimeline: List<Long>? = null
    private var previousFiles = CloudFiles(emptyMap())
    private var previous = CanonicalMediaLibrary()

    fun project(
        localItems: List<MediaItem>,
        files: CloudFiles,
        timelineIds: List<Long>,
        bindings: MediaIdentityBindings,
    ): CanonicalMediaLibrary {
        val changed = if (localItems === previousLocal && bindings === previousBindings &&
            timelineIds === previousTimeline
        ) files.changesSince(previousFiles) else null
        previous = if (changed != null) {
            previous.withMetadata(files, changed)
        } else {
            rebuild(localItems, files, timelineIds, bindings)
        }
        previousLocal = localItems
        previousBindings = bindings
        previousTimeline = timelineIds
        previousFiles = files
        return previous
    }

    private fun rebuild(
        localItems: List<MediaItem>,
        files: CloudFiles,
        timelineIds: List<Long>,
        bindings: MediaIdentityBindings,
    ): CanonicalMediaLibrary {
        val local = localItems.mapNotNull(bindings::current)
        val known = local.associateByTo(persistentHashMapOf<MediaId, MediaItem>().builder()) { it.mediaId }
        val remote = buildMap {
            for ((fileId, copy) in files.byFileId) {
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
        val positions = if (sameSlots) previous.timeline else timeline
        return CanonicalMediaLibrary(MediaLibraryStructure(positions, remote), known.build())
    }
}
