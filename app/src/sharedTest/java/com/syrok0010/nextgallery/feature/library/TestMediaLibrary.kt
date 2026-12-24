package com.syrok0010.nextgallery.feature.library

import com.syrok0010.nextgallery.app.library.MediaLibraryState
import com.syrok0010.nextgallery.app.library.MediaLibraryStore
import com.syrok0010.nextgallery.core.media.MediaIdentityBindings
import com.syrok0010.nextgallery.core.media.MediaItem

internal fun MediaLibraryStore.seed(items: List<MediaItem>) {
    publish(MediaLibraryState(CanonicalMediaLibrary(items)))
}

/** In these fixtures all supplied cloud files have a timeline slot. */
internal fun projectMediaLibrary(
    localItems: List<MediaItem>,
    remoteItems: List<MediaItem>,
): CanonicalMediaLibrary {
    val files = remoteItems.associateBy { requireNotNull(it.remoteFileId) }
    return MediaLibraryProjection().project(
        localItems,
        files,
        files.keys.toList(),
        MediaIdentityBindings(),
    )
}
