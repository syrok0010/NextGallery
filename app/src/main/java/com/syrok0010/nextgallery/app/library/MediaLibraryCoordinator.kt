package com.syrok0010.nextgallery.app.library

import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.feature.deletion.DeletionUpdates
import com.syrok0010.nextgallery.feature.library.LocalLibraryStatus
import com.syrok0010.nextgallery.feature.library.MediaLibraryProjection
import com.syrok0010.nextgallery.feature.library.local.LocalMediaIndexState
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionMode
import com.syrok0010.nextgallery.feature.library.local.LocalMediaSource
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
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/** Owns a session's indexers and publishes their reconciled canonical media identities. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class MediaLibraryCoordinator(
    private val store: MediaLibraryStore,
    private val cloud: CloudCatalog,
    private val localMedia: LocalMediaSource,
    private val identities: MediaIdentityRegistry,
    private val permissions: StateFlow<LocalMediaPermissionMode?>,
    private val updateAlbums: (Set<Long>) -> Unit,
) : DeletionUpdates {
    private val running = Mutex()
    private val localRefresh = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    suspend fun run() {
        check(running.tryLock()) { "Library indexing already running" }
        try {
            coroutineScope {
                launch {
                    val operationVisible = store.localStatus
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
                    combine(store.localStatus, operationVisible) { status, visible ->
                        status.takeIf { visible }
                    }.collect(store::publishLocalOperation)
                }
                val localItems = localMedia
                    .updates(reconcileRequests = localRefresh, access = permissions)
                    .onEach { store.publishLocalStatus(it.toLibraryStatus()) }
                    .map { it.items }
                    .distinctUntilChanged { a, b -> a === b }
                val projection = MediaLibraryProjection()
                val media = cloud.state.distinctUntilChanged(CloudCatalogState::sameMedia)
                val projected = combine(
                    media,
                    localItems,
                    identities.bindings,
                ) { remote, items, bindings ->
                    val library = projection.project(
                        items,
                        remote.files.byFileId,
                        remote.timeline?.fileIds.orEmpty(),
                        bindings,
                    )
                    Triple(remote, bindings, library)
                }.flowOn(Dispatchers.Default)
                combine(cloud.state, projected) { remote, (source, bindings, library) ->
                    if (bindings !== identities.bindings.value) return@combine null
                    if (!remote.sameMedia(source)) return@combine null
                    if (!remote.sameMedia(cloud.state.value)) return@combine null
                    MediaLibraryState(
                        library,
                        remote.timeline,
                        remote.loadingDayIds,
                        remote.failedDayIds,
                    )
                }.filterNotNull().collect(store::publish)
            }
        } finally {
            store.clear()
            running.unlock()
        }
    }

    override suspend fun removeLocalCopies(uris: Set<String>) = localMedia.removeLocalCopies(uris)

    override fun removeRemoteCopies(fileIds: Set<Long>) {
        cloud.removeFiles(fileIds)
        updateAlbums(fileIds)
    }

    fun recordUpload(uri: String, fileId: Long) {
        val local = store.current.byId.values.firstOrNull {
            it.localCopy?.contentUri == uri
        } ?: return
        cloud.recordUpload(local, fileId)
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
