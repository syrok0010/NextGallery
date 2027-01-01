package com.syrok0010.nextgallery.feature.upload

import com.syrok0010.nextgallery.core.media.*
import com.syrok0010.nextgallery.core.phone.PhoneVersion
import org.junit.Assert.*
import org.junit.Test

class UploadQueueTest {
    @Test fun `only local-only selections are uploaded and keep both URI roles`() {
        assertNull(uploadSelection(item("remote", MediaAssetRef.MemoriesFile(1))))
        assertNull(
            uploadSelection(
                item(
                    "merged",
                    MediaAssetRef.LocalFirst(local("merged"), MediaAssetRef.MemoriesFile(2)),
                ),
            ),
        )
        val selected = uploadSelection(item("local", local("external_primary/images/media/42")))!!
        assertEquals("content://media/external_primary/images/media/42", selected.contentUri)
        assertEquals("content://media/external/images/media/42", selected.identityUri)
        assertEquals(1L, selected.takenAtEpochSeconds)
    }

    @Test fun `upload mtime prefers timeline timestamp, falls back to modified, and drops invalid values`() {
        val dayX = 1_750_000_000L
        val copiedToday = 1_796_500_000L
        val selected = uploadSelection(
            item(
                "video",
                MediaAssetRef.LocalContent("content://media/external_primary/video/media/7", copiedToday, 42),
                takenAtEpochSeconds = dayX,
            ),
        )!!
        assertEquals(dayX, selected.copy(stamp = PhoneVersion(42, copiedToday, 1)).uploadMtimeSeconds())

        val withoutTaken = UploadSelection(
            local = MediaAssetRef.LocalContent("content://media/external_primary/video/media/8", dayX, 42),
            displayName = "clip.mp4",
            mimeType = "video/mp4",
            stamp = PhoneVersion(42, dayX + 10, 1),
        )
        assertEquals(dayX + 10, withoutTaken.uploadMtimeSeconds())
        assertEquals(dayX, withoutTaken.copy(stamp = PhoneVersion(42, 86_400L, 1)).uploadMtimeSeconds())
        assertNull(
            UploadSelection(
                local = MediaAssetRef.LocalContent("content://media/external_primary/video/media/9", 86_400L, 42),
                displayName = "clip.mp4",
                mimeType = "video/mp4",
                takenAtEpochSeconds = 1L,
            ).uploadMtimeSeconds(),
        )
    }
    private fun local(name: String) = MediaAssetRef.LocalContent("content://media/$name", 1, 1)

    private fun item(name: String, asset: MediaAssetRef, takenAtEpochSeconds: Long = 1) =
        MediaItem(
            mediaId = MediaId(name),
            dayId = 1,
            displayName = "$name.jpg",
            mimeType = "image/jpeg",
            width = null,
            height = null,
            etag = null,
            livePhotoId = null,
            auid = null,
            buid = null,
            sharedBy = null,
            takenAtEpochSeconds = takenAtEpochSeconds,
            isVideo = false,
            videoDurationSeconds = null,
            isFavorite = false,
            isHidden = false,
            assetRef = asset,
        )
}
