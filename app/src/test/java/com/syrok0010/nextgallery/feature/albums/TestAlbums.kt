package com.syrok0010.nextgallery.feature.albums

import com.syrok0010.nextgallery.app.library.MediaLibraryStore
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.network.NextcloudFixture
import com.syrok0010.nextgallery.core.transfer.EnqueueResult
import com.syrok0010.nextgallery.feature.library.AlbumFiles
import com.syrok0010.nextgallery.feature.library.CanonicalMediaLibrary
import com.syrok0010.nextgallery.feature.library.LocalLibraryStatus
import com.syrok0010.nextgallery.feature.library.seed
import com.syrok0010.nextgallery.feature.upload.UploadAlbum
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

internal fun NextcloudFixture.albums(
    scope: CoroutineScope,
    library: MediaLibraryStore = MediaLibraryStore().apply {
        publishLocalStatus(LocalLibraryStatus(hasAccess = true))
    },
    files: AlbumFiles = library.albumFiles(),
    catalog: suspend () -> RemoteAlbumsCatalog = { RemoteAlbumsCatalog(emptyList()) },
    contents: (AlbumLocation.Remote) -> Flow<AlbumContentsBatch> = {
        flowOf(AlbumContentsBatch(emptyList(), 0))
    },
    enqueue: suspend (
        Collection<MediaId>,
        UploadAlbum,
    ) -> EnqueueResult = { ids, _ -> EnqueueResult.Accepted(ids.size) },
    refreshLocal: () -> Unit = {},
): Albums {
    val delegate = writer
    val remote = object : RemoteAlbums by delegate {
        override suspend fun loadCatalog() = catalog()
        override fun loadContents(location: AlbumLocation.Remote) = contents(location)
    }
    return Albums(
        credentials,
        remote,
        library,
        scope,
        enqueue,
        files,
        refreshLocal,
    )
}

internal fun MediaLibraryStore.observeAlbumForTest(items: List<MediaItem>) {
    seed((current.byId + items.associateBy { it.mediaId }).values.toList())
}

internal fun MediaLibraryStore.albumFiles(
    observe: (List<MediaItem>) -> Unit = this::observeAlbumForTest,
) = object : AlbumFiles {
    override val current get() = this@albumFiles.current
    override suspend fun observeAlbum(items: List<MediaItem>, atStart: CanonicalMediaLibrary) =
        observe(items)

    override suspend fun retainAlbumFiles(fileIds: Set<Long>) =
        fileIds.intersect(current.byFileId.keys)
}
