package com.syrok0010.nextgallery.feature.collection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.feature.images.MediaImageRequestFactory

/** Shared by all visible tiles. Selection and operation state are read by each tile. */
internal class MediaTileContext(
    val selection: MediaSelection?,
    val viewer: ViewerTransitionCoordinator?,
    private val zoom: MediaGridZoomState,
    val config: MediaGridConfig,
    val labels: MediaTileLabels,
    val requestFactory: MediaImageRequestFactory,
) {
    val zoomLevel get() = zoom.settledLevel

    fun onTap(item: MediaItem) {
        zoom.onTileTap(item, selectionActive = selection?.active == true) {
            onMediaGridTileTap(it.mediaId, selection, viewer)
        }
    }
}

@Immutable
internal data class MediaTileLabels(
    val cloudCopy: String,
    val localCopy: String,
    val bothCopies: String,
    val videoBadge: String,
) {
    fun copyAvailability(hasLocal: Boolean, hasRemote: Boolean): String =
        when {
            hasLocal && hasRemote -> bothCopies
            hasLocal -> localCopy
            hasRemote -> cloudCopy
            else -> ""
        }
}

@Composable
internal fun rememberMediaTileLabels(): MediaTileLabels {
    val cloud = stringResource(R.string.media_cloud_copy)
    val local = stringResource(R.string.media_local_copy)
    val video = stringResource(R.string.media_video_badge)
    return remember(cloud, local, video) {
        MediaTileLabels(
            cloudCopy = cloud,
            localCopy = local,
            bothCopies = "$local, $cloud",
            videoBadge = video,
        )
    }
}
