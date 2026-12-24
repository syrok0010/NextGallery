package com.syrok0010.nextgallery.app.library

import com.syrok0010.nextgallery.feature.deletion.DeletionUpdates
import com.syrok0010.nextgallery.feature.library.LocalLibraryStatus
import com.syrok0010.nextgallery.feature.library.local.LocalMediaIndexState
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionMode
import com.syrok0010.nextgallery.feature.library.local.LocalMediaSource
import com.syrok0010.nextgallery.feature.timeline.CloudCatalog
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/** Runs local indexing and registry observation for the session. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class MediaLibraryCoordinator(
    private val store: MediaLibraryStore,
    private val cloud: CloudCatalog,
    private val localMedia: LocalMediaSource,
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
                launch { store.observeBindings() }
                localMedia
                    .updates(reconcileRequests = localRefresh, access = permissions)
                    .onEach { store.publishLocalStatus(it.toLibraryStatus()) }
                    .map { it.items }
                    .distinctUntilChanged { a, b -> a === b }
                    .collect(store::replaceLocal)
            }
        } finally {
            withContext(NonCancellable) { store.clear() }
            running.unlock()
        }
    }

    override suspend fun removeLocalCopies(uris: Set<String>) = localMedia.removeLocalCopies(uris)

    override suspend fun removeRemoteCopies(fileIds: Set<Long>) {
        updateAlbums(fileIds)
        cloud.removeFiles(fileIds)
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
