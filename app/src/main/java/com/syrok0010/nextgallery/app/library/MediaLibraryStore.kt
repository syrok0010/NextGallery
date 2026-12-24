package com.syrok0010.nextgallery.app.library

import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaIdentityBindings
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.operation.OperationStatusSnapshot
import com.syrok0010.nextgallery.core.operation.OperationStatusSource
import com.syrok0010.nextgallery.core.ui.uiText
import com.syrok0010.nextgallery.feature.library.AlbumFiles
import com.syrok0010.nextgallery.feature.library.CanonicalMediaLibrary
import com.syrok0010.nextgallery.feature.library.LocalLibraryStatus
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.library.MediaLibraryProjection
import com.syrok0010.nextgallery.feature.timeline.CloudCatalogState
import com.syrok0010.nextgallery.feature.timeline.TimelineSnapshot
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
) : MediaLibraryIndex, AlbumFiles, TimelineUpdates, OperationStatusSource {
    private val writer = Mutex()
    private var local = emptyList<MediaItem>()
    private var files = persistentHashMapOf<Long, MediaItem>()
    private val retained = mutableSetOf<Long>()
    private var appliedBindings = bindings.value
    private val mutableState = MutableStateFlow(MediaLibraryState())
    private val mutableLocalStatus = MutableStateFlow(LocalLibraryStatus())
    private val mutableOperations = MutableStateFlow<List<OperationStatusSnapshot>>(emptyList())
    val state = mutableState.asStateFlow()
    override val current get() = state.value.library
    override val changes = state.map { it.library }.distinctUntilChanged()
    override val structures = changes.distinctUntilChanged { a, b -> a.structure === b.structure }
    override val localStatus = mutableLocalStatus.asStateFlow()
    override val operations = mutableOperations.asStateFlow()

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

    override suspend fun refreshTimeline(snapshot: TimelineSnapshot, atStart: CanonicalMediaLibrary) =
        writeBatch { applyTimeline(cloudState.refresh(snapshot), snapshot.items, atStart) }

    override suspend fun loadDays(items: List<MediaItem>, dayIds: Set<Int>, atStart: CanonicalMediaLibrary) =
        writeBatch { applyTimeline(cloudState.loadDays(items, dayIds), items, atStart) }

    /** Do not let a read started before confirmation roll back the changed fields. */
    private fun incomingFiles(items: List<MediaItem>, atStart: CanonicalMediaLibrary): Map<Long, MediaItem> =
        items.associate { item ->
            val id = requireNotNull(item.remoteFileId)
            val known = files[id]
            val before = if (atStart !== current) atStart.findByRemoteFileId(id) else null
            val observed = if (known == null || before == null || known === before) item else item.copy(
                isFavorite = if (known.isFavorite != before.isFavorite) known.isFavorite else item.isFavorite,
                etag = if (known.etag != before.etag) known.etag else item.etag,
            )
            id to observed
        }

    private suspend fun applyTimeline(
        next: CloudCatalogState,
        items: List<MediaItem>,
        atStart: CanonicalMediaLibrary,
    ) {
        val timeline = requireNotNull(next.timeline)
        val incoming = incomingFiles(items, atStart)
        if (timeline === cloudState.timeline) {
            observe(incoming.filterKeys { it in timeline.membership }, next)
            return
        }
        // Losing a slot does not discard files known from albums and upload receipts.
        val known = persistentHashMapOf<Long, MediaItem>().builder()
        for (id in retained) known[id] = files.getValue(id)
        for (id in timeline.fileIds) known[id] = incoming[id] ?: files.getValue(id)
        rebuild(cloudFiles = known.build(), cloud = next)
    }

    override suspend fun observeAlbum(items: List<MediaItem>, atStart: CanonicalMediaLibrary) = writeBatch {
        val page = incomingFiles(items, atStart)
        val slots = cloudState.timeline?.membership.orEmpty()
        observe(page.filterKeys { it !in slots })
        retained.addAll(page.keys)
    }

    override suspend fun retainAlbumFiles(fileIds: Set<Long>): Set<Long> = writer.withLock {
        fileIds.filterTo(mutableSetOf(), files::containsKey).also(retained::addAll)
    }

    suspend fun recordUpload(uri: String, fileId: Long) = writeBatch {
        if (fileId !in files) {
            val phone = local.firstOrNull { it.localCopy?.contentUri == uri } ?: return@writeBatch
            val copy = phone.copy(assetRef = MediaAssetRef.MemoriesFile(fileId))
            rebuild(cloudFiles = files.put(fileId, copy))
        }
        retained.add(fileId)
    }

    override suspend fun removeCloudFiles(ids: Set<Long>) = writeBatch {
        val remaining = files.builder()
        ids.forEach(remaining::remove)
        rebuild(cloudFiles = remaining.build(), cloud = cloudState.withoutFiles(ids))
        retained.removeAll(ids)
    }

    /** Apply a confirmed change to the source file and the published record together. */
    suspend fun updateMetadata(fileId: Long, transform: (MediaItem) -> MediaItem) = writer.withLock {
        val old = files[fileId] ?: return@withLock
        val item = transform(old)
        require(old.copy(etag = item.etag, isFavorite = item.isFavorite) == item)
        if (item == old) return@withLock
        applyMetadata(files.put(fileId, item), current.withMetadata(item), cloudState)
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
        applyMetadata(sources, next, cloud)
    }

    private suspend fun applyMetadata(
        sources: PersistentMap<Long, MediaItem>,
        next: CanonicalMediaLibrary,
        cloud: CloudCatalogState,
    ) {
        if (bindings.value !== appliedBindings) {
            withContext(computation) { rebuild(cloudFiles = sources, cloud = cloud) }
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

    internal fun publishLocalOperation(status: LocalLibraryStatus?) {
        mutableOperations.value = status?.toOperationSnapshots().orEmpty()
    }

    override fun consumeSucceeded() {}

    override fun consumeAll() {}

    internal suspend fun clear() = writer.withLock {
        local = emptyList()
        files = persistentHashMapOf()
        retained.clear()
        mutableState.value = MediaLibraryState()
        mutableLocalStatus.value = LocalLibraryStatus()
        mutableOperations.value = emptyList()
    }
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
