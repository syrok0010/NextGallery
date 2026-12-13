package com.syrok0010.nextgallery.feature.images

import coil3.request.CachePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteMediaCachePolicyTest {
    @Test
    fun `versioned policy enables memory and disk cache with stable key`() {
        val first = remoteMediaCachePolicy(
            fileId = 42,
            purpose = MediaImagePurpose.Original,
            etag = "e1",
        )
        val second = remoteMediaCachePolicy(
            fileId = 42,
            purpose = MediaImagePurpose.Original,
            etag = " \"e1\" ",
        )

        assertEquals(CachePolicy.ENABLED, first.memoryCachePolicy)
        assertEquals(CachePolicy.ENABLED, first.diskCachePolicy)
        assertEquals(first.cacheKey, second.cacheKey)
        val key = requireNotNull(first.cacheKey)
        assertTrue(key.contains("42"))
        assertTrue(key.contains(MediaImagePurpose.Original.name))
        assertTrue(key.contains("e1"))
    }

    @Test
    fun `cache key separates fileId, purpose, and etag`() {
        val originalE1 = remoteMediaCachePolicy(42, MediaImagePurpose.Original, "e1").cacheKey
        val originalE2 = remoteMediaCachePolicy(42, MediaImagePurpose.Original, "e2").cacheKey
        val otherFile = remoteMediaCachePolicy(43, MediaImagePurpose.Original, "e1").cacheKey
        val videoPoster = remoteMediaCachePolicy(42, MediaImagePurpose.DetailPreview, "e1").cacheKey

        assertNotEquals(originalE1, originalE2)
        assertNotEquals(originalE1, otherFile)
        assertNotEquals(originalE1, videoPoster)
    }

    @Test
    fun `missing or blank etag disables memory and disk cache`() {
        listOf(null, "", "   ", "\"\"", " \" \" ").forEach { etag ->
            val policy = remoteMediaCachePolicy(
                fileId = 42,
                purpose = MediaImagePurpose.Original,
                etag = etag,
            )

            assertNull("Expected null cacheKey for etag=$etag", policy.cacheKey)
            assertEquals(CachePolicy.DISABLED, policy.memoryCachePolicy)
            assertEquals(CachePolicy.DISABLED, policy.diskCachePolicy)
        }
    }

    @Test
    fun `cache key never contains credential secrets`() {
        val key = requireNotNull(
            remoteMediaCachePolicy(
                fileId = 42,
                purpose = MediaImagePurpose.DetailPreview,
                etag = "etag-v1",
            ).cacheKey,
        )

        assertFalse(key.contains("Basic"))
        assertFalse(key.contains("Authorization"))
        assertFalse(key.contains("secret"))
    }
}
