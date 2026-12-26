package com.syrok0010.nextgallery.feature.library

import com.syrok0010.nextgallery.app.library.MediaLibraryStore
import com.syrok0010.nextgallery.core.media.MediaIdentityBindings
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.core.media.remoteCopy
import com.syrok0010.nextgallery.feature.timeline.TimelineSnapshotAssembler
import kotlinx.coroutines.runBlocking

internal fun MediaLibraryStore.seed(items: List<MediaItem>) =
    runBlocking {
        val local = items.mapNotNull { item -> item.localCopy?.let { item.copy(assetRef = it) } }
        val remote = items.mapNotNull { item -> item.remoteCopy?.let { item.copy(assetRef = it) } }
        replaceLocal(local)
        refreshTimeline(TimelineSnapshotAssembler.assembleLocal(remote))
    }

/** In these fixtures all supplied cloud files have a timeline slot. */
internal fun projectMediaLibrary(
    localItems: List<MediaItem>,
    remoteItems: List<MediaItem>,
): CanonicalMediaLibrary {
    val files = remoteItems.associateBy { requireNotNull(it.remoteFileId) }
    return MediaLibraryProjection.project(
        localItems,
        files,
        files.keys.toList(),
        MediaIdentityBindings(),
    )
}
