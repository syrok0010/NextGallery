package com.syrok0010.nextgallery.app.library

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityChange
import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.feature.library.AlbumFiles
import com.syrok0010.nextgallery.feature.library.CanonicalMediaLibrary
import com.syrok0010.nextgallery.feature.library.LocalLibraryStatus
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.library.MediaLibraryProjection
import com.syrok0010.nextgallery.feature.timeline.CloudCatalogState
import com.syrok0010.nextgallery.feature.timeline.TimelineSnapshot
import com.syrok0010.nextgallery.feature.timeline.TimelineSnapshotAssembler
import com.syrok0010.nextgallery.feature.timeline.TimelineUpdates
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentHashMapOf
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class MediaLibraryState(
    val library: CanonicalMediaLibrary = CanonicalMediaLibrary(),
    val cloud: CloudCatalogState = CloudCatalogState(),
) {
    val timeline get() = cloud.timeline
    val loadingDayIds get() = cloud.loadingDayIds
    val failedDayIds get() = cloud.failedDayIds
}

/** One writer for source copies, their canonical records and the published timeline. */
internal class MediaLibraryStore(
    identities: MediaIdentityRegistry? = null,
    private val computation: CoroutineDispatcher = Dispatchers.Default,
) : MediaLibraryIndex,
    AlbumFiles,
    TimelineUpdates {
    private val writer = Mutex()
    private var local = emptyList<MediaItem>()
    private var files = persistentHashMapOf<Long, MediaItem>()
    private val albumRetained = mutableSetOf<Long>()
    private val pendingUploads = mutableSetOf<Long>()
    private val pendingChanges = ConcurrentLinkedQueue<MediaIdentityChange>()
    private val remappedIds = ConcurrentHashMap<MediaSourceIdentity, MediaId>()
    private val changeSignal = Channel<Unit>(Channel.CONFLATED)
    private val mutableState = MutableStateFlow(MediaLibraryState())
    private val mutableLocalStatus = MutableStateFlow(LocalLibraryStatus())
    val state = mutableState.asStateFlow()
    override val current get() = state.value.library
    override val changes = state.map { it.library }.distinctUntilChanged()
    override val structures = changes.distinctUntilChanged { a, b -> a.structure === b.structure }
    override val localStatus = mutableLocalStatus.asStateFlow()

    override val cloudState get() = state.value.cloud

    init {
        identities?.addChangeListener { change ->
            when (change) {
                is MediaIdentityChange.Linked -> remappedIds[change.source] = change.mediaId
                is MediaIdentityChange.Forgotten -> change.sources.forEach(remappedIds::remove)
            }
            pendingChanges.add(change)
            changeSignal.trySend(Unit)
        }
    }

    suspend fun observeIdentityChanges() {
        for (ignored in changeSignal) {
            writeBatch { mutated ->
                if (mutated) rebuild()
            }
        }
    }

    private suspend fun writeBatch(block: suspend (Boolean) -> Unit) {
        writer.withLock {
            withContext(computation) {
                val mutated = drainPendingChanges()
                block(mutated)
            }
        }
    }

    private fun drainPendingChanges(): Boolean {
        var mutated = false
        while (true) {
            val change = pendingChanges.poll() ?: break
            when (change) {
                is MediaIdentityChange.Linked -> when (val source = change.source) {
                    is MediaSourceIdentity.Local -> {
                        val index = local.indexOfFirst { it.localCopy?.contentUri == source.uri }
                        if (index >= 0 && local[index].mediaId != change.mediaId) {
                            local = local.toMutableList().apply {
                                this[index] = this[index].copy(mediaId = change.mediaId)
                            }
                            mutated = true
                        }
                    }

                    is MediaSourceIdentity.Remote -> {
                        val existing = files[source.fileId]
                        if (existing != null && existing.mediaId != change.mediaId) {
                            files = files.put(
                                source.fileId,
                                existing.copy(mediaId = change.mediaId),
                            )
                            mutated = true
                        }
                    }
                }

                is MediaIdentityChange.Forgotten -> {
                    val localUris = change.sources
                        .filterIsInstance<MediaSourceIdentity.Local>()
                        .mapTo(mutableSetOf()) { it.uri }
                    if (localUris.isNotEmpty()) {
                        val filtered = local.filterNot { it.localCopy?.contentUri in localUris }
                        if (filtered.size != local.size) {
                            local = filtered
                            mutated = true
                        }
                    }
                    val remoteIds = change.sources
                        .filterIsInstance<MediaSourceIdentity.Remote>()
                        .mapTo(mutableSetOf()) { it.fileId }
                    if (remoteIds.isNotEmpty()) {
                        val remaining = files.builder()
                        var removedAny = false
                        for (id in remoteIds) {
                            if (remaining.remove(id) != null) removedAny = true
                        }
                        if (removedAny) {
                            files = remaining.build()
                            albumRetained.removeAll(remoteIds)
                            pendingUploads.removeAll(remoteIds)
                            mutated = true
                        }
                    }
                }
            }
        }
        return mutated
    }

    private fun normalizeLocal(items: List<MediaItem>): List<MediaItem> {
        if (remappedIds.isEmpty()) return items
        return items.map { item ->
            val uri = item.localCopy?.contentUri ?: return@map item
            val remapped = remappedIds[MediaSourceIdentity.Local(uri)]
            if (remapped == null || remapped == item.mediaId) {
                item
            } else {
                item.copy(
                    mediaId = remapped,
                )
            }
        }
    }

    private fun normalizeRemote(item: MediaItem): MediaItem {
        if (remappedIds.isEmpty()) return item
        val fileId = item.remoteFileId ?: return item
        val remapped = remappedIds[MediaSourceIdentity.Remote(fileId)]
        return if (remapped == null || remapped == item.mediaId) {
            item
        } else {
            item.copy(
                mediaId = remapped,
            )
        }
    }

    suspend fun replaceLocal(items: List<MediaItem>) =
        writeBatch {
            rebuild(localItems = normalizeLocal(items))
        }

    override suspend fun setDayStatus(loading: Set<Int>, failed: Set<Int>?) =
        writer.withLock {
            val cloud = cloudState.copy(
                loadingDayIds = loading,
                failedDayIds = failed ?: cloudState.failedDayIds,
            )
            publish(MediaLibraryState(current, cloud))
        }

    override suspend fun restoreTimeline(snapshot: TimelineSnapshot) =
        writeBatch { mutated ->
            if (cloudState.timeline != null) {
                if (mutated) rebuild()
                return@writeBatch
            }
            // An album may have supplied newer data, including a different day, while Room was reading.
            val restored = if (files.isEmpty()) {
                snapshot
            } else {
                TimelineSnapshotAssembler.assembleMaterialized(
                    requireNotNull(snapshot.config),
                    snapshot.items.map { files[it.remoteFileId] ?: normalizeRemote(it) },
                    snapshot.loadedDayIds,
                )
            }
            applyTimeline(cloudState.refresh(restored), restored.items, forceRebuild = mutated)
        }

    override suspend fun refreshTimeline(snapshot: TimelineSnapshot) =
        writeBatch { mutated ->
            applyTimeline(cloudState.refresh(snapshot), snapshot.items, forceRebuild = mutated)
        }

    override suspend fun loadDays(items: List<MediaItem>, dayIds: Set<Int>) =
        writeBatch { mutated ->
            applyTimeline(cloudState.loadDays(items, dayIds), items, forceRebuild = mutated)
        }

    private suspend fun applyTimeline(
        next: CloudCatalogState,
        items: List<MediaItem>,
        forceRebuild: Boolean,
    ) {
        val timeline = requireNotNull(next.timeline)
        val incoming = items.associate { item ->
            val normalized = normalizeRemote(item)
            requireNotNull(normalized.remoteFileId) to normalized
        }
        if (timeline === cloudState.timeline) {
            observe(incoming.filterKeys { it in timeline.membership }, next, forceRebuild)
            return
        }
        // Losing a slot does not discard files known from albums or uploads not yet indexed by Memories.
        val known = persistentHashMapOf<Long, MediaItem>().builder()
        for (id in pendingUploads) known[id] = files.getValue(id)
        for (id in albumRetained) known[id] = files.getValue(id)
        for (id in timeline.fileIds) {
            pendingUploads.remove(id)
            known[id] = incoming[id] ?: files.getValue(id)
        }
        rebuild(cloudFiles = known.build(), cloud = next)
    }

    override suspend fun observeAlbum(items: List<MediaItem>) =
        writeBatch { mutated ->
            val page = items.associate { item ->
                val normalized = normalizeRemote(item)
                requireNotNull(normalized.remoteFileId) to normalized
            }
            val slots = cloudState.timeline?.membership.orEmpty()
            observe(page.filterKeys { it !in slots }, forceRebuild = mutated)
            albumRetained.addAll(page.keys)
        }

    override suspend fun retainAlbumFiles(fileIds: Set<Long>): Set<Long> =
        writer.withLock {
            fileIds.filterTo(mutableSetOf(), files::containsKey).also(albumRetained::addAll)
        }

    suspend fun recordUpload(uri: String, fileId: Long) =
        writeBatch { mutated ->
            if (fileId !in files) {
                val phone = local.firstOrNull { it.localCopy?.contentUri == uri } ?: run {
                    if (mutated) rebuild()
                    return@writeBatch
                }
                val copy = phone.copy(assetRef = MediaAssetRef.MemoriesFile(fileId))
                rebuild(cloudFiles = files.put(fileId, copy))
            } else if (mutated) {
                rebuild()
            }
            if (fileId !in cloudState.timeline?.membership.orEmpty()) {
                pendingUploads.add(fileId)
            }
        }

    override suspend fun removeCloudFiles(ids: Set<Long>) =
        writeBatch {
            val remaining = files.builder()
            ids.forEach(remaining::remove)
            rebuild(cloudFiles = remaining.build(), cloud = cloudState.withoutFiles(ids))
            albumRetained.removeAll(ids)
            pendingUploads.removeAll(ids)
        }

    private suspend fun observe(
        incoming: Map<Long, MediaItem>,
        cloud: CloudCatalogState = cloudState,
        forceRebuild: Boolean = false,
    ) {
        if (forceRebuild) {
            rebuild(cloudFiles = files.putAll(incoming), cloud = cloud)
            return
        }
        var next = current
        var sources = files
        for ((id, item) in incoming) {
            val old = files[id]
            if (old == item) continue
            if (old?.copy(etag = item.etag, isFavorite = item.isFavorite) != item) {
                rebuild(cloudFiles = files.putAll(incoming), cloud = cloud)
                return
            }
            sources = sources.put(id, item)
            next = next.withMetadata(item)
        }
        currentCoroutineContext().ensureActive()
        files = sources
        publish(MediaLibraryState(next, cloud))
    }

    /** Compute off main while holding the writer, never during network or MediaStore I/O. */
    private suspend fun rebuild(
        localItems: List<MediaItem> = local,
        cloudFiles: PersistentMap<Long, MediaItem> = files,
        cloud: CloudCatalogState = cloudState,
    ) {
        val library = MediaLibraryProjection.project(
            localItems,
            cloudFiles,
            cloud.timeline?.fileIds.orEmpty(),
            current,
        )
        currentCoroutineContext().ensureActive()
        local = localItems
        files = cloudFiles
        publish(MediaLibraryState(library, cloud))
    }

    private fun publish(publication: MediaLibraryState) {
        mutableState.value = publication
    }

    internal fun publishLocalStatus(status: LocalLibraryStatus) {
        mutableLocalStatus.value = status
    }

    internal suspend fun clear() =
        writer.withLock {
            local = emptyList()
            files = persistentHashMapOf()
            albumRetained.clear()
            pendingUploads.clear()
            pendingChanges.clear()
            remappedIds.clear()
            mutableState.value = MediaLibraryState()
            mutableLocalStatus.value = LocalLibraryStatus()
        }
}
