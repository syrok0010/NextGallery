package com.syrok0010.nextgallery.feature.timeline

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
import kotlinx.coroutines.flow.collect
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
    private var hydrationVersion = 0L
    private var generation = 0L
    private val hydrator = TimelineHydrator(credentials, source)
    private val hydrationRequests = Channel<HydrationRequest?>(Channel.UNLIMITED)

    init {
        scope.launch {
            hydrationRequests
                .receiveAsFlow()
                .debounce { request ->
                    if (request?.debounced == true) debounceMillis else 0L
                }.collectLatest { request ->
                    hydrationJob?.cancel()
                    if (request == null || refreshJob?.isActive == true) return@collectLatest
                    val version = ++hydrationVersion
                    hydrationJob = scope.launch { hydrate(request, version) }
                }
        }
        refresh()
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
                        hydrationRequests.trySend(HydrationRequest(it, debounced = false))
                    }
                }
            }
        }
        refreshJob?.start()
    }

    fun requestDays(dayIds: List<Int>, debounced: Boolean = false) {
        val requested = dayIds.distinct()
        if (!debounced && requestedDays == requested) return
        requestedDays = requested
        mutableState.update { it.copy(loadingDayIds = emptySet()) }
        hydrationRequests.trySend(HydrationRequest(requested, debounced))
    }

    private fun cancelHydration() {
        hydrationVersion++
        hydrationJob?.cancel()
        hydrationJob = null
        mutableState.update { it.copy(loadingDayIds = emptySet()) }
        hydrationRequests.trySend(null)
    }

    private suspend fun hydrate(request: HydrationRequest, version: Long) {
        val input = state.value.snapshot?.let { snapshot ->
            TimelineHydrationInput(
                snapshot = snapshot,
                requestedDays = request.dayIds,
                failedDayIds = state.value.failedDayIds,
            )
        } ?: return
        hydrator.hydrate(input).collect { event ->
            if (version != hydrationVersion) return@collect
            when (event) {
                is TimelineHydrationEvent.Loading ->
                    mutableState.update { it.copy(loadingDayIds = event.dayIds) }

                is TimelineHydrationEvent.Loaded ->
                    mutableState.update { current ->
                        current.copy(
                            snapshot = current.snapshot?.let {
                                TimelineSnapshotAssembler.mergeLoadedItems(
                                    snapshot = it,
                                    items = event.items,
                                    loadedDayIds = event.dayIds,
                                )
                            },
                            loadingDayIds = emptySet(),
                        )
                    }

                is TimelineHydrationEvent.Failed ->
                    mutableState.update {
                        it.copy(
                            loadingDayIds = emptySet(),
                            failedDayIds = it.failedDayIds + event.dayIds,
                        )
                    }
            }
        }
        if (version == hydrationVersion) hydrationJob = null
    }

    private data class HydrationRequest(val dayIds: List<Int>, val debounced: Boolean)
}
