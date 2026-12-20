package com.syrok0010.nextgallery.feature.library

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.network.memories.MemoriesPhotoDto
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaLibraryProjectionTest {
    private val remote = MemoriesPhotoDto(
        fileid = 42,
        dayid = 20,
        epoch = 1_728_000,
    ).toMemoriesMediaItem(MediaId("shared"))

    private val local = remote.copy(
        dayId = 19,
        takenAtEpochSeconds = 1_641_600,
        assetRef = MediaAssetRef.LocalContent("content://media/external/images/media/7", 100, 1),
    )

    @Test fun `album metadata enriches a local slot without moving it or adding slots`() =
        runTest {
            val outside = remote.copy(
                mediaId = MediaId("outside"),
                assetRef = MediaAssetRef.MemoriesFile(7),
            )
            val library = projectMediaLibrary(listOf(local), emptyList())
                .withObservedCopies(listOf(remote.copy(isFavorite = true), outside))
            val combined = MediaAssetRef.LocalFirst(
                local.assetRef as MediaAssetRef.LocalContent,
                remote.assetRef as MediaAssetRef.MemoriesFile,
            )
            assertEquals(
                remote.copy(assetRef = combined, isFavorite = true),
                library.byId[remote.mediaId],
            )
            assertEquals(outside, library.byId[outside.mediaId])
            assertEquals(listOf(local.copy(assetRef = combined, isFavorite = true)), library.items)
        }

    @Test fun `losing phone access keeps an observed copy outside the timeline`() =
        runTest {
            val library = projectMediaLibrary(
                emptyList(),
                emptyList(),
            ).withObservedCopies(listOf(remote))
            assertTrue(library.items.isEmpty())
            assertEquals(remote, library.byId[remote.mediaId])
        }
}
