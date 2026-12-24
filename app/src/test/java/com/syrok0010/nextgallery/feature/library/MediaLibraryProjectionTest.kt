package com.syrok0010.nextgallery.feature.library

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityBindings
import com.syrok0010.nextgallery.core.network.memories.MemoriesPhotoDto
import org.junit.Assert.assertEquals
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
        val library = MediaLibraryProjection().project(
            listOf(local),
            CloudFiles(mapOf(42L to updated, 7L to outside)),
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

    @Test fun `metadata changes reach the index and existing slots with the same membership`() {
        val projection = MediaLibraryProjection()
        val locals = listOf(local)
        val slots = listOf(42L)
        val files = CloudFiles(mapOf(42L to remote))
        val initial = projection.project(locals, files, slots, bindings)
        val changed = remote.copy(etag = "new", isFavorite = true)
        val updated = projection.project(locals, files.observe(mapOf(42L to changed)), slots, bindings)
        assertTrue(initial.byFileId === updated.byFileId)
        assertTrue(initial.timeline === updated.timeline)
        val item = initial.timelineItems().single().copy(etag = "new", isFavorite = true)
        assertEquals(item, updated.findByRemoteFileId(42L))
        assertEquals(item, updated.byId[local.mediaId])
        assertEquals(item, updated.timelineItems().single())
    }

    @Test fun `skipped metadata publications are recovered and a changed date rebuilds the order`() {
        val projection = MediaLibraryProjection()
        val second = remote.copy(mediaId = MediaId("second"), assetRef = MediaAssetRef.MemoriesFile(7))
        val files = CloudFiles(mapOf(42L to remote, 7L to second))
        val slots = listOf(42L, 7L)
        val initial = projection.project(emptyList(), files, slots, bindings)
        val edited = files.observe(mapOf(7L to second.copy(isFavorite = true)))
            .observe(mapOf(42L to remote.copy(etag = "new")))
        val updated = projection.project(emptyList(), edited, slots, bindings)
        assertTrue(initial.structure === updated.structure)
        assertEquals(true, updated.findByRemoteFileId(7L)?.isFavorite)
        assertEquals("new", updated.findByRemoteFileId(42L)?.etag)
        assertEquals(second, initial.findByRemoteFileId(7L))

        val moved = edited.observe(mapOf(42L to remote.copy(dayId = 99)))
        val rebuilt = projection.project(emptyList(), moved, slots, bindings)
        assertTrue(updated.structure !== rebuilt.structure)
        assertEquals(99, rebuilt.timeline.first().dayId)
    }

    @Test fun `identical aliases cannot override separate registry assignments`() {
        val phone = local.copy(mediaId = MediaId("other"), auid = "same", buid = "same")
        val cloud = remote.copy(auid = "same", buid = "same")
        val library = projectMediaLibrary(listOf(phone), listOf(cloud))
        assertEquals(listOf(cloud, phone), library.timelineItems())
        assertEquals(cloud, library.findByRemoteFileId(42L))
    }

    @Test fun `losing phone access keeps an observed copy outside the timeline`() {
        val library = MediaLibraryProjection().project(
            emptyList(),
            CloudFiles(mapOf(42L to remote)),
            emptyList(),
            bindings,
        )
        assertTrue(library.timelineItems().isEmpty())
        assertEquals(remote, library.byId[remote.mediaId])
    }
}
