package com.syrok0010.nextgallery.feature.library

import com.syrok0010.nextgallery.app.library.MediaLibraryState
import com.syrok0010.nextgallery.app.library.MediaLibraryStore
import com.syrok0010.nextgallery.core.media.MediaIdentityBindings
import com.syrok0010.nextgallery.core.media.MediaItem
import kotlinx.collections.immutable.toPersistentHashMap

internal fun MediaLibraryStore.seed(items: List<MediaItem>) {
    val structure = MediaLibraryStructure(
        items.map(::TimelinePosition),
        items.mapNotNull { item -> item.remoteFileId?.let { it to item.mediaId } }.toMap(),
    )
    val library =
        CanonicalMediaLibrary(structure, items.associateBy { it.mediaId }.toPersistentHashMap())
    publish(MediaLibraryState(library))
}

/** In these fixtures all supplied cloud files have a timeline slot. */
internal fun projectMediaLibrary(
    localItems: List<MediaItem>,
    remoteItems: List<MediaItem>,
): CanonicalMediaLibrary {
    val files = remoteItems.associateBy { requireNotNull(it.remoteFileId) }
    return MediaLibraryProjection().project(
        localItems,
        CloudFiles(files),
        files.keys.toList(),
        MediaIdentityBindings(),
    )
}
