package com.syrok0010.nextgallery.feature.collection

import androidx.compose.runtime.Immutable
import com.syrok0010.nextgallery.core.media.MediaItem

/** Text and overlay policy supplied by the collection that owns a media tile. */
@Immutable
internal data class MediaTileContent(
    val primaryText: String? = null,
    val secondaryText: String? = null,
    val showCopyBadges: Boolean = false,
    val showVideoBadge: Boolean = false,
)

internal interface MediaTileContentFactory {
    fun create(item: MediaItem, zoomLevel: MediaGridZoomLevel): MediaTileContent
}

internal object TimelineMediaTileContentFactory : MediaTileContentFactory {
    override fun create(item: MediaItem, zoomLevel: MediaGridZoomLevel): MediaTileContent =
        MediaTileContent(
            showCopyBadges = zoomLevel.grouping == MediaGridGrouping.Days,
            showVideoBadge = zoomLevel.grouping == MediaGridGrouping.Days,
        )
}
