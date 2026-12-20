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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
 * Album and upload observations enrich local slots without moving them. Operations see cloud
 * metadata even for copies with no slot. Only the timeline determines remote membership.
 */
internal fun CanonicalMediaLibrary.withObservedCopies(
    observed: Collection<MediaItem>,
): CanonicalMediaLibrary {
    if (observed.isEmpty()) return this
    val known = byId.toMutableMap()
    var enriched = false
    for (remote in observed) {
        val existing = known[remote.mediaId]
        if (existing?.remoteCopy != null) continue
        val local = existing?.localCopy
        if (local == null) {
            known[remote.mediaId] = remote
        } else {
            enriched = true
            known[remote.mediaId] = remote.copy(
                assetRef = MediaAssetRef.LocalFirst(local, requireNotNull(remote.remoteCopy)),
            )
        }
    }
    if (!enriched) return copy(byId = known)
    val timeline = items.map { item ->
        val indexed = known.getValue(item.mediaId)
        if (indexed === item) item else item.copy(
            assetRef = indexed.assetRef,
            isFavorite = indexed.isFavorite,
        )
    }
    return copy(items = timeline, byId = known)
}

/** Reconciles source copies into canonical media objects without knowing any UI collection. */
internal suspend fun projectMediaLibrary(
    localItems: List<MediaItem>,
    remoteItems: List<MediaItem>,
    computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
): CanonicalMediaLibrary = withContext(computationDispatcher) {
        val candidates = (localItems + remoteItems).map(MediaItem::identityCandidate)
        // IDs shared by a local and a remote copy already express a persistent exact link.
        // Reserve it before aliases from another local file can claim the remote copy.
        val linkedSources = candidates.groupBy { it.publishedMediaId }.values
            .filter { copies -> copies.map { it.source.source }.toSet().size > 1 }
            .flatten()
            .associate { it.source to checkNotNull(it.publishedMediaId) }
        val identity = reconcileMediaIdentities(
            candidates = candidates,
            initialSourceMediaIds = linkedSources,
            initialAliasMediaIds = emptyMap(),
            initialLocalMediaIds = emptySet(),
            mediaIdFactory = { error("Media sources must resolve persistent MediaIds before projection") },
        ).resolution
        val resolvedLocal = localItems.map { it.withResolvedIdentity(identity) }
        val resolvedRemote = remoteItems.map { it.withResolvedIdentity(identity) }
        val localByMediaId = resolvedLocal.associateBy(MediaItem::mediaId)
        val remoteMediaIds = resolvedRemote.mapTo(mutableSetOf(), MediaItem::mediaId)
        val canonicalRemote = resolvedRemote.map { remote ->
            val local = localByMediaId[remote.mediaId] ?: return@map remote
            remote.copy(
                assetRef = MediaAssetRef.LocalFirst(
                    local = requireNotNull(local.localCopy),
                    remote = requireNotNull(remote.remoteCopy),
                ),
            )
        }
        val localOnly = resolvedLocal.filterNot { it.mediaId in remoteMediaIds }
        CanonicalMediaLibrary(
            items = canonicalRemote + localOnly,
        )
}

private fun MediaItem.identityCandidate(): MediaIdentityCandidate = mediaIdentityCandidate(
    source = sourceIdentity(),
    publishedMediaId = mediaId,
    auid = auid,
    buid = buid,
)

private fun MediaItem.withResolvedIdentity(resolution: MediaIdentityResolution): MediaItem =
    copy(mediaId = checkNotNull(resolution.mediaIds[sourceIdentity()]))

private fun MediaItem.sourceIdentity(): MediaSourceIdentity = when (val asset = assetRef) {
    is MediaAssetRef.LocalContent -> MediaSourceIdentity(MediaSourceKind.Local, asset.contentUri)
    is MediaAssetRef.MemoriesFile -> MediaSourceIdentity(MediaSourceKind.Memories, asset.photoFileId.toString())
    is MediaAssetRef.LocalFirst -> error("Canonical media objects are not source copies")
}
