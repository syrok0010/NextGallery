package com.syrok0010.nextgallery.feature.library

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityBindings
import com.syrok0010.nextgallery.core.network.memories.MemoriesPhotoDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaLibraryProjectionTest {
    private val bindings = MediaIdentityBindings()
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

    @Test fun `album metadata enriches a local slot without moving it or adding slots`() {
        val outside = remote.copy(
            mediaId = MediaId("outside"),
            assetRef = MediaAssetRef.MemoriesFile(7),
        )
        val updated = remote.copy(etag = "album", isFavorite = true)
        val library = MediaLibraryProjection.project(
            listOf(local),
            mapOf(42L to updated, 7L to outside),
            emptyList(),
            bindings,
        )
        val combined = MediaAssetRef.LocalFirst(
            local.assetRef as MediaAssetRef.LocalContent,
            remote.assetRef as MediaAssetRef.MemoriesFile,
        )
        assertEquals(
            updated.copy(assetRef = combined),
            library.byId[remote.mediaId],
        )
        assertEquals(outside, library.byId[outside.mediaId])
        assertEquals(
            listOf(local.copy(assetRef = combined, isFavorite = true, etag = "album")),
            library.timelineItems(),
        )
    }

    @Test fun `identical aliases cannot override separate registry assignments`() {
        val phone = local.copy(mediaId = MediaId("other"), auid = "same", buid = "same")
        val cloud = remote.copy(auid = "same", buid = "same")
        val library = projectMediaLibrary(listOf(phone), listOf(cloud))
        assertEquals(listOf(cloud, phone), library.timelineItems())
        assertEquals(cloud, library.findByRemoteFileId(42L))
    }

    @Test fun `losing phone access keeps an observed copy outside the timeline`() {
        val library = MediaLibraryProjection.project(
            emptyList(),
            mapOf(42L to remote),
            emptyList(),
            bindings,
        )
        assertTrue(library.timelineItems().isEmpty())
        assertEquals(remote, library.byId[remote.mediaId])
    }

    @Test fun `reprojection with unchanged structure reuses MediaLibraryStructure reference`() {
        val first = MediaLibraryProjection.project(
            listOf(local),
            mapOf(42L to remote),
            listOf(42L),
            bindings,
        )
        val second = MediaLibraryProjection.project(
            listOf(local),
            mapOf(42L to remote.copy(etag = "updated", isFavorite = true)),
            listOf(42L),
            bindings,
            previous = first,
        )
        assertSame(first.structure, second.structure)
        assertEquals("updated", second.byId[remote.mediaId]?.etag)
    }

    @Test fun `cloud-only day additions keep localItems reference unchanged`() {
        val first = MediaLibraryProjection.project(
            listOf(local),
            mapOf(42L to remote),
            listOf(42L),
            bindings,
        )
        val extraCloud = remote.copy(
            mediaId = MediaId("cloud-only"),
            dayId = 18,
            assetRef = MediaAssetRef.MemoriesFile(99),
        )
        val second = MediaLibraryProjection.project(
            listOf(local),
            mapOf(42L to remote, 99L to extraCloud),
            listOf(42L, 99L),
            bindings,
            previous = first,
        )
        assertNotSame(first.structure, second.structure)
        assertSame(first.localItems, second.localItems)
    }
}
