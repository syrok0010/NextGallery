package com.syrok0010.nextgallery.feature.viewer

import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem

internal class ViewerSequence(
    val items: List<MediaItem>,
    private val pageIndexByMediaId: Map<MediaId, Int>,
) {
    operator fun contains(mediaId: MediaId): Boolean = mediaId in pageIndexByMediaId

    fun pageIndex(mediaId: MediaId): Int? = pageIndexByMediaId[mediaId]

    fun pageKey(page: Int): String = items[page].mediaId.value

    fun item(mediaId: MediaId): MediaItem? = pageIndexByMediaId[mediaId]?.let(items::get)

    companion object {
        val Empty = ViewerSequence(
            items = emptyList(),
            pageIndexByMediaId = emptyMap(),
        )
    }
}
