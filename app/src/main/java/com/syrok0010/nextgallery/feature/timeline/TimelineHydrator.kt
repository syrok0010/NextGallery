package com.syrok0010.nextgallery.feature.timeline

import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.session.AccountCredentials
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Hydrates the latest requested range in small sequential batches. */
internal class TimelineHydrator(
    private val credentials: AccountCredentials,
    private val source: RemoteTimelineSource,
    private val scope: CoroutineScope,
    private val debounceMillis: Long,
    private val snapshot: () -> TimelineSnapshot?,
    private val failedDayIds: () -> Set<Int>,
    private val canHydrate: () -> Boolean,
    private val onLoading: (Set<Int>) -> Unit,
    private val onLoaded: (Set<Int>, List<MediaItem>) -> Unit,
    private val onFailed: (Set<Int>) -> Unit,
) {
    private var requestedDays: List<Int>? = null
    private var job: Job? = null
    private var requestVersion = 0L
    private var debouncePending = false

    fun request(dayIds: List<Int>, debounced: Boolean) {
        val requested = dayIds.distinct()
        if (!debounced && requestedDays == requested && !debouncePending && job?.isActive == true) return

        requestedDays = requested
        debouncePending = debounced
        cancelCurrent()
        start(debounced)
    }

    fun requestInitial(dayIds: List<Int>) {
        if (requestedDays == null) requestedDays = dayIds.distinct()
    }

    fun pause() {
        debouncePending = false
        cancelCurrent()
    }

    fun resume() {
        if (requestedDays == null || job?.isActive == true) return
        start(debounced = false)
    }

    private fun start(debounced: Boolean) {
        val version = ++requestVersion
        job = scope.launch {
            if (debounced) delay(debounceMillis)
            if (!isCurrent(version) || !canHydrate()) return@launch
            debouncePending = false
            hydrate(version)
        }
    }

    private suspend fun hydrate(version: Long) {
        while (isCurrent(version) && canHydrate()) {
            val currentSnapshot = snapshot() ?: return
            val requested = requestedDays ?: return
            val remoteDays = currentSnapshot.days.mapTo(mutableSetOf(), TimelineDay::dayId)
            val dayIds = requested
                .filter { it in remoteDays }
                .filterNot { it in currentSnapshot.loadedDayIds || it in failedDayIds() }
                .take(MAX_DAYS_PER_REQUEST)
            if (dayIds.isEmpty()) return

            onLoading(dayIds.toSet())
            try {
                val items = source.loadTimelineDays(credentials, dayIds)
                if (!isCurrent(version) || !canHydrate()) return
                onLoaded(dayIds.toSet(), items)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (!isCurrent(version) || !canHydrate()) return
                onFailed(dayIds.toSet())
            }
        }
    }

    private fun cancelCurrent() {
        requestVersion++
        job?.cancel()
        job = null
        onLoading(emptySet())
    }

    private fun isCurrent(version: Long): Boolean = version == requestVersion

    private companion object {
        const val MAX_DAYS_PER_REQUEST = 4
    }
}
