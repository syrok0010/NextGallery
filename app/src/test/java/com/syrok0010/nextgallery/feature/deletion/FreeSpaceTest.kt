package com.syrok0010.nextgallery.feature.deletion

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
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
        val request = freeSpaceDeleteChunks(listOf(local, remote, merged, merged)).single()
        assertEquals(listOf("content://merged"), request.contentUris)
        assertEquals(mapOf("content://merged" to 3L), request.backups)
        assertTrue(request.fileIds.isEmpty())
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

    @Test fun `delete requests are split into MediaStore sized chunks`() {
        val items = (0 until MAX_MEDIASTORE_REQUEST + 1).map { index ->
            item("media-$index", local("content-$index", index.toLong() + 1))
        }

        val chunks = freeSpaceDeleteChunks(items)

        assertEquals(2, chunks.size)
        assertEquals(MAX_MEDIASTORE_REQUEST, chunks.first().contentUris.size)
        assertEquals(1, chunks.last().contentUris.size)
        assertTrue(chunks.all { it.fileIds.isEmpty() })
        chunks.forEach { assertEquals(it.contentUris, it.backups.keys.toList()) }
        assertEquals(items.first().mediaId.value, chunks.first().mediaIds.first())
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

    private fun local(uri: String, size: Long) =
        MediaAssetRef.LocalFirst(
            MediaAssetRef.LocalContent(uri, modifiedAtEpochSeconds = 1, sizeBytes = size),
            MediaAssetRef.MemoriesFile(1),
        )
}
