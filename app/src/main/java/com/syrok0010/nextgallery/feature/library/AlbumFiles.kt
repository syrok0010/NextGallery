package com.syrok0010.nextgallery.feature.library

import com.syrok0010.nextgallery.core.media.MediaItem

/** An album page supplies metadata. A confirmed addition supplies only IDs. */
internal interface AlbumFiles {
    suspend fun observeAlbum(items: List<MediaItem>)

    /** Returns the IDs already known to the library. Unknown additions need a fresh page. */
    suspend fun retainAlbumFiles(fileIds: Set<Long>): Set<Long>
}
