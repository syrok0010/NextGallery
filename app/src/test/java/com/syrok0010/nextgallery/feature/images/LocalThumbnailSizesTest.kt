package com.syrok0010.nextgallery.feature.images

import org.junit.Assert.assertEquals
import org.junit.Test

class LocalThumbnailSizesTest {
    @Test
    fun `computes native-sharp screen-derived buckets for FHD+ and QHD+ phones`() {
        assertEquals(
            LocalThumbnailSizes(largePx = 576, canonicalPx = 384, compactPx = 192, densePx = 96),
            LocalThumbnailSizes.fromPortraitWidth(1080),
        )
        assertEquals(
            LocalThumbnailSizes(largePx = 768, canonicalPx = 512, compactPx = 256, densePx = 128),
            LocalThumbnailSizes.fromPortraitWidth(1440),
        )
    }

    @Test
    fun `clamps very small and tablet widths into bounded ranges`() {
        assertEquals(
            LocalThumbnailSizes(largePx = 384, canonicalPx = 320, compactPx = 128, densePx = 96),
            LocalThumbnailSizes.fromPortraitWidth(720),
        )
        assertEquals(
            LocalThumbnailSizes(largePx = 768, canonicalPx = 512, compactPx = 256, densePx = 160),
            LocalThumbnailSizes.fromPortraitWidth(2160),
        )
    }
}
