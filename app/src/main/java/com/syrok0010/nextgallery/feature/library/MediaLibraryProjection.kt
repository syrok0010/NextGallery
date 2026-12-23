package com.syrok0010.nextgallery.feature.library

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityCandidate
import com.syrok0010.nextgallery.core.media.MediaIdentityResolution
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.MediaSourceKind
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.core.media.mediaIdentityCandidate
import com.syrok0010.nextgallery.core.media.reconcileMediaIdentities
import com.syrok0010.nextgallery.core.media.remoteCopy

internal data class CanonicalMediaLibrary(
    /** Materialized timeline items, including local slots with their original dates. */
    val items: List<MediaItem> = emptyList(),
    /** All known items, including files outside the loaded timeline. */
    val byId: Map<MediaId, MediaItem> = items.associateBy { it.mediaId },
) {
    val byFileId: Map<Long, MediaItem> = buildMap {
        for (item in byId.values) item.remoteFileId?.let { put(it, item) }
    }
}

/**
 * A session reconciles all known copies together. Membership only controls which objects
 * supply timeline slots. Reuse matches for metadata changes such as a new ETag.
 */
internal class MediaLibraryProjection {
    private var previousLocal: List<MediaItem>? = null
    private var previousFiles: Map<Long, MediaItem> = emptyMap()
    private var remoteIds = emptyMap<Long, MediaId>()
    private var previousItems: List<MediaItem> = emptyList()

    fun project(
        localItems: List<MediaItem>,
        files: Map<Long, MediaItem>,
        timelineIds: List<Long>,
    ): CanonicalMediaLibrary {
        if (localItems !== previousLocal || !sameIdentities(files)) {
            val matches = reconcile(localItems, files.values)
            remoteIds = files.mapValues { (_, item) -> matches.mediaIds.getValue(item.sourceIdentity()) }
            previousLocal = localItems
        }
        previousFiles = files
        val known = localItems.associateByTo(mutableMapOf()) { it.mediaId }
        for ((fileId, item) in files) {
            val id = remoteIds.getValue(fileId)
            val phone = known[id]?.localCopy
            known[id] = when {
                phone != null -> item.copy(
                    mediaId = id,
                    assetRef = MediaAssetRef.LocalFirst(phone, requireNotNull(item.remoteCopy)),
                )
                id != item.mediaId -> item.copy(mediaId = id)
                else -> item
            }
        }
        val items = timelineItems(localItems, timelineIds, known)
        if (items != previousItems) previousItems = items
        return CanonicalMediaLibrary(previousItems, known)
    }

    private fun timelineItems(
        localItems: List<MediaItem>,
        timelineIds: List<Long>,
        known: Map<MediaId, MediaItem>,
    ): List<MediaItem> {
        val slots = timelineIds.map { known.getValue(remoteIds.getValue(it)) }
        val slotted = slots.mapTo(HashSet()) { it.mediaId }
        return slots + localItems.mapNotNull { item ->
            if (item.mediaId in slotted) return@mapNotNull null
            val indexed = known.getValue(item.mediaId)
            // An album or upload can supply a cloud copy without moving the local slot.
            if (item === indexed) item else indexed.copy(
                dayId = item.dayId,
                takenAtEpochSeconds = item.takenAtEpochSeconds,
            )
        }
    }

    private fun sameIdentities(files: Map<Long, MediaItem>): Boolean =
        files === previousFiles || files.size == previousFiles.size && files.all { (id, file) ->
            val old = previousFiles[id] ?: return@all false
            old === file || old.mediaId == file.mediaId && old.auid == file.auid && old.buid == file.buid
        }

    private fun reconcile(
        localItems: List<MediaItem>,
        remoteItems: Collection<MediaItem>,
    ): MediaIdentityResolution {
        val candidates = (localItems + remoteItems).map(MediaItem::identityCandidate)
        // IDs shared by a local and a remote copy already express a persistent exact link.
        // Reserve it before aliases from another local file can claim the remote copy.
        val linkedSources = candidates.groupBy { it.publishedMediaId }.values
            .filter { copies -> copies.map { it.source.source }.toSet().size > 1 }
            .flatten()
            .associate { it.source to checkNotNull(it.publishedMediaId) }
        return reconcileMediaIdentities(
            candidates = candidates,
            initialSourceMediaIds = linkedSources,
            initialAliasMediaIds = emptyMap(),
            initialLocalMediaIds = emptySet(),
            mediaIdFactory = { error("Media sources must resolve persistent MediaIds before projection") },
        ).resolution
    }
}

private fun MediaItem.identityCandidate(): MediaIdentityCandidate = mediaIdentityCandidate(
    source = sourceIdentity(),
    publishedMediaId = mediaId,
    auid = auid,
    buid = buid,
)

private fun MediaItem.sourceIdentity(): MediaSourceIdentity = when (val asset = assetRef) {
    is MediaAssetRef.LocalContent -> MediaSourceIdentity(MediaSourceKind.Local, asset.contentUri)
    is MediaAssetRef.MemoriesFile -> MediaSourceIdentity(MediaSourceKind.Memories, asset.photoFileId.toString())
    is MediaAssetRef.LocalFirst -> error("Canonical media objects are not source copies")
}
