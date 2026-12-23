package com.syrok0010.nextgallery.feature.timeline

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaItem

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
    val files: Map<Long, MediaItem> = emptyMap(),
    // Album and upload references outlive their slot in the partial timeline.
    private val retainedIds: Set<Long> = emptySet(),
    val loadingDayIds: Set<Int> = emptySet(),
    val failedDayIds: Set<Int> = emptySet(),
) {
    fun sameMedia(other: CloudCatalogState): Boolean =
        timeline === other.timeline && files === other.files

    fun timelineItems(): List<MediaItem> = timeline?.fileIds.orEmpty().map(files::getValue)

    fun linkUpload(local: MediaItem, fileId: Long): CloudCatalogState {
        val known = files[fileId]
        val remote = when {
            known == null -> local.copy(assetRef = MediaAssetRef.MemoriesFile(fileId))
            known.mediaId == local.mediaId -> known
            else -> known.copy(mediaId = local.mediaId)
        }
        return copy(files = files + (fileId to remote), retainedIds = retainedIds + fileId)
    }

    fun retain(ids: Set<Long>): CloudCatalogState =
        copy(retainedIds = retainedIds + ids.filter(files::containsKey))

    fun observe(items: List<MediaItem>): CloudCatalogState {
        val incoming = items.associateBy { requireNotNull(it.remoteFileId) }
        val additions = incoming.filterKeys { it !in timeline?.membership.orEmpty() }
        return copy(
            files = if (additions.isEmpty()) files else files + additions,
            retainedIds = retainedIds + incoming.keys,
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
        val known = buildMap {
            for (id in retainedIds) put(id, files.getValue(id))
            for (id in ids) put(id, fresh[id] ?: files.getValue(id))
        }
        return copy(timeline = CloudTimeline(config, days, ids, loadedDayIds), files = known)
    }

    fun withoutFiles(ids: Set<Long>): CloudCatalogState {
        val remaining = copy(files = files - ids, retainedIds = retainedIds - ids)
        val current = timeline ?: return remaining
        if (ids.none { it in current.membership }) return remaining
        val removed = current.fileIds
            .filter {
                it in ids
            }.groupingBy { files.getValue(it).dayId }
            .eachCount()
        val kept = current.fileIds.filterNot { it in ids }
        val counts = kept.groupingBy { files.getValue(it).dayId }.eachCount()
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
