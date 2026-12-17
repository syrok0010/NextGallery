package com.syrok0010.nextgallery.feature.timeline

import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.session.AccountCredentials
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    private var generation = 0L
    private val hydrator = TimelineHydrator(
        credentials = credentials,
        source = source,
        scope = scope,
        debounceMillis = debounceMillis,
        snapshot = { state.value.snapshot },
        failedDayIds = { state.value.failedDayIds },
        canHydrate = { refreshJob?.isActive != true },
        onLoading = { dayIds ->
            mutableState.update { it.copy(loadingDayIds = dayIds) }
        },
        onLoaded = ::publishLoadedDays,
        onFailed = ::publishFailedDays,
    )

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
        hydrator.pause()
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
                hydrator.requestInitial(remote.slots.take(24).map { it.dayId })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A cached snapshot, when present, remains usable; a later refresh can recover.
            } finally {
                if (currentGeneration == generation) {
                    refreshJob = null
                    hydrator.resume()
                }
            }
        }
        refreshJob?.start()
    }

    fun requestDays(dayIds: List<Int>, debounced: Boolean = false) {
        hydrator.request(dayIds, debounced)
    }

    private fun publishLoadedDays(dayIds: Set<Int>, items: List<MediaItem>) {
        mutableState.update { current ->
            current.copy(
                snapshot = current.snapshot?.let {
                    TimelineSnapshotAssembler.mergeLoadedItems(
                        snapshot = it,
                        items = items,
                        loadedDayIds = dayIds,
                    )
                },
                loadingDayIds = emptySet(),
            )
        }
    }

    private fun publishFailedDays(dayIds: Set<Int>) {
        mutableState.update {
            it.copy(loadingDayIds = emptySet(), failedDayIds = it.failedDayIds + dayIds)
        }
    }
}
