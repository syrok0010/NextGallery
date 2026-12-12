package com.syrok0010.nextgallery.feature.timeline

import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.feature.collection.MediaSlot
import com.syrok0010.nextgallery.feature.collection.MediaSlotKey

object TimelineSnapshotAssembler {
    fun assemble(
        config: MemoriesConfig?,
        days: List<TimelineDay>,
        mediaItems: List<MediaItem> = emptyList(),
        loadedDayIds: Set<Int> = emptySet(),
    ): TimelineSnapshot {
        val itemsByDay = mediaItems.groupBy { it.dayId }

        return TimelineSnapshot(
            config = config,
            days = days,
            slots = buildTimelineSlots(days, itemsByDay),
            loadedDayIds = loadedDayIds,

            totalMediaCountHint = days.sumOf { it.count },
        )
    }

    /** Remove only known slots. Missing details for other days remain placeholders. */
    internal fun withoutFiles(snapshot: TimelineSnapshot, fileIds: Set<Long>): TimelineSnapshot {
        val removed = snapshot.items.filter { it.remoteFileId in fileIds }
        if (removed.isEmpty()) return snapshot
        val remaining = snapshot.items.filterNot { it.remoteFileId in fileIds }
        val knownCounts = remaining.groupingBy { it.dayId }.eachCount()
        val counts = removed.groupingBy { it.dayId }.eachCount()
        val days = snapshot.days.mapNotNull { day ->
            val count = maxOf(
                day.count - counts.getOrDefault(day.dayId, 0),
                knownCounts.getOrDefault(day.dayId, 0),
            )
            if (count > 0) day.copy(count = count) else null
        }
        return assemble(
            snapshot.config,
            days,
            remaining,
            snapshot.loadedDayIds.intersect(days.map { it.dayId }.toSet()),
        )
    }

    fun assembleLocal(items: List<MediaItem>): TimelineSnapshot {
        val empty = assemble(
            config = null,
            days = emptyList(),
            loadedDayIds = items.mapTo(mutableSetOf()) { it.dayId },
        )
        return addSourceItems(empty, items)
    }

    fun assembleMaterialized(
        config: MemoriesConfig,
        mediaItems: List<MediaItem>,
        loadedDayIds: Set<Int>,
    ): TimelineSnapshot {
        val materializedItems = mediaItems.filter { it.hasMaterializedRemoteMetadata() }
        val itemsByDay = materializedItems.groupBy { it.dayId }
        val days = itemsByDay
            .map { (dayId, items) -> TimelineDay(dayId = dayId, count = items.size) }
            .sortedByDescending(TimelineDay::dayId)
        val materializedDayIds = days.mapTo(mutableSetOf(), TimelineDay::dayId)

        return assemble(
            config = config,
            days = days,
            mediaItems = materializedItems,
            loadedDayIds = loadedDayIds.intersect(materializedDayIds),
        )
    }

    private fun MediaItem.hasMaterializedRemoteMetadata(): Boolean =
        remoteFileId != null && takenAtEpochSeconds != null

    /** A day count says nothing about which files survived. Keep known details for incomplete
     * days without marking them loaded, so the viewport still requests authoritative details.
     */
    internal fun refresh(previous: TimelineSnapshot?, fresh: TimelineSnapshot): TimelineSnapshot {
        if (previous == null || previous.config?.timelinePath != fresh.config?.timelinePath) return fresh
        val pending = fresh.days.mapTo(HashSet()) { it.dayId } - fresh.loadedDayIds
        if (pending.isEmpty()) return fresh
        val known = previous.items.filter { it.dayId in pending }
        if (known.isEmpty()) return fresh
        return fresh.withDetails(fresh.items, known, fresh.loadedDayIds)
    }

    fun mergeLoadedItems(
        snapshot: TimelineSnapshot,
        items: List<MediaItem>,
        loadedDayIds: Set<Int>,
    ): TimelineSnapshot = snapshot.withDetails(
        items,
        snapshot.items.filterNot { it.dayId in loadedDayIds },
        snapshot.loadedDayIds + loadedDayIds,
    )

    /** Fresh metadata wins even when a file moved to a different day. */
    private fun TimelineSnapshot.withDetails(
        incoming: List<MediaItem>,
        known: List<MediaItem>,
        loaded: Set<Int>,
    ): TimelineSnapshot {
        val updated = incoming.mapTo(HashSet()) { it.remoteFileId }
        val byDay = (incoming + known.filterNot { it.remoteFileId in updated }).groupBy { it.dayId }
        return copy(slots = buildTimelineSlots(days, byDay), loadedDayIds = loaded)
    }

    fun addSourceItems(snapshot: TimelineSnapshot, items: List<MediaItem>): TimelineSnapshot {
        if (items.isEmpty()) return snapshot

        val daysById = snapshot.days.associateBy { it.dayId }
        val currentSlotsByDay = snapshot.slots.groupBy { it.dayId }
        val additionalItemsByDay = items.groupBy { it.dayId }
        val dayIds = (snapshot.days.map { it.dayId } + items.map { it.dayId })
            .distinct()
            .sortedDescending()
        val days = dayIds.map { dayId ->
            TimelineDay(
                dayId = dayId,
                count = daysById[dayId]?.count.orZero() +
                    additionalItemsByDay[dayId].orEmpty().size,
            )
        }
        val mergedItemsByDay = dayIds.associateWith { dayId ->
            (
                currentSlotsByDay[dayId].orEmpty().mapNotNull { it.mediaItem } +
                    additionalItemsByDay[dayId].orEmpty()
                ).sortedWith(
                compareByDescending<MediaItem> { it.takenAtEpochSeconds }
                    .thenByDescending { it.mediaId.value },
            )
        }
        val placeholderCountsByDay = currentSlotsByDay.mapValues { (_, slots) ->
            slots.count { it.mediaItem == null }
        }

        return snapshot.copy(
            days = days,
            slots = buildTimelineSlots(days, mergedItemsByDay, placeholderCountsByDay),

            totalMediaCountHint = snapshot.totalMediaCountHint + items.size,
        )
    }

    private fun buildTimelineSlots(
        days: List<TimelineDay>,
        itemsByDay: Map<Int, List<MediaItem>>,
        placeholderCountsByDay: Map<Int, Int>? = null,
    ): List<MediaSlot> =
        days.flatMap { day ->
            val items = itemsByDay[day.dayId].orEmpty()
            val slotCount = placeholderCountsByDay?.let {
                items.size +
                    it.getOrDefault(
                        day.dayId,
                        0,
                    )
            }
                ?: maxOf(day.count, items.size)

            List(slotCount) { index ->
                MediaSlot(
                    key = MediaSlotKey(dayId = day.dayId, indexInDay = index),
                    dayId = day.dayId,
                    indexInDay = index,
                    mediaItem = items.getOrNull(index),
                )
            }
        }

    private fun Int?.orZero(): Int = this ?: 0
}
