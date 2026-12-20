package com.syrok0010.nextgallery.feature.library

import com.syrok0010.nextgallery.app.library.MediaLibraryState
import com.syrok0010.nextgallery.app.library.MediaLibraryStore
import com.syrok0010.nextgallery.core.media.MediaItem

internal fun MediaLibraryStore.seed(items: List<MediaItem>) {
    publish(MediaLibraryState(CanonicalMediaLibrary(items)))
}
