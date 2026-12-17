package com.syrok0010.nextgallery.feature.timeline

import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.session.AccountCredentials
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class TimelineWorkflowState(
    val snapshot: TimelineSnapshot? = null,
    val loadingDayIds: Set<Int> = emptySet(),
    val failedDayIds: Set<Int> = emptySet(),
)

/** Loads the remote timeline structure and hydrates its visible ranges. */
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

    init {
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
                    hydrateRange()
                }
            }
        }
        refreshJob?.start()
    }

    fun requestDays(dayIds: List<Int>, debounced: Boolean = false) {
        val requested = dayIds.distinct()
        if (debounced) {
            cancelHydration()
            requestedDays = requested
            val version = ++hydrationVersion
            hydrationJob = scope.launch {
                delay(debounceMillis)
                if (version == hydrationVersion) {
                    hydrationJob = null
                    hydrateRange()
                }
            }
        } else {
            if (requestedDays != requested) cancelHydration()
            requestedDays = requested
            hydrateRange()
        }
    }

    private fun cancelHydration() {
        hydrationVersion++
        hydrationJob?.cancel()
        hydrationJob = null
        mutableState.update { it.copy(loadingDayIds = emptySet()) }
    }

    private fun hydrateRange() {
        if (refreshJob?.isActive == true || hydrationJob?.isActive == true) return
        val version = ++hydrationVersion
        val input = state.value.snapshot?.let { snapshot ->
            TimelineHydrationInput(
                snapshot = snapshot,
                requestedDays = requestedDays ?: return,
                failedDayIds = state.value.failedDayIds,
            )
        } ?: return
        hydrationJob = scope.launch {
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
    }
}
