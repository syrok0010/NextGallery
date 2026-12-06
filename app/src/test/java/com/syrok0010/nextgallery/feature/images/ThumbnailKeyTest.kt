package com.syrok0010.nextgallery.feature.images

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.session.AccountCredentials
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ThumbnailKeyTest {
    @Test
    fun `coil cache key is stable for the same thumbnail identity`() {
        val first = thumbnailKey()
        val second = thumbnailKey()

        assertEquals(first.coilMemoryCacheKey(), second.coilMemoryCacheKey())
    }

    @Test
    fun `coil cache key separates etags and sizes`() {
        val original = thumbnailKey()

        assertNotEquals(
            original.coilMemoryCacheKey(),
            thumbnailKey(etag = "new-etag").coilMemoryCacheKey(),
        )
        assertNotEquals(
            original.coilMemoryCacheKey(),
            thumbnailKey(width = 340, height = 340).coilMemoryCacheKey(),
        )
    }

    @Test
    fun `thumbnail request keys by file and etag`() {
        fun key(fileId: Long = 42, etag: String = "etag") = thumbnailRequest(
            credentials = AccountCredentials("https://cloud.example.com", "user", "secret", "user"),
            fileId = fileId,
            etag = etag,
        ).key.coilMemoryCacheKey()

        assertNotEquals(key(), key(fileId = 43))
        assertNotEquals(key(), key(etag = "new-etag"))
    }

    @Test
    fun `local cache key changes when MediaStore copy is modified`() {
        val original = MediaAssetRef.LocalContent(
            contentUri = "content://media/external/images/media/42",
            modifiedAtEpochSeconds = 1_700_000_000,
            sizeBytes = 1,
        )
        val modified = original.copy(modifiedAtEpochSeconds = 1_700_000_001)

        assertEquals(original.coilCacheKey(), original.copy().coilCacheKey())
        assertNotEquals(original.coilCacheKey(), modified.coilCacheKey())
    }

    @Test
    fun `reindexing changes the memory key without a file edit`() {
        val original = thumbnailKey().copy(indexedAtEpochSeconds = 100)
        val reindexed = original.copy(indexedAtEpochSeconds = 200)

        assertNotEquals(original.coilMemoryCacheKey(), reindexed.coilMemoryCacheKey())
        assertEquals(
            reindexed.coilMemoryCacheKey(),
            thumbnailRequest(
                AccountCredentials("https://cloud.example.com", "user", "secret", "user"),
                reindexed.fileId, reindexed.etag,
                indexedAtEpochSeconds = reindexed.indexedAtEpochSeconds,
            ).key.coilMemoryCacheKey(),
        )
    }

    @Test
    fun `msize preview box targets short side 256 across aspect ratios and clamps panoramas`() {
        assertEquals(340, memoriesMsizePreviewBox(256, sourceWidth = 4000, sourceHeight = 3000))
        assertEquals(340, memoriesMsizePreviewBox(256, sourceWidth = 3000, sourceHeight = 4000))
        assertEquals(454, memoriesMsizePreviewBox(256, sourceWidth = 3840, sourceHeight = 2160))
        assertEquals(255, memoriesMsizePreviewBox(256, sourceWidth = 1000, sourceHeight = 1000))
        assertEquals(
            REMOTE_LARGE_PREVIEW_SIZE_PX,
            memoriesMsizePreviewBox(256, sourceWidth = 10_000, sourceHeight = 1000),
        )
        assertEquals(256, memoriesMsizePreviewBox(256, sourceWidth = null, sourceHeight = null))
        assertEquals(256, memoriesMsizePreviewBox(256, sourceWidth = 0, sourceHeight = 3000))
    }

    @Test
    fun `canonical remote request carries aspect-derived msize box`() {
        val req = canonicalRemoteThumbnailRequest(
            credentials = AccountCredentials("https://cloud.example.com", "user", "secret", "user"),
            fileId = 42,
            etag = "etag",
            sourceWidth = 4000,
            sourceHeight = 3000,
            indexedAtEpochSeconds = 123L,
        )
        assertEquals(340, req.key.width)
        assertEquals(340, req.key.height)
    }

    private fun thumbnailKey(
        width: Int = REMOTE_CANONICAL_MIN_SIDE_PX,
        height: Int = REMOTE_CANONICAL_MIN_SIDE_PX,
        etag: String? = "etag",
    ): ThumbnailKey =
        ThumbnailKey(
            fileId = 42,
            width = width,
            height = height,
            etag = etag,
        )
}
