package com.syrok0010.nextgallery.feature.library

import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.MediaSourceKind
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.core.media.mediaIdentityCandidate
import com.syrok0010.nextgallery.core.media.remoteCopy
import com.syrok0010.nextgallery.core.network.memories.MemoriesPhotoDto
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.operation.OperationStatusSnapshot
import com.syrok0010.nextgallery.core.operation.OperationStatusSource
import com.syrok0010.nextgallery.core.ui.uiText
import com.syrok0010.nextgallery.feature.library.local.LocalMediaIndexProgress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Indexing state of the single device-wide MediaStore scan published alongside [MediaLibraryIndex.state]. */
internal data class LocalLibraryStatus(
    val hasAccess: Boolean = false,
    val loading: Boolean = false,
    val initial: Boolean = false,
    val progress: LocalMediaIndexProgress? = null,
    val failed: Boolean = false,
)

/**
 * Session-scoped catalog of known media objects keyed by [MediaId].
 *
 * Combines the reconciled library publication (device index + hydrated timeline days) with
 * remote copies observed in other collections (such as albums) so every feature can resolve
 * any visible [MediaId] and its merged copies from one place.
 */
internal class MediaLibraryIndex : OperationStatusSource {
    private data class Snapshot(
        val published: Map<MediaId, MediaItem> = emptyMap(),
        val favorites: Map<Long, Boolean> = emptyMap(),
        val observedRemote: Map<MediaId, MediaItem> = emptyMap(),
    ) {
        val items = mergeCatalog(published, observedRemote).withFavorites(favorites)
    }

    private var snapshot = Snapshot()
    private val mutableState = MutableStateFlow<Map<MediaId, MediaItem>>(emptyMap())
    private val mutableLocalStatus = MutableStateFlow(LocalLibraryStatus())
    private val mutableOperations = MutableStateFlow<List<OperationStatusSnapshot>>(emptyList())
    val state = mutableState.asStateFlow()
    val localStatus = mutableLocalStatus.asStateFlow()
    override val operations = mutableOperations.asStateFlow()

    operator fun get(mediaId: MediaId): MediaItem? = state.value[mediaId]

    fun findByRemoteFileId(fileId: Long): MediaItem? =
        state.value.values.firstOrNull { it.remoteFileId == fileId }

    internal fun publish(items: List<MediaItem>) =
        update {
            copy(published = items.associateBy { it.mediaId })
        }

    internal fun publishFavorites(values: Map<Long, Boolean>) = update { copy(favorites = values) }

    /** Apply indexed copies and flags without changing timeline membership or dates. */
    internal fun applyIndexedCopies(library: CanonicalMediaLibrary): CanonicalMediaLibrary {
        val current = synchronized(this) { snapshot }
        if (current.observedRemote.isEmpty() && current.favorites.isEmpty()) return library
        val items = library.items.map { item ->
            val indexed = current.items[item.mediaId] ?: return@map item
            val copies = indexed.assetRef as? MediaAssetRef.LocalFirst
            when {
                copies != null && item.assetRef == copies.local ->
                    item.copy(assetRef = copies, isFavorite = indexed.isFavorite)

                item.remoteFileId != null && item.remoteFileId == indexed.remoteFileId ->
                    item.withFavorite(indexed.isFavorite)

                else -> item
            }
        }
        return library.copy(items = items)
    }

    internal fun publishLocalStatus(status: LocalLibraryStatus) {
        mutableLocalStatus.value = status
    }

    internal fun publishLocalOperation(status: LocalLibraryStatus?) {
        mutableOperations.value = status?.toOperationSnapshots().orEmpty()
    }

    override fun consumeSucceeded() {}

    override fun consumeAll() {}

    /** A successful upload already identifies both copies, before Memories indexes the file. */
    @Synchronized
    internal fun recordUpload(uri: String, fileId: Long) {
        val local = state.value.values.firstOrNull { it.localCopy?.contentUri == uri } ?: return
        if (local.remoteFileId != null) return
        observeRemote(listOf(local.copy(assetRef = MediaAssetRef.MemoriesFile(fileId))))
    }

    /** Records remote copies loaded outside the timeline and merges them with known local copies. */
    internal fun observeRemote(items: Collection<MediaItem>) {
        val incoming = items.mapNotNull { item ->
            val remote = item.remoteCopy ?: return@mapNotNull null
            item.mediaId to if (item.assetRef == remote) item else item.copy(assetRef = remote)
        }
        if (incoming.isNotEmpty()) update { copy(observedRemote = observedRemote + incoming) }
    }

    /** Drops confirmed deleted cloud copies immediately without waiting for the next timeline refresh. */
    internal fun forgetRemote(fileIds: Set<Long>) {
        if (fileIds.isEmpty()) return
        update {
            copy(
                published = published.values
                    .mapNotNull { item ->
                        if (item.remoteFileId !in fileIds) {
                            item
                        } else {
                            item.localCopy?.let { item.copy(assetRef = it, isFavorite = false) }
                        }
                    }.associateBy { it.mediaId },
                observedRemote = observedRemote.filterValues { it.remoteFileId !in fileIds },
            )
        }
    }

