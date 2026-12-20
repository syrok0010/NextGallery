package com.syrok0010.nextgallery.feature.timeline

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.feature.library.AlbumFiles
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
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch

/** Owns the partially loaded Memories timeline and copies known outside its slots. */
@OptIn(FlowPreview::class)
internal class CloudCatalog(
    private val credentials: AccountCredentials,
    private val source: RemoteTimelineSource,
    private val scope: CoroutineScope,
    private val debounceMillis: Long = 450,
) : AlbumFiles {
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

    override fun observeAlbum(items: List<MediaItem>) {
        if (items.isEmpty()) return
        mutableState.update { it.observe(items) }
    }

    override fun retainAlbumFiles(fileIds: Set<Long>): Set<Long> {
        val retained = mutableState.updateAndGet { it.retain(fileIds) }
        return fileIds.intersect(retained.files.keys)
    }

    /** The receipt supplies an exact link but must never replace server metadata. */
    fun recordUpload(local: MediaItem, fileId: Long) {
        mutableState.update { current ->
            val remote = current.files[fileId] ?: local.copy(
                assetRef = MediaAssetRef.MemoriesFile(fileId),
            )
            current.observe(listOf(remote))
        }
    }

    fun removeFiles(fileIds: Set<Long>) {
        mutableState.update { it.withoutFiles(fileIds) }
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
                if (state.value.timeline == null) {
                    source.loadCachedTimeline(credentials)?.let { cached ->
                        if (currentGeneration != generation) return@launch
                        mutableState.update { it.refresh(cached) }
                    }
                }
                val remote = source.loadInitialTimeline(credentials)
                if (currentGeneration != generation) return@launch
                mutableState.update {
                    it.refresh(remote)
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
            val snapshot = state.value.timeline ?: return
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
                    current.loadDays(items, requestedDayIds).copy(loadingDayIds = emptySet())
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
