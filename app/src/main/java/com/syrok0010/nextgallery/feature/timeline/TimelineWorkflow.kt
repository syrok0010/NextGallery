package com.syrok0010.nextgallery.feature.timeline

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

internal data class TimelineWorkflowState(
    val snapshot: TimelineSnapshot? = null,
    val loadingDayIds: Set<Int> = emptySet(),
    val failedDayIds: Set<Int> = emptySet(),
)

/** Loads the remote timeline structure and hydrates its visible ranges. */
@OptIn(FlowPreview::class)
internal class TimelineWorkflow(
    private val credentials: AccountCredentials,
    private val source: RemoteTimelineSource,
    private val scope: CoroutineScope,
    private val debounceMillis: Long = 450,
) {
    private val mutableState = MutableStateFlow(TimelineWorkflowState())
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

    fun updateFavorites(fileIds: Set<Long>, favorite: Boolean) {
        mutableState.update { current ->
            val snapshot = current.snapshot ?: return@update current
            val slots = snapshot.slots.map { slot ->
                val item = slot.mediaItem
                if (item != null && item.remoteFileId in fileIds) {
                    slot.copy(mediaItem = item.copy(isFavorite = favorite))
                } else {
                    slot
                }
            }
            current.copy(snapshot = snapshot.copy(slots = slots))
        }
        // Only restart reads that could still publish a pre-write response.
        if (refreshJob?.isActive == true) {
            refresh()
        } else if (hydrationJob?.isActive == true) {
            cancelHydration()
            requestedDays?.let { requestDays(it) }
        }
    }

    fun removeFiles(fileIds: Set<Long>) {
        mutableState.update { current ->
            current.copy(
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
                        mutableState.update { it.copy(snapshot = cached) }
                    }
                }
                val remote = source.loadInitialTimeline(credentials)
                if (currentGeneration != generation) return@launch
                mutableState.update {
                    it.copy(snapshot = TimelineSnapshotAssembler.refresh(it.snapshot, remote))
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
                    current.copy(
                        snapshot = current.snapshot?.let {
                            TimelineSnapshotAssembler.mergeLoadedItems(
                                snapshot = it,
                                items = items,
                                loadedDayIds = requestedDayIds,
                            )
                        },
                        loadingDayIds = emptySet(),
                    )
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
