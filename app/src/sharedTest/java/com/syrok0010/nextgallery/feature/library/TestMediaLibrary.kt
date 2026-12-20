package com.syrok0010.nextgallery.feature.library

import com.syrok0010.nextgallery.core.media.MediaItem

internal fun MediaLibraryIndex.seed(items: List<MediaItem>) {
    publish(items.associateBy { it.mediaId })
}
