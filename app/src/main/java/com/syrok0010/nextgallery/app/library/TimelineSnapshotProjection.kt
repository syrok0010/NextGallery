package com.syrok0010.nextgallery.app.library

import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.hasLocalCopy
import com.syrok0010.nextgallery.feature.collection.MediaSlot
import com.syrok0010.nextgallery.feature.collection.MediaSlotKey
import com.syrok0010.nextgallery.feature.library.CanonicalMediaLibrary
import com.syrok0010.nextgallery.feature.timeline.CloudTimeline
import com.syrok0010.nextgallery.feature.timeline.TimelineSnapshot
import com.syrok0010.nextgallery.feature.timeline.TimelineSnapshotAssembler

/** Projects the canonical media library onto the ordering and loading state of a remote timeline. */
internal object TimelineSnapshotProjection {
    fun projectSlots(remote: CloudTimeline?, library: CanonicalMediaLibrary): List<MediaSlot> {
        val positions = library.timeline
        if (remote == null) {
            if (positions.isEmpty()) return emptyList()
            val byDay = mutableMapOf<Int, MutableList<SlotEntry>>()
            for (position in positions) {
                val item = library.byId.getValue(position.mediaId)
                byDay.getOrPut(position.dayId, ::ArrayList).add(
                    SlotEntry(
                        position.mediaId,
                        position.dayId,
                        position.takenAt,
                        item.hasLocalCopy,
                    ),
                )
            }
            return buildList(positions.size) {
                for (dayId in byDay.keys.sortedDescending()) {
                    val entries = byDay.getValue(dayId)
                    entries.sortWith(slotOrder)
                    for (index in entries.indices) {
                        add(entries[index].toSlot(dayId, index))
                    }
                }
            }
        }

        val remoteDaysById = remote.days.associateBy { it.dayId }
        val remoteByDay = mutableMapOf<Int, MutableList<SlotEntry>>()
        val localByDay = mutableMapOf<Int, MutableList<SlotEntry>>()
        for (position in positions) {
            val item = library.byId.getValue(position.mediaId)
            val entry =
                SlotEntry(position.mediaId, position.dayId, position.takenAt, item.hasLocalCopy)
            if (item.remoteFileId in remote.membership) {
                if (position.dayId in remoteDaysById) {
                    remoteByDay.getOrPut(position.dayId, ::ArrayList).add(entry)
                }
            } else {
                localByDay.getOrPut(position.dayId, ::ArrayList).add(entry)
            }
        }

        if (localByDay.isEmpty()) {
            return buildList {
                for (day in remote.days) {
                    val entries = remoteByDay[day.dayId].orEmpty()
                    val slotCount = maxOf(day.count, entries.size)
                    for (index in 0 until slotCount) {
                        add(entries.getOrNull(index).toSlotOrPlaceholder(day.dayId, index))
                    }
                }
            }
        }

        val dayIds = LinkedHashSet<Int>(remote.days.size + localByDay.size)
            .apply {
                remote.days.forEach { add(it.dayId) }
                addAll(localByDay.keys)
            }.sortedDescending()
        return buildList {
            for (dayId in dayIds) {
                val remoteEntries = remoteByDay[dayId].orEmpty()
                val localEntries = localByDay[dayId].orEmpty()
                val merged = ArrayList<SlotEntry>(remoteEntries.size + localEntries.size).apply {
                    addAll(remoteEntries)
                    addAll(localEntries)
                    sortWith(slotOrder)
                }
                val placeholders = ((remoteDaysById[dayId]?.count ?: 0) - remoteEntries.size)
                    .coerceAtLeast(0)
                val slotCount = merged.size + placeholders
                for (index in 0 until slotCount) {
                    add(merged.getOrNull(index).toSlotOrPlaceholder(dayId, index))
                }
            }
        }
    }

    fun project(remote: CloudTimeline?, library: CanonicalMediaLibrary): TimelineSnapshot? {
        val items = library.timelineItems()
        if (remote == null) {
            return items.takeIf { it.isNotEmpty() }?.let(
                TimelineSnapshotAssembler::assembleLocal,
            )
        }
        val (inTimeline, localOnly) = items.partition {
            it.remoteFileId in remote.membership
        }
        val resolvedRemote = TimelineSnapshotAssembler.assemble(
            remote.config,
            remote.days,
            inTimeline,
            remote.loadedDayIds,
        )
        val remoteDayIds = remote.days.mapTo(mutableSetOf()) { it.dayId }
        val localOnlyDayIds = localOnly.mapNotNullTo(mutableSetOf()) { item ->
            item.dayId.takeUnless { it in remoteDayIds }
        }
        return TimelineSnapshotAssembler.addSourceItems(resolvedRemote, localOnly).copy(
            loadedDayIds = resolvedRemote.loadedDayIds + localOnlyDayIds,
        )
    }

    private data class SlotEntry(
        val mediaId: MediaId,
        val dayId: Int,
        val takenAt: Long?,
        val hasLocalCopy: Boolean,
    ) {
        fun toSlot(dayId: Int, indexInDay: Int) =
            MediaSlot(
                key = MediaSlotKey(dayId = dayId, indexInDay = indexInDay),
                dayId = dayId,
                indexInDay = indexInDay,
                mediaId = mediaId,
                takenAtEpochSeconds = takenAt,
                hasLocalCopy = hasLocalCopy,
            )
    }

    private fun SlotEntry?.toSlotOrPlaceholder(dayId: Int, indexInDay: Int): MediaSlot =
        this?.toSlot(dayId, indexInDay) ?: MediaSlot(
            key = MediaSlotKey(dayId = dayId, indexInDay = indexInDay),
            dayId = dayId,
            indexInDay = indexInDay,
            mediaId = null,
            takenAtEpochSeconds = null,
            hasLocalCopy = false,
        )

    private val slotOrder: Comparator<SlotEntry> =
        compareByDescending<SlotEntry> { it.takenAt }
            .thenByDescending { it.mediaId.value }
}
