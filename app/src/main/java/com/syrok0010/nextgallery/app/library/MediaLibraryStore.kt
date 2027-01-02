package com.syrok0010.nextgallery.app.library

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaIdentityBindings
import com.syrok0010.nextgallery.core.media.MediaItem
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
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentHashMapOf
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
    private val bindings: StateFlow<MediaIdentityBindings> = MutableStateFlow(MediaIdentityBindings()),
    private val computation: CoroutineDispatcher = Dispatchers.Default,
) : MediaLibraryIndex, AlbumFiles, TimelineUpdates {
    private val writer = Mutex()
    private var local = emptyList<MediaItem>()
    private var files = persistentHashMapOf<Long, MediaItem>()
    private val albumRetained = mutableSetOf<Long>()
    private val pendingUploads = mutableSetOf<Long>()
    private var appliedBindings = bindings.value
    private val mutableState = MutableStateFlow(MediaLibraryState())
    private val mutableLocalStatus = MutableStateFlow(LocalLibraryStatus())
    val state = mutableState.asStateFlow()
    override val current get() = state.value.library
    override val changes = state.map { it.library }.distinctUntilChanged()
    override val structures = changes.distinctUntilChanged { a, b -> a.structure === b.structure }
    override val localStatus = mutableLocalStatus.asStateFlow()

    override val cloudState get() = state.value.cloud

    suspend fun observeBindings() {
        bindings.collect {
            writeBatch {
                if (bindings.value !== appliedBindings) rebuild()
            }
        }
    }

    private suspend fun writeBatch(block: suspend () -> Unit) {
        writer.withLock { withContext(computation) { block() } }
    }

    suspend fun replaceLocal(items: List<MediaItem>) = writeBatch {
        rebuild(localItems = items)
    }

    override suspend fun setDayStatus(loading: Set<Int>, failed: Set<Int>?) = writer.withLock {
        val cloud = cloudState.copy(loadingDayIds = loading, failedDayIds = failed ?: cloudState.failedDayIds)
        publish(MediaLibraryState(current, cloud))
    }

    override suspend fun restoreTimeline(snapshot: TimelineSnapshot) = writeBatch {
        if (cloudState.timeline != null) return@writeBatch
        // An album may have supplied newer data, including a different day, while Room was reading.
        val restored = if (files.isEmpty()) snapshot else TimelineSnapshotAssembler.assembleMaterialized(
            requireNotNull(snapshot.config),
            snapshot.items.map { files[it.remoteFileId] ?: it },
            snapshot.loadedDayIds,
        )
        applyTimeline(cloudState.refresh(restored), restored.items)
    }

    override suspend fun refreshTimeline(snapshot: TimelineSnapshot) = writeBatch {
        applyTimeline(cloudState.refresh(snapshot), snapshot.items)
    }

    override suspend fun loadDays(items: List<MediaItem>, dayIds: Set<Int>) = writeBatch {
        applyTimeline(cloudState.loadDays(items, dayIds), items)
    }

    private suspend fun applyTimeline(next: CloudCatalogState, items: List<MediaItem>) {
        val timeline = requireNotNull(next.timeline)
        val incoming = items.associateBy { requireNotNull(it.remoteFileId) }
        if (timeline === cloudState.timeline) {
            observe(incoming.filterKeys { it in timeline.membership }, next)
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

    override suspend fun observeAlbum(items: List<MediaItem>) = writeBatch {
        val page = items.associateBy { requireNotNull(it.remoteFileId) }
        val slots = cloudState.timeline?.membership.orEmpty()
        observe(page.filterKeys { it !in slots })
        albumRetained.addAll(page.keys)
    }

    override suspend fun retainAlbumFiles(fileIds: Set<Long>): Set<Long> = writer.withLock {
        fileIds.filterTo(mutableSetOf(), files::containsKey).also(albumRetained::addAll)
    }

    suspend fun recordUpload(uri: String, fileId: Long) = writeBatch {
        if (fileId !in files) {
            val phone = local.firstOrNull { it.localCopy?.contentUri == uri } ?: return@writeBatch
            val copy = phone.copy(assetRef = MediaAssetRef.MemoriesFile(fileId))
            rebuild(cloudFiles = files.put(fileId, copy))
        }
        if (fileId !in cloudState.timeline?.membership.orEmpty()) {
            pendingUploads.add(fileId)
        }
    }

    override suspend fun removeCloudFiles(ids: Set<Long>) = writeBatch {
        val remaining = files.builder()
        ids.forEach(remaining::remove)
        rebuild(cloudFiles = remaining.build(), cloud = cloudState.withoutFiles(ids))
        albumRetained.removeAll(ids)
        pendingUploads.removeAll(ids)
    }

    private suspend fun observe(incoming: Map<Long, MediaItem>, cloud: CloudCatalogState = cloudState) {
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
        if (bindings.value !== appliedBindings) {
            rebuild(cloudFiles = sources, cloud = cloud)
            return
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
        while (true) {
            val assignments = bindings.value
            val library = MediaLibraryProjection.project(
                localItems, cloudFiles, cloud.timeline?.fileIds.orEmpty(), assignments, current,
            )
            currentCoroutineContext().ensureActive()
            if (bindings.value !== assignments) continue
            local = localItems
            files = cloudFiles
            appliedBindings = assignments
            publish(MediaLibraryState(library, cloud))
            return
        }
    }

    private fun publish(publication: MediaLibraryState) {
        mutableState.value = publication
    }

    internal fun publishLocalStatus(status: LocalLibraryStatus) {
        mutableLocalStatus.value = status
    }

    internal suspend fun clear() = writer.withLock {
        local = emptyList()
        files = persistentHashMapOf()
        albumRetained.clear()
        pendingUploads.clear()
        mutableState.value = MediaLibraryState()
        mutableLocalStatus.value = LocalLibraryStatus()
    }
}
