package com.syrok0010.nextgallery.feature.timeline

import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.session.AccountCredentials
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

internal data class TimelineHydrationInput(
    val snapshot: TimelineSnapshot,
    val requestedDays: List<Int>,
    val failedDayIds: Set<Int>,
)

internal sealed interface TimelineHydrationEvent {
    data class Loading(val dayIds: Set<Int>) : TimelineHydrationEvent

    data class Loaded(val dayIds: Set<Int>, val items: List<MediaItem>) : TimelineHydrationEvent

    data class Failed(val dayIds: Set<Int>) : TimelineHydrationEvent
}

/** Loads requested timeline days in small sequential batches. */
internal class TimelineHydrator(
    private val credentials: AccountCredentials,
    private val source: RemoteTimelineSource,
) {
    fun hydrate(input: TimelineHydrationInput): Flow<TimelineHydrationEvent> =
        flow {
            var currentSnapshot = input.snapshot
            var failedDayIds = input.failedDayIds

            while (true) {
                val dayIds = nextDayBatch(
                    requestedDays = input.requestedDays,
                    snapshot = currentSnapshot,
                    failedDayIds = failedDayIds,
                )
                if (dayIds.isEmpty()) return@flow

                val requestedDayIds = dayIds.toSet()
                emit(TimelineHydrationEvent.Loading(requestedDayIds))
                try {
                    val items = source.loadTimelineDays(credentials, dayIds)
                    currentSnapshot = TimelineSnapshotAssembler.mergeLoadedItems(
                        snapshot = currentSnapshot,
                        items = items,
                        loadedDayIds = requestedDayIds,
                    )
                    emit(TimelineHydrationEvent.Loaded(requestedDayIds, items))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failedDayIds += requestedDayIds
                    emit(TimelineHydrationEvent.Failed(requestedDayIds))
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

    private companion object {
        const val MAX_DAYS_PER_REQUEST = 4
    }
}
