package com.syrok0010.nextgallery.feature.timeline

import com.syrok0010.nextgallery.core.media.MediaItem

/** Only loaded slots need an ID. Day counts supply the remaining placeholders. */
internal data class CloudTimeline(
    val config: MemoriesConfig?,
    val days: List<TimelineDay>,
    val filesByDay: Map<Int, List<Long>>,
    val loadedDayIds: Set<Int>,
) {
    val fileIds = days.flatMap { filesByDay[it.dayId].orEmpty() }
    val membership: Set<Long> = fileIds.toHashSet()
}

/** Timeline structure and loading state travel with the library publication. */
internal data class CloudCatalogState(
    val timeline: CloudTimeline? = null,
    val loadingDayIds: Set<Int> = emptySet(),
    val failedDayIds: Set<Int> = emptySet(),
) {
    fun refresh(snapshot: TimelineSnapshot): CloudCatalogState {
        val samePath = timeline?.config?.timelinePath == snapshot.config?.timelinePath
        return merge(snapshot.config, snapshot.days, snapshot.loadedDayIds, snapshot.items) { day ->
            samePath && day !in snapshot.loadedDayIds
        }
    }

    fun loadDays(items: List<MediaItem>, dayIds: Set<Int>): CloudCatalogState {
        val current = requireNotNull(timeline)
        return merge(
            current.config,
            current.days,
            current.loadedDayIds + dayIds,
            items,
        ) { it !in dayIds }
    }

    /** Keep incomplete days visible until revalidated. A moved file loses its old slot. */
    private fun merge(
        config: MemoriesConfig?,
        days: List<TimelineDay>,
        loadedDayIds: Set<Int>,
        incoming: List<MediaItem>,
        keep: (Int) -> Boolean,
    ): CloudCatalogState {
        val fresh = incoming.associateBy { requireNotNull(it.remoteFileId) }
        val byDay = fresh.keys.groupBy { fresh.getValue(it).dayId }
        val files = buildMap {
            for (entry in days) {
                val day = entry.dayId
                val added = byDay[day]
                val previous = timeline?.filesByDay?.get(day)
                if (added == null && previous == null) continue
                val kept = if (previous != null && keep(day)) {
                    previous.filterNot(fresh::containsKey)
                } else {
                    emptyList()
                }
                val ids = added.orEmpty() + kept
                if (ids.isNotEmpty()) put(day, ids)
            }
        }
        if (timeline != null &&
            timeline.config == config &&
            timeline.days == days &&
            timeline.filesByDay == files &&
            timeline.loadedDayIds == loadedDayIds
        ) {
            return copy(loadingDayIds = emptySet())
        }
        return copy(
            timeline = CloudTimeline(config, days, files, loadedDayIds),
            loadingDayIds = emptySet(),
        )
    }

    fun withoutFiles(ids: Set<Long>): CloudCatalogState {
        val current = timeline ?: return this
        if (ids.none { it in current.membership }) return this
        val files = current.filesByDay.mapValues { (_, members) -> members - ids }.filterValues {
            it.isNotEmpty()
        }
        val days = current.days.mapNotNull { day ->
            val known = current.filesByDay[day.dayId].orEmpty().size
            val remaining = files[day.dayId].orEmpty().size
            val count = maxOf(day.count - (known - remaining), remaining)
            if (count > 0) day.copy(count = count) else null
        }
        return copy(
            timeline = current.copy(
                days = days,
                filesByDay = files,
                loadedDayIds = current.loadedDayIds.intersect(days.map { it.dayId }.toSet()),
            ),
        )
    }
}
