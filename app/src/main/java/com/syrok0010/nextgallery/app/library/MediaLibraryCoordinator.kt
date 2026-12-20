package com.syrok0010.nextgallery.app.library

import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.feature.deletion.DeletionUpdates
import com.syrok0010.nextgallery.feature.library.CanonicalMediaLibrary
import com.syrok0010.nextgallery.feature.library.LocalLibraryStatus
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.library.local.LocalMediaIndexState
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionMode
import com.syrok0010.nextgallery.feature.library.local.LocalMediaSource
import com.syrok0010.nextgallery.feature.library.projectMediaLibrary
import com.syrok0010.nextgallery.feature.library.withObservedCopies
import com.syrok0010.nextgallery.feature.timeline.CloudCatalog
import com.syrok0010.nextgallery.feature.timeline.CloudCatalogState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/** Owns a session's indexers and publishes their reconciled canonical media identities. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class MediaLibraryCoordinator(
    private val index: MediaLibraryIndex,
    private val cloud: CloudCatalog,
    private val localMedia: LocalMediaSource,
    private val permissions: StateFlow<LocalMediaPermissionMode?>,
    private val updateAlbums: (Set<Long>) -> Unit,
) : DeletionUpdates {
    private val running = Mutex()
    private val localRefresh = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    suspend fun run(publish: suspend (LibraryPublication) -> Unit) {
        check(running.tryLock()) { "Library indexing already running" }
        try {
            coroutineScope {
                launch {
                    val operationVisible = index.localStatus
                        .map { it.operationVisibility() }
                        .distinctUntilChanged()
                        .transformLatest { visibility ->
                            when (visibility) {
                                LocalOperationVisibility.Hidden -> emit(false)

                                LocalOperationVisibility.Immediate -> emit(true)

                                LocalOperationVisibility.Delayed -> {
                                    emit(false)
                                    delay(REINDEX_PILL_DELAY_MILLIS)
                                    emit(true)
                                }
                            }
                        }
                    combine(index.localStatus, operationVisible) { status, visible ->
                        status.takeIf { visible }
                    }.collect(index::publishLocalOperation)
                }
                val localItems = localMedia
                    .updates(reconcileRequests = localRefresh, access = permissions)
                    .onEach { index.publishLocalStatus(it.toLibraryStatus()) }
                    .map { it.items }
                    .distinctUntilChanged { a, b -> a === b }
                // Resolving identity is expensive. Album pages and loading status do not change it.
                val snapshots = cloud.state
                    .map { it.snapshot }
                    .distinctUntilChanged { a, b -> a === b }
                val base = combine(snapshots, localItems) { snapshot, items -> snapshot to items }
                    .mapLatest { (snapshot, items) ->
                        snapshot to projectMediaLibrary(items, snapshot?.items.orEmpty())
                    }.flowOn(Dispatchers.Default)
                val media = cloud.state.distinctUntilChanged(CloudCatalogState::sameMedia)
                val projected = combine(media, base) { remote, (snapshot, library) ->
                    if (remote.snapshot !== snapshot) return@combine null
                    LibraryPublication(remote, library.withObservedCopies(remote.observed.values))
                }.filterNotNull().flowOn(Dispatchers.Default)
                combine(cloud.state, projected) { remote, publication ->
                    if (!remote.sameMedia(publication.remote)) return@combine null
                    publication.copy(remote = remote)
                }.filterNotNull().collect { publication ->
                    if (cloud.state.value.sameMedia(publication.remote)) {
                        index.publish(publication.library.byId)
                        publish(publication)
                    }
                }
            }
        } finally {
            index.clear()
            publish(LibraryPublication())
            running.unlock()
        }
    }

    override suspend fun removeLocalCopies(uris: Set<String>) = localMedia.removeLocalCopies(uris)

    override fun removeRemoteCopies(fileIds: Set<Long>) {
        cloud.removeFiles(fileIds)
        updateAlbums(fileIds)
    }

    fun recordUpload(uri: String, fileId: Long) {
        val local = index.state.value.values.firstOrNull {
            it.localCopy?.contentUri == uri
        } ?: return
        if (local.remoteFileId == null) cloud.recordUpload(local, fileId)
    }

    fun refreshAll() {
        refreshRemote()
        refreshLocal()
    }

    fun refreshRemote() {
        cloud.refresh()
    }

    override fun refreshLocal() {
        localRefresh.tryEmit(Unit)
    }

    fun requestDays(dayIds: List<Int>, debounced: Boolean = false) {
        cloud.requestDays(dayIds, debounced)
    }
}

private fun LocalMediaIndexState.toLibraryStatus(): LocalLibraryStatus =
    if (!hasAccess) {
        LocalLibraryStatus()
    } else {
        LocalLibraryStatus(
            hasAccess = true,
            loading = progress != null || (!failure && processed == null),
            initial = initial,
            progress = progress,
            failed = failure,
        )
    }

private enum class LocalOperationVisibility { Hidden, Immediate, Delayed }

private fun LocalLibraryStatus.operationVisibility(): LocalOperationVisibility =
    when {
        !hasAccess || !loading -> LocalOperationVisibility.Hidden
        initial -> LocalOperationVisibility.Immediate
        else -> LocalOperationVisibility.Delayed
    }

private const val REINDEX_PILL_DELAY_MILLIS = 600L

internal data class LibraryPublication(
    val remote: CloudCatalogState = CloudCatalogState(),
    val library: CanonicalMediaLibrary = CanonicalMediaLibrary(),
)
