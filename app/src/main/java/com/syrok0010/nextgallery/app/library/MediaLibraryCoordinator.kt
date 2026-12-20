package com.syrok0010.nextgallery.app.library

import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.feature.deletion.DeletionUpdates
import com.syrok0010.nextgallery.feature.library.CanonicalMediaLibrary
import com.syrok0010.nextgallery.feature.library.LocalLibraryStatus
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.library.local.LocalMediaIndexState
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionMode
import com.syrok0010.nextgallery.feature.library.local.LocalMediaSource
import com.syrok0010.nextgallery.feature.library.projectMediaLibrary
import com.syrok0010.nextgallery.feature.timeline.RemoteTimelineSource
import com.syrok0010.nextgallery.feature.timeline.TimelineSnapshot
import com.syrok0010.nextgallery.feature.timeline.TimelineWorkflow
import com.syrok0010.nextgallery.feature.timeline.TimelineWorkflowState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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
    private val credentials: AccountCredentials,
    private val remoteSource: RemoteTimelineSource,
    private val localMedia: LocalMediaSource,
    private val permissions: StateFlow<LocalMediaPermissionMode?>,
    private val updateAlbums: (Set<Long>) -> Unit,
) : DeletionUpdates {
    private val running = Mutex()
    private var remoteIndexer: TimelineWorkflow? = null
    private val localRefresh = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    suspend fun run(publish: suspend (LibraryPublication) -> Unit) {
        check(running.tryLock()) { "Library indexing already running" }
        try {
            coroutineScope {
                val remote = TimelineWorkflow(credentials, remoteSource, this)
                remoteIndexer = remote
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
                val remoteSnapshots = remote.state
                    .map { it.snapshot }
                    .distinctUntilChanged { a, b -> a === b }
                val localItems = localMedia
                    .updates(reconcileRequests = localRefresh, access = permissions)
                    .onEach { index.publishLocalStatus(it.toLibraryStatus()) }
                    .map { it.items }
                    .distinctUntilChanged { a, b -> a === b }
                val projected = combine(remoteSnapshots, localItems) { snapshot, items ->
                    snapshot to items
                }.mapLatest { (snapshot, items) ->
                    val library = projectMediaLibrary(items, snapshot?.items.orEmpty())
                    currentCoroutineContext().ensureActive()
                    if (remote.state.value.snapshot === snapshot) index.publish(library.items)
                    ProjectedLibrary(snapshot, library)
                }.flowOn(Dispatchers.Default)
                val visible = combine(projected, index.state) { projection, _ -> projection }
                    .mapLatest { projection ->
                        projection.copy(library = index.applyIndexedCopies(projection.library))
                    }.flowOn(Dispatchers.Default)
                combine(remote.state, visible) { remoteState, projected ->
                    if (remoteState.snapshot !== projected.snapshot) return@combine null
                    LibraryPublication(remoteState, projected.library)
                }.filterNotNull().collect(publish)
            }
        } finally {
            remoteIndexer = null
            index.clear()
            publish(LibraryPublication())
            running.unlock()
        }
    }

    override suspend fun removeLocalCopies(uris: Set<String>) = localMedia.removeLocalCopies(uris)

    override fun removeRemoteCopies(fileIds: Set<Long>) {
        index.forgetRemote(fileIds)
        remoteIndexer?.removeFiles(fileIds)
        updateAlbums(fileIds)
    }

    fun updateFavorites(fileIds: Set<Long>, favorite: Boolean) {
        remoteIndexer?.updateFavorites(fileIds, favorite)
        index.updateFavorites(fileIds, favorite)
    }

    fun refreshAll() {
        refreshRemote()
        refreshLocal()
    }

    fun refreshRemote() {
        remoteIndexer?.refresh()
    }

    override fun refreshLocal() {
        localRefresh.tryEmit(Unit)
    }

    fun requestDays(dayIds: List<Int>, debounced: Boolean = false) {
        remoteIndexer?.requestDays(dayIds, debounced)
    }
}

private data class ProjectedLibrary(
    val snapshot: TimelineSnapshot?,
    val library: CanonicalMediaLibrary,
)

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
    val remote: TimelineWorkflowState = TimelineWorkflowState(),
    val library: CanonicalMediaLibrary = CanonicalMediaLibrary(),
)
