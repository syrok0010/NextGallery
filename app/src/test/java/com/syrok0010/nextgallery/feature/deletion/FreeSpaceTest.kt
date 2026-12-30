package com.syrok0010.nextgallery.feature.deletion

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentity
import com.syrok0010.nextgallery.core.media.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeSpaceTest {
    @Test fun `candidates require both local and confirmed cloud copies`() {
        val local = item("local", MediaAssetRef.LocalContent("content://local", 1, 10))
        val remote = item("remote", MediaAssetRef.MemoriesFile(2))
        val merged = item(
            "merged",
            MediaAssetRef.LocalFirst(
                MediaAssetRef.LocalContent("content://merged", 1, 10),
                MediaAssetRef.MemoriesFile(3),
            ),
        )

        assertEquals(listOf(merged), freeSpaceCandidates(listOf(local, remote, merged)))
        assertTrue(freeSpaceDeletionTargets(listOf(local, remote)).isEmpty())
        val request = freeSpaceDeletionTargets(listOf(local, remote, merged, merged))
        assertEquals(listOf("content://merged"), request.requestUris)
        val target = request.single()
        assertEquals(MediaIdentity(merged.mediaId, "content://merged", 3), target.identity)
        assertTrue(target.requiresVerification)
        assertTrue(request.cloudDeleteIds.isEmpty())
    }

    @Test fun `default sorting puts largest local copies first`() {
        val items = listOf(
            item("small", local("small", 20), takenAt = 30),
            item("large", local("large", 100), takenAt = 10),
            item("middle", local("middle", 50), takenAt = 20),
        )

        assertEquals(
            listOf("large", "middle", "small"),
            sortFreeSpaceCandidates(items, FreeSpaceSort.SizeDescending).map { it.mediaId.value },
        )
        assertEquals(
            listOf("large", "middle", "small"),
            sortFreeSpaceCandidates(items, FreeSpaceSort.DateOldest).map { it.mediaId.value },
        )
        assertEquals(
            listOf("small", "middle", "large"),
            sortFreeSpaceCandidates(items, FreeSpaceSort.DateNewest).map { it.mediaId.value },
        )
    }

    @Test fun `calendar day outranks timestamp and missing times come last within their day`() {
        val early = item("early", local("early", 20), takenAt = 100)
        val late = item("late", local("late", 20), takenAt = 200)
        val unknown = item("unknown", local("unknown", 20)).copy(takenAtEpochSeconds = null)
        val nextDay = item("next", local("next", 20), takenAt = 50).copy(dayId = 2)
        val items = listOf(unknown, late, nextDay, early)

        assertEquals(
            listOf(early, late, unknown, nextDay),
            sortFreeSpaceCandidates(items, FreeSpaceSort.DateOldest),
        )
        assertEquals(
            listOf(nextDay, late, early, unknown),
            sortFreeSpaceCandidates(items, FreeSpaceSort.DateNewest),
        )
        assertEquals(
            listOf(nextDay, late, early, unknown),
            sortFreeSpaceCandidates(items, FreeSpaceSort.SizeDescending),
        )
    }

    @Test fun `cleanup keeps each local target once in selection order`() {
        val first = item("first", local("uri-1", 10))
        val second = item("second", local("uri-2", 20, fileId = 2))
        val remote = item("remote", MediaAssetRef.MemoriesFile(2))
        val targets = freeSpaceDeletionTargets(listOf(first, remote, second, first))

        assertEquals(listOf(first.mediaId, second.mediaId), targets.mediaIds)
        assertEquals(listOf("uri-1", "uri-2"), targets.requestUris)
        assertEquals(listOf(1L, 2L), targets.map { it.identity.fileId })
        assertTrue(targets.all { it.requiresVerification })
        assertTrue(targets.cloudDeleteIds.isEmpty())
    }

    private fun item(id: String, asset: MediaAssetRef, takenAt: Long = 1) =
        MediaItem(
            mediaId = MediaId(id),
            dayId = 1,
            displayName = id,
            mimeType = "image/jpeg",
            width = 10,
            height = 10,
            etag = null,
            livePhotoId = null,
            auid = null,
            buid = null,
            sharedBy = null,
            takenAtEpochSeconds = takenAt,
            isVideo = false,
            videoDurationSeconds = null,
            isFavorite = false,
            isHidden = false,
            assetRef = asset,
        )

    private fun local(uri: String, size: Long, fileId: Long = 1) =
        MediaAssetRef.LocalFirst(
            MediaAssetRef.LocalContent(uri, modifiedAtEpochSeconds = 1, sizeBytes = size),
            MediaAssetRef.MemoriesFile(fileId),
        )
}
