package com.syrok0010.nextgallery.feature.collection

import com.syrok0010.nextgallery.core.media.MediaItem

internal fun interface MediaGridGroupingPolicy {
    fun groupingFor(level: MediaGridZoomLevel): MediaGridGrouping
}

internal object TimelineMediaGridGroupingPolicy : MediaGridGroupingPolicy {
    override fun groupingFor(level: MediaGridZoomLevel): MediaGridGrouping = level.grouping
}

internal class MediaGridPresentation(
    val groupingPolicy: MediaGridGroupingPolicy,
    val tileContentFactory: MediaTileContentFactory,
    val tileActivity: ((MediaItem) -> MediaTileActivity?)? = null,
)

internal fun timelineMediaGridPresentation(tileActivity: (MediaItem) -> MediaTileActivity?) =
    MediaGridPresentation(
        groupingPolicy = TimelineMediaGridGroupingPolicy,
        tileContentFactory = TimelineMediaTileContentFactory,
        tileActivity = tileActivity,
    )
