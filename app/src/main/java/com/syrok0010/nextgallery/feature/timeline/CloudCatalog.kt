package com.syrok0010.nextgallery.feature.timeline

import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.session.AccountCredentials
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Each completed load updates the day structure and its files in one publication. */
internal interface TimelineUpdates {
    val cloudState: CloudCatalogState
    suspend fun restoreTimeline(snapshot: TimelineSnapshot)
    suspend fun refreshTimeline(snapshot: TimelineSnapshot)
    suspend fun loadDays(items: List<MediaItem>, dayIds: Set<Int>)
    suspend fun removeCloudFiles(ids: Set<Long>)
    suspend fun setDayStatus(loading: Set<Int>, failed: Set<Int>? = null)
}

/** Owns requests, viewport and invalidation for the partially loaded Memories timeline. */
@OptIn(FlowPreview::class)
internal class CloudCatalog(
    private val credentials: AccountCredentials,
    private val source: RemoteTimelineSource,
    private val scope: CoroutineScope,
    private val library: TimelineUpdates,
    private val debounceMillis: Long = 450,
) {
    private var refreshJob: Job? = null
    private var hydrationJob: Job? = null
    private var requestedDays: List<Int>? = null
    private var lastRequest: HydrationRequest? = null
    private var hydrationVersion = 0L
    private var generation = 0L
    private var cacheInvalidated = false
    private val hydrationRequests = Channel<HydrationRequest?>(Channel.UNLIMITED)

    init {
        scope.launch {
            launch {
                hydrationRequests
                    .receiveAsFlow()
                    .debounce { request ->
                        if (request?.debounced == true) debounceMillis else 0L
                    }.collectLatest { request ->
                        hydrationJob?.cancel()
                        library.setDayStatus(emptySet())
                        if (request == null || refreshJob?.isActive == true) return@collectLatest
                        val version = ++hydrationVersion
                        hydrationJob = scope.launch { hydrate(request, version) }
                    }
            }
            startRefresh()
        }
    }

    suspend fun removeFiles(fileIds: Set<Long>) =
        withContext(scope.coroutineContext.minusKey(Job)) {
            // An album file can be deleted while the initial Room read is still pending.
            // A subsequent refresh must not restart that read from the same stale cache.
            cacheInvalidated = true
            ++generation
            refreshJob?.cancel()
            cancelHydration()
            library.removeCloudFiles(fileIds)
            source.removeCachedFiles(fileIds)
            startRefresh()
        }

    fun refresh() {
        scope.launch { startRefresh() }
    }

    private fun startRefresh() {
        val currentGeneration = ++generation
        cancelHydration()
        refreshJob?.cancel()
        refreshJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                library.setDayStatus(emptySet(), emptySet())
                if (!cacheInvalidated && library.cloudState.timeline == null) {
                    source.loadCachedTimeline(credentials)?.let { cached ->
                        if (currentGeneration != generation) return@launch
                        library.restoreTimeline(cached)
                    }
                }
                val remote = source.loadInitialTimeline(credentials)
                if (currentGeneration != generation) return@launch
                library.refreshTimeline(remote)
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
        scope.launch {
            val request = HydrationRequest(requested, debounced)
            if (!debounced && lastRequest == request) return@launch
            requestedDays = requested
            lastRequest = request
            hydrationRequests.trySend(request)
        }
    }

    private fun cancelHydration() {
        hydrationVersion++
        lastRequest = null
        hydrationJob?.cancel()
        hydrationJob = null
        hydrationRequests.trySend(null)
    }

    private suspend fun hydrate(request: HydrationRequest, version: Long) {
        while (version == hydrationVersion) {
            val snapshot = library.cloudState.timeline ?: return
            val dayIds = nextDayBatch(
                requestedDays = request.dayIds,
                snapshot = snapshot,
                failedDayIds = library.cloudState.failedDayIds,
            )
            if (dayIds.isEmpty()) return

            val requestedDayIds = dayIds.toSet()
            library.setDayStatus(requestedDayIds)
            try {
                val items = source.loadTimelineDays(credentials, dayIds)
                if (version != hydrationVersion) return
                library.loadDays(items, requestedDayIds)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (version != hydrationVersion) return
                library.setDayStatus(emptySet(), library.cloudState.failedDayIds + requestedDayIds)
            }
        }
    }

    private fun nextDayBatch(
        requestedDays: List<Int>,
        snapshot: CloudTimeline,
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
