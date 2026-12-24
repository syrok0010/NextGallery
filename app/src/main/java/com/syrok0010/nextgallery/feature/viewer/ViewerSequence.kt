package com.syrok0010.nextgallery.feature.viewer

import com.syrok0010.nextgallery.core.media.MediaId

internal class ViewerSequence(val ids: List<MediaId>) {
    private val pageIndexByMediaId = ids.withIndex().associate { it.value to it.index }

    operator fun contains(mediaId: MediaId): Boolean = mediaId in pageIndexByMediaId

    fun pageIndex(mediaId: MediaId): Int? = pageIndexByMediaId[mediaId]

    fun pageKey(page: Int): String = ids[page].value
}
