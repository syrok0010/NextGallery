package com.syrok0010.nextgallery.feature.timeline

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.session.AccountCredentials
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class CloudCatalogState(
    val snapshot: TimelineSnapshot? = null,
    // A copy learned outside the timeline remains known if its day is no longer loaded.
    val observed: Map<Long, MediaItem> = emptyMap(),
    val loadingDayIds: Set<Int> = emptySet(),
    val failedDayIds: Set<Int> = emptySet(),
) {
    fun sameMedia(other: CloudCatalogState): Boolean =
        snapshot === other.snapshot && observed === other.observed

    /** A slot leaving the partial timeline must not revive older album or upload metadata. */
    fun withTimeline(next: TimelineSnapshot): CloudCatalogState {
        val previous = snapshot ?: return copy(snapshot = next)
        if (observed.isEmpty()) return copy(snapshot = next)
        val retained = previous.items.filter { it.remoteFileId in observed }
        if (retained.isEmpty()) return copy(snapshot = next)
        return copy(
            snapshot = next,
            observed = observed + retained.associateBy { requireNotNull(it.remoteFileId) },
        )
    }
}

/** Owns the partially loaded Memories timeline and copies known outside its slots. */
@OptIn(FlowPreview::class)
internal class CloudCatalog(
    private val credentials: AccountCredentials,
    private val source: RemoteTimelineSource,
    private val scope: CoroutineScope,
    private val debounceMillis: Long = 450,
) {
    private val mutableState = MutableStateFlow(CloudCatalogState())
    val state = mutableState.asStateFlow()
    private var refreshJob: Job? = null
    private var hydrationJob: Job? = null
    private var requestedDays: List<Int>? = null
    private var lastRequest: HydrationRequest? = null
    private var hydrationVersion = 0L
    private var generation = 0L
    private val hydrationRequests = Channel<HydrationRequest?>(Channel.UNLIMITED)

    init {
        scope.launch {
            hydrationRequests
                .receiveAsFlow()
                .debounce { request ->
                    if (request?.debounced == true) debounceMillis else 0L
                }.collectLatest { request ->
                    hydrationJob?.cancel()
                    mutableState.update { it.copy(loadingDayIds = emptySet()) }
                    if (request == null || refreshJob?.isActive == true) return@collectLatest
                    val version = ++hydrationVersion
                    hydrationJob = scope.launch { hydrate(request, version) }
                }
        }
        refresh()
    }

    fun observeAlbum(items: List<MediaItem>) {
        if (items.isEmpty()) return
        val files = items.associateBy { requireNotNull(it.remoteFileId) }
        mutableState.update { current ->
            current.copy(observed = current.observed + files)
        }
    }

    /** The upload receipt identifies both copies before Memories assigns the file a slot. */
    fun recordUpload(local: MediaItem, fileId: Long) {
        mutableState.update { current ->
            if (fileId in current.observed) return@update current
            val remote = local.copy(assetRef = MediaAssetRef.MemoriesFile(fileId))
            current.copy(observed = current.observed + (fileId to remote))
        }
    }

    fun removeFiles(fileIds: Set<Long>) {
        mutableState.update { current ->
            current.copy(
                observed = current.observed - fileIds,
                snapshot = current.snapshot?.let {
                    TimelineSnapshotAssembler.withoutFiles(it, fileIds)
                },
            )
        }
        // Invalidate outstanding day loads and reconcile counts for unmaterialized days.
        refresh()
    }

    fun refresh() {
        val currentGeneration = ++generation
        cancelHydration()
        refreshJob?.cancel()
        mutableState.update { it.copy(loadingDayIds = emptySet(), failedDayIds = emptySet()) }
        refreshJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (state.value.snapshot == null) {
                    source.loadCachedTimeline(credentials)?.let { cached ->
                        if (currentGeneration != generation) return@launch
                        mutableState.update { it.withTimeline(cached) }
                    }
                }
                val remote = source.loadInitialTimeline(credentials)
                if (currentGeneration != generation) return@launch
                mutableState.update {
                    it.withTimeline(TimelineSnapshotAssembler.refresh(it.snapshot, remote))
                }
                if (requestedDays == null) {
                    requestedDays = remote.slots.take(24).map { it.dayId }.distinct()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A cached snapshot, when present, remains usable; a later refresh can recover.
            } finally {
                if (currentGeneration == generation) {
                    refreshJob = null
                    requestedDays?.let {
                        val request = HydrationRequest(it, debounced = false)
                        lastRequest = request
                        hydrationRequests.trySend(request)
                    }
                }
            }
        }
        refreshJob?.start()
    }

    fun requestDays(dayIds: List<Int>, debounced: Boolean = false) {
        val requested = dayIds.distinct()
        val request = HydrationRequest(requested, debounced)
        if (!debounced && lastRequest == request) return
        requestedDays = requested
        lastRequest = request
        hydrationRequests.trySend(request)
    }

    private fun cancelHydration() {
        hydrationVersion++
        lastRequest = null
        hydrationJob?.cancel()
        hydrationJob = null
        mutableState.update { it.copy(loadingDayIds = emptySet()) }
        hydrationRequests.trySend(null)
    }

    private suspend fun hydrate(request: HydrationRequest, version: Long) {
        while (version == hydrationVersion) {
            val snapshot = state.value.snapshot ?: return
            val dayIds = nextDayBatch(
                requestedDays = request.dayIds,
                snapshot = snapshot,
                failedDayIds = state.value.failedDayIds,
            )
            if (dayIds.isEmpty()) return

            val requestedDayIds = dayIds.toSet()
            mutableState.update { it.copy(loadingDayIds = requestedDayIds) }
            try {
                val items = source.loadTimelineDays(credentials, dayIds)
                if (version != hydrationVersion) return
                mutableState.update { current ->
                    val next = TimelineSnapshotAssembler.mergeLoadedItems(
                        snapshot = current.snapshot ?: return@update current,
                        items = items,
                        loadedDayIds = requestedDayIds,
                    )
                    current.withTimeline(next).copy(loadingDayIds = emptySet())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (version != hydrationVersion) return
                mutableState.update {
                    it.copy(
                        loadingDayIds = emptySet(),
                        failedDayIds = it.failedDayIds + requestedDayIds,
                    )
                }
            }
        }
    }

    private fun nextDayBatch(
        requestedDays: List<Int>,
        snapshot: TimelineSnapshot,
        failedDayIds: Set<Int>,
    ): List<Int> {
        val remoteDays = snapshot.days.mapTo(mutableSetOf(), TimelineDay::dayId)
        return requestedDays
            .filter { it in remoteDays }
            .filterNot { it in snapshot.loadedDayIds || it in failedDayIds }
            .take(MAX_DAYS_PER_REQUEST)
    }

    private data class HydrationRequest(val dayIds: List<Int>, val debounced: Boolean)

    private companion object {
        const val MAX_DAYS_PER_REQUEST = 4
    }
}
