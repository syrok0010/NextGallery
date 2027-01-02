package com.syrok0010.nextgallery.feature.collection

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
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
internal data class MediaTileFooterText(val primary: String, val secondary: String? = null)

@Immutable
internal data class MediaGridConfig(
    val zoomRange: MediaGridZoomRange = MediaGridZoomRange.Full,
    val grouped: Boolean = true,
    val showCopyBadges: Boolean = true,
    val showVideoBadge: Boolean = true,
    val tileActivity: ((MediaItem) -> MediaTileActivity?)? = null,
    val tileFooter: ((MediaItem) -> MediaTileFooterText?)? = null,
) {
    fun groupingFor(level: MediaGridZoomLevel): MediaGridGrouping =
        if (grouped) level.grouping else MediaGridGrouping.None

    fun showsCopyBadges(mode: MediaTileMode): Boolean =
        showCopyBadges && mode == MediaTileMode.Detailed

    fun showsVideoBadge(mode: MediaTileMode): Boolean =
        showVideoBadge && mode == MediaTileMode.Detailed

    /** Track snapshot reads per tile so an operation on another item does not invalidate this one. */
    fun tileActivityState(item: MediaItem, mode: MediaTileMode): State<MediaTileActivity?>? =
        if (mode == MediaTileMode.Dense) {
            null
        } else {
            tileActivity?.let { resolve ->
                derivedStateOf(structuralEqualityPolicy()) { resolve(item) }
            }
        }
}
