package com.syrok0010.nextgallery.app.library

import com.syrok0010.nextgallery.feature.library.CanonicalMediaLibrary
import com.syrok0010.nextgallery.feature.timeline.CloudTimeline
import com.syrok0010.nextgallery.feature.timeline.TimelineSnapshot
import com.syrok0010.nextgallery.feature.timeline.TimelineSnapshotAssembler

/** Projects the canonical media library onto the ordering and loading state of a remote timeline. */
internal object TimelineSnapshotProjection {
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
}
