package com.syrok0010.nextgallery.feature.albums

import androidx.annotation.MainThread
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.operation.OperationStatusSource
import com.syrok0010.nextgallery.core.operation.OperationSummary
import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.core.transfer.EnqueueResult
import com.syrok0010.nextgallery.feature.collection.toMediaSlots
import com.syrok0010.nextgallery.feature.library.AlbumFiles
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.upload.UploadAlbum
import com.syrok0010.nextgallery.feature.upload.UploadedFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Owns session-scoped album catalog, loaded remote album contents cache, and confirmed album mutations.
 * Device folders are projected directly from [library] without running a second MediaStore scan.
 * Synchronous commands run on main, as does [scope]; upload workers enter it through [addUploaded].
 */
internal class Albums(
    private val credentials: AccountCredentials,
    private val remote: RemoteAlbums,
    private val library: MediaLibraryIndex,
    private val scope: CoroutineScope,
    private val enqueueUploads: suspend (Collection<MediaId>, UploadAlbum) -> EnqueueResult,
    private val files: AlbumFiles,
    private val refreshLocal: () -> Unit = {},
) : OperationStatusSource {
    private val mutations = Mutex()
    private val catalogRefreshes = MutableStateFlow(0)
    private val remoteCatalog = MutableStateFlow(AlbumSourceState())
    private val entries = mutableMapOf<AlbumLocation.Remote, Entry>()
    private val additionState = MutableStateFlow<AlbumAdditionState>(AlbumAdditionState.Idle)
    private var additionJob: Job? = null
    private val removalState = MutableStateFlow<AlbumRemovalState>(AlbumRemovalState.Idle)
    private var removalJob: Job? = null

    private val folders = library.structures
        .map { localAlbumSummaries(it.byId.values) }
        .flowOn(Dispatchers.Default)

    private val remoteSummaries = combine(remoteCatalog, library.changes) { current, known ->
        val albums = current.items.map { album ->
            val cover = album.cover as? AlbumCover.Remote ?: return@map album
            val file = known.findByRemoteFileId(cover.fileId) ?: return@map album
            if (cover.etag == file.etag) album else album.copy(cover = cover.copy(etag = file.etag))
        }
        current.copy(items = albums)
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    val catalog = combine(
        remoteSummaries,
        folders,
        library.localStatus,
    ) { remote, folders, status ->
        val local = if (!status.hasAccess) {
            AlbumSourceState()
        } else {
            AlbumSourceState(
                items = folders,
                loading = status.loading,
                failed = status.failed,
            )
        }
        AlbumsUiState(remote, local, status.hasAccess)
    }.stateIn(scope, SharingStarted.Eagerly, AlbumsUiState())
    val state: StateFlow<AlbumsUiState> get() = catalog
    val additions = additionState.asStateFlow()
    val removals = removalState.asStateFlow()
    val adding: StateFlow<Boolean> = additionState
        .map { it is AlbumAdditionState.Running }
        .stateIn(scope, SharingStarted.Eagerly, false)
    val removing: StateFlow<Boolean> = removalState
        .map { it is AlbumRemovalState.Running }
        .stateIn(scope, SharingStarted.Eagerly, false)
    override val operations: StateFlow<List<OperationSummary>> = combine(
        additionState.map(::albumOperationSummaries),
        removalState.map(::removalOperationSummaries),
    ) { add, remove -> add + remove }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    private data class Membership(
        val fileIds: List<Long> = emptyList(),
        val total: Int = fileIds.size,
        val loading: Boolean = false,
        val failed: Boolean = false,
    )

    private class Entry {
        val state = MutableStateFlow(Membership(loading = true))
        var loaded = false
        var stale = false
        var job: Job? = null
        var generation = 0L
    }

    init {
        scope.launch {
            catalogRefreshes.collectLatest { loadRemoteCatalog() }
        }
    }

    @MainThread
    fun observeContents(location: AlbumLocation): Flow<AlbumContentsState> =
        when (location) {
            is AlbumLocation.Folder -> combine(
                library.structures,
                library.localStatus,
            ) { known, status ->
                if (!status.hasAccess) {
                    AlbumContentsState(permissionRequired = true)
                } else {
                    val items = folderItems(known.byId.values, location)
                    AlbumContentsState(
                        slots = items.toMediaSlots(),
                        total = items.size,
                        loaded = items.size,
                        loading = status.loading,
                        failed = status.failed,
                    )
                }
            }

            is AlbumLocation.Remote -> flow {
                val entry = entry(location)
                if ((!entry.loaded || entry.stale) && entry.job?.isActive != true) {
                    load(location, entry)
                }
                emitAll(
                    combine(entry.state, library.structures) { current, known ->
                        // An album page can arrive before its copies are available to selection actions.
                        val members = current.fileIds.mapNotNull(known::findByRemoteFileId)
                        AlbumContentsState(
                            slots = members.toMediaSlots(),
                            total = current.total,
                            loaded = current.fileIds.size,
                            loading = current.loading || members.size < current.fileIds.size,
                            failed = current.failed,
                        )
                    },
                )
            }
        }

    @MainThread
    fun canModify(location: AlbumLocation): Boolean =
        location is AlbumLocation.Remote && AlbumAddress.of(location)?.owner == credentials.userId

    fun writableAlbums(state: AlbumsUiState): List<AlbumSummary> =
        writableAlbums(state.remote.items, credentials.userId)

    @MainThread
    fun refreshCatalog() {
        refreshRemoteCatalog()
        refreshLocal()
    }

    private fun refreshRemoteCatalog() {
        catalogRefreshes.update { it + 1 }
    }

    @MainThread
    fun refresh(location: AlbumLocation) {
        when (location) {
            is AlbumLocation.Folder -> refreshLocal()
            is AlbumLocation.Remote -> entries[location]?.let { load(location, it) }
        }
    }

    /** Resolves selected [mediaIds] into an addition plan before opening the album picker. */
    @MainThread
    fun prepareAddition(mediaIds: Collection<MediaId>): AlbumAdditionPreparation? =
        AlbumAdditionPreparation.of(mediaIds.distinct().mapNotNull(library.current.byId::get))

    @MainThread
    fun add(target: AlbumTarget, addition: AlbumAdditionPreparation): Boolean {
        if (additionJob?.isActive == true) return false
        additionState.value = AlbumAdditionState.Running(target.name, addition.cloudMediaIds)
        additionJob = scope.launch {
            mutations.withLock { additionState.value = performAddition(target, addition) }
        }
        return true
    }

    @MainThread
    fun removeMembers(
        location: AlbumLocation.Remote,
        name: String,
        mediaIds: Collection<MediaId>,
    ): Boolean {
        val address = AlbumAddress
            .of(
                location,
            )?.takeIf { it.owner == credentials.userId } ?: return false
        if (removalJob?.isActive == true) return false
        val known = library.current.byId
        val members = mediaIds.distinct().mapNotNull { mediaId ->
            known[mediaId]?.remoteFileId?.let {
                AlbumAdditionPreparation.CloudMember(
                    mediaId,
                    it,
                )
            }
        }
        if (members.isEmpty()) return false
        val fileIds = members.mapTo(LinkedHashSet()) { it.fileId }
        removalState.value = AlbumRemovalState.Running(
            name,
            members.mapTo(LinkedHashSet()) { it.mediaId },
        )
        removalJob = scope.launch {
            mutations.withLock {
                val result = try {
                    val batch = remote.remove(address, fileIds)
                    applyRemoved(location, batch.removedIds)
                    batch.summary
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    AlbumRemovalResult(0, fileIds.size)
                }
                removalState.value = AlbumRemovalState.Done(name, result)
            }
        }
        return true
    }

    /** Drops cloud files confirmed deleted from cached remote albums and refreshes catalog counts. */
    @MainThread
    fun removeRemoteCopies(fileIds: Set<Long>) {
        if (fileIds.isEmpty()) return
        entries.forEach { (location, entry) ->
            if (entry.state.value.fileIds.any { it in fileIds }) {
                applyRemoved(location, fileIds)
            } else if (entry.job?.isActive == true) {
                // A later batch from an older response may still contain the deleted file.
                load(location, entry)
            } else if (!entry.loaded) {
                entry.stale = true
            }
        }
        refreshRemoteCatalog()
    }

    /** Worker entry point. Replay checks exact membership before COPY and never repeats the upload. */
    suspend fun addUploaded(target: UploadAlbum, file: UploadedFile, recovered: Boolean): Boolean =
        withContext(scope.coroutineContext.minusKey(Job)) {
            mutations.withLock {
                require(
                    target.owner == credentials.userId,
                ) { "Only owned albums support additions" }
                val album = AlbumAddress(target.owner, target.name)
                val accepted = if (recovered) {
                    remote.containsFile(album, file.fileId) ||
                        remote.addFile(file.path, album) == AlbumCopyOutcome.Added
                } else {
                    remote.addFile(file.path, album) != AlbumCopyOutcome.Failed
                }
                if (accepted) {
                    val id = file.fileId
                    if (id == null) {
                        invalidateOrRefresh(album.toLocation())
                    } else {
                        applyAdded(album.toLocation(), setOf(id))
                    }
                }
                accepted
            }
        }

    @MainThread
    override fun consumeSucceeded() {
        if ((additionState.value as? AlbumAdditionState.Done)?.result?.failed == 0) {
            additionState.value = AlbumAdditionState.Idle
        }
        if ((removalState.value as? AlbumRemovalState.Done)?.result?.failed == 0) {
            removalState.value = AlbumRemovalState.Idle
        }
    }

    @MainThread
    override fun consumeAll() {
        if (additionState.value !is AlbumAdditionState.Running) {
            additionState.value = AlbumAdditionState.Idle
        }
        if (removalState.value !is AlbumRemovalState.Running) {
            removalState.value = AlbumRemovalState.Idle
        }
    }

    private suspend fun performAddition(
        target: AlbumTarget,
        addition: AlbumAdditionPreparation,
    ): AlbumAdditionState =
        try {
            val location = when (target) {
                is AlbumTarget.Existing -> target.location

                is AlbumTarget.New ->
                    remote
                        .create(
                            target.name.trim(),
                        ).also { refreshRemoteCatalog() }
            }
            val address = AlbumAddress.of(location)
            if (address == null || address.owner != credentials.userId) {
                AlbumAdditionState.Failed(target.name, AlbumAdditionFailure.NotWritable)
            } else {
                val queued = enqueue(addition.uploads, UploadAlbum(address.owner, address.name))
                val result = remote.add(address, addition.fileIds)
                applyAdded(location, result.presentIds)
                AlbumAdditionState.Done(target.name, result.summary, queued)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: UploadEnqueueRejected) {
            AlbumAdditionState.Failed(target.name, AlbumAdditionFailure.QueueStorage)
        } catch (_: AlbumAlreadyExistsException) {
            AlbumAdditionState.Failed(target.name, AlbumAdditionFailure.AlbumExists)
        } catch (_: Exception) {
            AlbumAdditionState.Failed(target.name, AlbumAdditionFailure.Network)
        }

    private suspend fun enqueue(ids: Collection<MediaId>, album: UploadAlbum): Int =
        if (ids.isEmpty()) {
            0
        } else {
            when (val result = enqueueUploads(ids, album)) {
                is EnqueueResult.Accepted -> result.count
                EnqueueResult.NothingToTransfer -> 0
                EnqueueResult.Rejected -> throw UploadEnqueueRejected()
            }
        }

    private suspend fun applyAdded(location: AlbumLocation.Remote, ids: Set<Long>) {
        if (ids.isEmpty()) return
        val entry = entries[location]
        if (entry == null) {
            refreshRemoteCatalog()
            return
        }
        entry.job?.cancel()
        val generation = ++entry.generation
        val resolved = files.retainAlbumFiles(ids)
        if (generation != entry.generation) return
        val merged = (entry.state.value.fileIds + resolved).distinct()
        val complete = entry.loaded && resolved.size == ids.size
        entry.state.value = entry.state.value.copy(
            fileIds = merged,
            total = if (entry.loaded) merged.size else maxOf(entry.state.value.total, merged.size),
            loading = false,
        )
        if (complete) {
            updateCatalogSummary(location, merged)
        } else {
            entry.stale = true
            refreshRemoteCatalog()
            if (entry.state.subscriptionCount.value > 0) load(location, entry)
        }
    }

    private fun applyRemoved(location: AlbumLocation.Remote, ids: Set<Long>) {
        if (ids.isEmpty()) return
        val entry = entries[location]
        if (entry == null) {
            refreshRemoteCatalog()
            return
        }
        entry.job?.cancel()
        entry.generation++
        val remaining = entry.state.value.fileIds - ids
        val removedCount = entry.state.value.fileIds.size - remaining.size
        entry.state.value = entry.state.value.copy(
            fileIds = remaining,
            total = if (entry.loaded) {
                remaining.size
            } else {
                (entry.state.value.total - removedCount)
                    .coerceAtLeast(
                        remaining.size,
                    )
            },
            loading = false,
        )
        if (entry.loaded) {
            updateCatalogSummary(location, remaining)
        } else {
            entry.stale = true
            refreshRemoteCatalog()
        }
    }

    private fun invalidateOrRefresh(location: AlbumLocation.Remote) {
        val entry = entries[location]
        if (entry != null) {
            entry.stale = true
            if (entry.state.subscriptionCount.value > 0) load(location, entry)
        }
        refreshRemoteCatalog()
    }

    private fun entry(location: AlbumLocation.Remote): Entry =
        entries.getOrPut(location) { Entry() }

    private fun load(location: AlbumLocation.Remote, entry: Entry) {
        entry.job?.cancel()
        val generation = ++entry.generation
        val hadItems = entry.loaded || entry.state.value.fileIds.isNotEmpty()
        entry.state.value = entry.state.value.copy(
            loading = true,
            failed = false,
        )
        val stream = remote.loadContents(location)
        entry.job = scope.launch {
            try {
                val received = linkedSetOf<Long>()
                stream.collect { batch ->
                    if (entry.generation != generation) return@collect
                    files.observeAlbum(batch.items)
                    if (entry.generation != generation) return@collect
                    batch.items.mapTo(received) { requireNotNull(it.remoteFileId) }
                    if (!hadItems) {
                        entry.state.value = Membership(
                            fileIds = received.toList(),
                            total = maxOf(batch.total, received.size),
                            loading = true,
                        )
                    }
                }
                if (entry.generation == generation) {
                    entry.loaded = true
                    entry.stale = false
                    val latest = received.toList()
                    entry.state.value = Membership(latest)
                    updateCatalogSummary(location, latest)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (entry.generation == generation) {
                    entry.state.value = entry.state.value.copy(loading = false, failed = true)
                }
            }
        }
    }

    private fun updateCatalogSummary(location: AlbumLocation.Remote, fileIds: List<Long>) {
        remoteCatalog.update { current ->
            val updated = current.items.map { album ->
                if (album.location == location) album.withContents(fileIds) else album
            }
            current.copy(items = updated)
        }
    }

    private suspend fun loadRemoteCatalog() {
        remoteCatalog.update { it.copy(loading = true, failed = false) }
        try {
            val result = remote.loadCatalog()
            val synced = result.albums.map { album ->
                val location = album.location as? AlbumLocation.Remote ?: return@map album
                val cached = entries[location]?.takeIf {
                    it.loaded && !it.stale
                } ?: return@map album
                album.withContents(cached.state.value.fileIds)
            }
            remoteCatalog.value = AlbumSourceState(synced, supported = result.supported)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            remoteCatalog.update { it.copy(loading = false, failed = true) }
        }
    }

    private fun AlbumSummary.withContents(fileIds: List<Long>): AlbumSummary {
        val previous = cover as? AlbumCover.Remote
        val id = previous?.fileId?.takeIf { it in fileIds } ?: fileIds.firstOrNull()
        val next = id?.let {
            previous?.takeIf { it.fileId == id } ?: AlbumCover.Remote(it, null)
        }
        return copy(count = fileIds.size, cover = next)
    }
}

private class UploadEnqueueRejected : Exception()
