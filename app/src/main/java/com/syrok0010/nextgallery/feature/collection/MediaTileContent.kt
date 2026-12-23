package com.syrok0010.nextgallery.feature.collection

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.structuralEqualityPolicy
import com.syrok0010.nextgallery.core.media.MediaItem

internal enum class MediaTileMode { Dense, Compact, Detailed }

internal fun MediaGridZoomLevel.tileMode(selectionActive: Boolean): MediaTileMode =
    when {
        zoomsOnTap && !selectionActive -> MediaTileMode.Dense
        grouping == MediaGridGrouping.Days -> MediaTileMode.Detailed
        else -> MediaTileMode.Compact
    }

@Immutable
internal data class MediaTileContent(
    val primaryText: String? = null,
    val secondaryText: String? = null,
    val showCopyBadges: Boolean = false,
    val showVideoBadge: Boolean = false,
    val activity: MediaTileActivity? = null,
)

internal interface MediaTileContentFactory {
    fun create(item: MediaItem, mode: MediaTileMode): MediaTileContent
}

/** Track snapshot reads per tile so an operation on another item does not invalidate this one. */
internal fun MediaTileContentFactory.contentState(item: MediaItem, mode: MediaTileMode) =
    derivedStateOf(structuralEqualityPolicy()) { create(item, mode) }

internal class TimelineMediaTileContentFactory(
    private val activityFor: (MediaItem) -> MediaTileActivity?,
) : MediaTileContentFactory {
    override fun create(item: MediaItem, mode: MediaTileMode): MediaTileContent =
        MediaTileContent(
            showCopyBadges = mode == MediaTileMode.Detailed,
            showVideoBadge = mode == MediaTileMode.Detailed,
            activity = if (mode == MediaTileMode.Dense) null else activityFor(item),
        )
}
