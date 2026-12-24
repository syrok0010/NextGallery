package com.syrok0010.nextgallery.feature.timeline

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.feature.library.CloudFiles
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentHashSetOf

/** Only loaded slots need an ID. Day counts supply the remaining placeholders. */
internal data class CloudTimeline(
    val config: MemoriesConfig?,
    val days: List<TimelineDay>,
    val fileIds: List<Long>,
    val loadedDayIds: Set<Int>,
) {
    val membership: Set<Long> = fileIds.toHashSet()
}

internal data class CloudCatalogState(
    val timeline: CloudTimeline? = null,
    val files: CloudFiles = CloudFiles(emptyMap()),
    // Album and upload references outlive their slot in the partial timeline.
    private val retainedIds: PersistentSet<Long> = persistentHashSetOf(),
    val loadingDayIds: Set<Int> = emptySet(),
    val failedDayIds: Set<Int> = emptySet(),
) {
    fun sameMedia(other: CloudCatalogState): Boolean =
        timeline === other.timeline && files === other.files

    fun timelineItems(): List<MediaItem> = timeline?.fileIds.orEmpty().map(files.byFileId::getValue)

    fun updateMetadata(fileId: Long, transform: (MediaItem) -> MediaItem): CloudCatalogState {
        val old = files.byFileId[fileId] ?: return this
        val item = transform(old)
        require(item.remoteFileId == fileId)
        if (item == old) return this
        return copy(files = files.observe(mapOf(fileId to item)))
    }

    fun recordUpload(local: MediaItem, fileId: Long): CloudCatalogState {
        if (fileId in files.byFileId) return retain(setOf(fileId))
        return observe(listOf(local.copy(assetRef = MediaAssetRef.MemoriesFile(fileId))))
    }

    fun retain(ids: Set<Long>): CloudCatalogState =
        copy(retainedIds = retainedIds.addAll(ids.filter(files.byFileId::containsKey)))

    fun observe(items: List<MediaItem>): CloudCatalogState {
        val incoming = items.associateBy { requireNotNull(it.remoteFileId) }
        val additions = incoming.filterKeys { it !in timeline?.membership.orEmpty() }
        return copy(
            files = files.observe(additions),
            retainedIds = retainedIds.addAll(incoming.keys),
        )
    }

    fun refresh(snapshot: TimelineSnapshot): CloudCatalogState {
        val keep = if (timeline?.config?.timelinePath == snapshot.config?.timelinePath) {
            snapshot.days.mapTo(HashSet()) { it.dayId } - snapshot.loadedDayIds
        } else {
            emptySet()
        }
        return merge(snapshot.config, snapshot.days, snapshot.loadedDayIds, snapshot.items, keep)
    }

    fun loadDays(items: List<MediaItem>, dayIds: Set<Int>): CloudCatalogState {
        val current = requireNotNull(timeline)
        return merge(
            current.config,
            current.days,
            current.loadedDayIds + dayIds,
            items,
            current.days.mapTo(HashSet()) { it.dayId } - dayIds,
        )
    }

    /** Keep incomplete days visible until revalidated. A moved file loses its old slot. */
    private fun merge(
        config: MemoriesConfig?,
        days: List<TimelineDay>,
        loadedDayIds: Set<Int>,
        incoming: List<MediaItem>,
        keepDays: Set<Int>,
    ): CloudCatalogState {
        val fresh = incoming.associateBy { requireNotNull(it.remoteFileId) }
        val kept = timelineItems().filter { it.dayId in keepDays && it.remoteFileId !in fresh }
        val byDay = (fresh.values + kept).groupBy { it.dayId }
        val ids = days.flatMap { day ->
            byDay[day.dayId].orEmpty().map { requireNotNull(it.remoteFileId) }
        }
        if (timeline != null &&
            timeline.config == config &&
            timeline.days == days &&
            timeline.fileIds == ids &&
            timeline.loadedDayIds == loadedDayIds
        ) {
            return copy(files = files.observe(fresh.filterKeys { it in timeline.membership }))
        }
        val known = buildMap {
            for (id in retainedIds) put(id, files.byFileId.getValue(id))
            for (id in ids) put(id, fresh[id] ?: files.byFileId.getValue(id))
        }
        return copy(
            timeline = CloudTimeline(config, days, ids, loadedDayIds),
            files = CloudFiles(known),
        )
    }

    fun withoutFiles(ids: Set<Long>): CloudCatalogState {
        val remaining = copy(files = files.without(ids), retainedIds = retainedIds.removeAll(ids))
        val current = timeline ?: return remaining
        if (ids.none { it in current.membership }) return remaining
        val removed = current.fileIds
            .filter {
                it in ids
            }.groupingBy { files.byFileId.getValue(it).dayId }
            .eachCount()
        val kept = current.fileIds.filterNot { it in ids }
        val counts = kept.groupingBy { files.byFileId.getValue(it).dayId }.eachCount()
        val days = current.days.mapNotNull { day ->
            val count =
                maxOf(
                    day.count - removed.getOrDefault(day.dayId, 0),
                    counts.getOrDefault(day.dayId, 0),
                )
            if (count > 0) day.copy(count = count) else null
        }
        return remaining.copy(
            timeline = current.copy(
                days = days,
                fileIds = kept,
                loadedDayIds = current.loadedDayIds.intersect(days.map { it.dayId }.toSet()),
            ),
        )
    }
}
