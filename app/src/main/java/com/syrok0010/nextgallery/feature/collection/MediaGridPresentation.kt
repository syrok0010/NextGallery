package com.syrok0010.nextgallery.feature.collection

internal fun interface MediaGridGroupingPolicy {
    fun groupingFor(level: MediaGridZoomLevel): MediaGridGrouping
}

internal class MediaGridPresentation(
    val zoomRange: MediaGridZoomRange,
    val groupingPolicy: MediaGridGroupingPolicy,
    val tileContentFactory: MediaTileContentFactory,
)
