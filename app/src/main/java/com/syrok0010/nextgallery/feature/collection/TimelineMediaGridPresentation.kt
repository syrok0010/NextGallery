package com.syrok0010.nextgallery.feature.collection

import com.syrok0010.nextgallery.core.media.MediaItem

internal fun timelineMediaGridPresentation(tileActivity: (MediaItem) -> MediaTileActivity?) =
    MediaGridPresentation(
        zoomRange = MediaGridZoomRange.Full,
        groupingPolicy = TimelineMediaGridGroupingPolicy,
        tileContentFactory = TimelineMediaTileContentFactory(tileActivity),
    )

internal object TimelineMediaGridGroupingPolicy : MediaGridGroupingPolicy {
    override fun groupingFor(level: MediaGridZoomLevel): MediaGridGrouping = level.grouping
}

private class TimelineMediaTileContentFactory(
    private val activityFor: (MediaItem) -> MediaTileActivity?,
) : MediaTileContentFactory {
    override fun create(item: MediaItem, mode: MediaTileMode): MediaTileContent =
        MediaTileContent(
            showCopyBadges = mode == MediaTileMode.Detailed,
            showVideoBadge = mode == MediaTileMode.Detailed,
            activity = if (mode == MediaTileMode.Dense) null else activityFor(item),
        )
}
