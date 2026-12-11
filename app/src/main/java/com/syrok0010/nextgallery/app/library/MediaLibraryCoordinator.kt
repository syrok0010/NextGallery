package com.syrok0010.nextgallery.app.library

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.remoteCopy
import com.syrok0010.nextgallery.core.session.AccountCredentials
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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex

/** Owns a session's indexers and publishes their reconciled canonical media identities. */
internal class MediaLibraryCoordinator(
    private val index: MediaLibraryIndex,
    private val credentials: AccountCredentials,
    private val remoteSource: RemoteTimelineSource,
    private val localMedia: LocalMediaSource,
    private val permissions: StateFlow<LocalMediaPermissionMode?>,
) {
    private val running = Mutex()
    private var remoteIndexer: TimelineWorkflow? = null
    private val localRefresh = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    suspend fun run(publish: suspend (LibraryPublication) -> Unit) {
        check(running.tryLock()) { "Library indexing already running" }
        try {
            coroutineScope {
                val remote = TimelineWorkflow(credentials, remoteSource, this)
                remoteIndexer = remote
                try {
                    val remoteSnapshots = remote.state
                        .map { it.snapshot }
                        .distinctUntilChanged { a, b -> a === b }
                    val localItems = localMedia
                        .updates(reconcileRequests = localRefresh, access = permissions)
                        .onEach { index.publishLocalStatus(it.toLibraryStatus()) }
                        .map { it.items }
                        .distinctUntilChanged { a, b -> a === b }
                    val projected = combine(remoteSnapshots, localItems) { snapshot, items ->
                        val library = projectMediaLibrary(items, snapshot?.items.orEmpty())
                        if (remote.state.value.snapshot === snapshot) index.publish(library.items)
                        ProjectedLibrary(snapshot, library)
                    }
                    val visible = combine(projected, index.observedRemote) { projection, observed ->
                        if (observed.isEmpty()) {
                            projection
                        } else {
                            projection.copy(
                                library = projection.library.withObservedCopies(observed),
                            )
                        }
                    }
                    combine(remote.state, visible) { remoteState, projected ->
                        if (remoteState.snapshot === projected.snapshot) {
                            LibraryPublication(
                                remoteState,
                                projected.library,
                            )
                        } else {
                            null
                        }
                    }.filterNotNull().collect(publish)
                } finally {
                    remoteIndexer = null
                }
            }
        } finally {
            remoteIndexer = null
            clearIndex()
            publish(LibraryPublication())
            running.unlock()
        }
    }

    suspend fun localCopiesTrashed(uris: Set<String>) = localMedia.copiesTrashed(uris)

    fun remoteCopiesDeleted(fileIds: Set<Long>) {
        index.forgetRemote(fileIds)
        remoteIndexer?.filesDeleted(fileIds)
    }

    fun refreshAll() {
        refreshRemote()
        refreshLocal()
    }

    fun refreshRemote() {
        remoteIndexer?.refresh()
    }

    fun refreshLocal() {
        localRefresh.tryEmit(Unit)
    }

    fun requestDays(dayIds: List<Int>, debounced: Boolean = false) {
        remoteIndexer?.requestDays(dayIds, debounced)
    }

    private fun clearIndex() {
        index.clear()
    }
}

/** Album membership or an upload receipt adds a copy, not a new timeline slot or a new date. */
private fun CanonicalMediaLibrary.withObservedCopies(observed: Map<MediaId, MediaItem>) =
    copy(
        items = items.map { item ->
            val local = item.assetRef as? MediaAssetRef.LocalContent ?: return@map item
            val remote = observed[item.mediaId]?.remoteCopy ?: return@map item
            item.copy(assetRef = MediaAssetRef.LocalFirst(local, remote))
        },
    )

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

internal data class LibraryPublication(
    val remote: TimelineWorkflowState = TimelineWorkflowState(),
    val library: CanonicalMediaLibrary = CanonicalMediaLibrary(),
)