    internal fun clear() {
        update { Snapshot() }
        mutableLocalStatus.value = LocalLibraryStatus()
        mutableOperations.value = emptyList()
    }

    @Synchronized
    private fun update(transform: Snapshot.() -> Snapshot) {
        snapshot = snapshot.transform()
        mutableState.value = snapshot.items
    }
}

private fun MediaItem.withFavorite(favorite: Boolean): MediaItem =
    if (favorite == isFavorite) this else copy(isFavorite = favorite)

private fun Map<MediaId, MediaItem>.withFavorites(
    favorites: Map<Long, Boolean>,
): Map<MediaId, MediaItem> {
    if (favorites.isEmpty()) return this
    return mapValues { (_, item) ->
        val favorite = favorites[item.remoteFileId] ?: return@mapValues item
        item.withFavorite(favorite)
    }
}

private fun mergeCatalog(
    published: Map<MediaId, MediaItem>,
    observedRemote: Map<MediaId, MediaItem>,
): Map<MediaId, MediaItem> {
    if (observedRemote.isEmpty()) return published
    val mergedRemote = observedRemote.mapValues { (id, remoteItem) ->
        val existing = published[id]
        when {
            existing == null -> remoteItem

            existing.remoteCopy != null -> existing

            existing.localCopy != null -> remoteItem.copy(
                assetRef = MediaAssetRef.LocalFirst(
                    requireNotNull(existing.localCopy),
                    requireNotNull(remoteItem.remoteCopy),
                ),
            )

            else -> remoteItem
        }
    }
    return published + mergedRemote
}

/** Resolves persistent [MediaId]s for Memories photos. */
internal suspend fun ingestRemotePhotos(
    photos: List<MemoriesPhotoDto>,
    identities: MediaIdentityRegistry,
): List<MediaItem> {
    if (photos.isEmpty()) return emptyList()
    val candidates = photos.distinctBy { it.fileid }.map { photo ->
        mediaIdentityCandidate(
            source = MediaSourceIdentity(MediaSourceKind.Memories, photo.fileid.toString()),
            auid = photo.auid,
            buid = photo.buid,
        )
    }
    val resolution = identities.resolve(candidates)
    return photos.map { photo ->
        photo.toMemoriesMediaItem(
            resolution.mediaIds.getValue(
                MediaSourceIdentity(MediaSourceKind.Memories, photo.fileid.toString()),
            ),
        )
    }
}

internal fun MemoriesPhotoDto.toMemoriesMediaItem(mediaId: MediaId): MediaItem {
    val isVideoValue = isVideo.asFlexibleBoolean() || mimetype?.startsWith("video/") == true
    return MediaItem(
        mediaId = mediaId,
        dayId = dayid,
        displayName = basename ?: "file-$fileid",
        mimeType = mimetype,
        width = w,
        height = h,
        etag = etag,
        indexedAtEpochSeconds = indexedAt,
        livePhotoId = liveid,
        auid = auid,
        buid = buid,
        sharedBy = sharedBy,
        takenAtEpochSeconds = epoch,
        isVideo = isVideoValue,
        videoDurationSeconds = videoDuration,
        isFavorite = isFavorite.asFlexibleBoolean(),
        isHidden = isHidden.asFlexibleBoolean(),
        assetRef = MediaAssetRef.MemoriesFile(photoFileId = fileid),
    )
}

private fun JsonElement?.asFlexibleBoolean(): Boolean {
    val primitive = this?.jsonPrimitive ?: return false
    return primitive.booleanOrNull
        ?: primitive.intOrNull?.let { it != 0 }
        ?: primitive.content.equals("true", ignoreCase = true) ||
        primitive.content == "1"
}

private fun LocalLibraryStatus.toOperationSnapshots(): List<OperationStatusSnapshot> {
    if (!hasAccess || !loading) return emptyList()
    val indexed = progress?.indexedCount ?: 0
    val total = progress?.totalCount ?: 0
    val fraction = if (total > 0) (indexed.toFloat() / total).coerceIn(0f, 1f) else null
    val title = if (progress != null) {
        uiText(R.string.local_indexing_initial_progress, indexed, total)
    } else {
        uiText(R.string.local_indexing_reindexing)
    }
    val details = if (initial) {
        listOf(
            uiText(R.string.local_indexing_one_time_note),
        )
    } else {
        emptyList()
    }
    return listOf(
        OperationStatusSnapshot(
            kind = OperationKind.LocalIndexing,
            title = title,
            details = details,
            running = true,
            progress = fraction,
            blocksLogout = false,
        ),
    )
}
