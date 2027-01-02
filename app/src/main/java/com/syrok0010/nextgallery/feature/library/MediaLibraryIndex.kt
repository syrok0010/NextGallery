package com.syrok0010.nextgallery.feature.library

import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.feature.library.local.LocalMediaIndexProgress
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal data class LocalLibraryStatus(
    val hasAccess: Boolean = false,
    val loading: Boolean = false,
    val initial: Boolean = false,
    val progress: LocalMediaIndexProgress? = null,
    val failed: Boolean = false,
)

/** Read-only view shared by albums and operations, independent of the timeline layout. */
internal interface MediaLibraryIndex {
    val current: CanonicalMediaLibrary
    val changes: Flow<CanonicalMediaLibrary>
    val localStatus: StateFlow<LocalLibraryStatus>

    val structures: Flow<CanonicalMediaLibrary>
    val localItems: Flow<List<MediaItem>>
        get() = structures.map { it.localItems }.distinctUntilChanged { a, b -> a === b }

    fun observe(id: MediaId): Flow<MediaItem?> = changes.map { it.byId[id] }.distinctUntilChanged()

    operator fun get(mediaId: MediaId): MediaItem? = current.byId[mediaId]

    fun findByRemoteFileId(fileId: Long): MediaItem? = current.findByRemoteFileId(fileId)
}
