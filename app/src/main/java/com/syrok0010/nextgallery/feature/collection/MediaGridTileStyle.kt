package com.syrok0010.nextgallery.feature.collection

import androidx.compose.runtime.Composable
import com.syrok0010.nextgallery.core.media.MediaItem

/** Supplies screen-specific content while the grid keeps tile interaction and selection shared. */
internal interface MediaGridTileStyle {
    fun showBadges(zoomLevel: MediaGridZoomLevel): Boolean = zoomLevel.showBadges

    @Composable
    fun Footer(item: MediaItem)
}

internal object TimelineMediaGridTileStyle : MediaGridTileStyle {
    @Composable
    override fun Footer(item: MediaItem) = Unit
}
