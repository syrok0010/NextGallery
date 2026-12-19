package com.syrok0010.nextgallery.app.ui

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class FreeSpaceFormattingTest {
    @Test
    fun formatsMediaStoreBytesWithTheCorrectUnit() {
        assertEquals(
            String.format(Locale.getDefault(), "%.1f MB", 891.828634),
            891_828_634L.formatBytes(),
        )
    }

    @Test
    fun formatsSmallAndLargeValues() {
        assertEquals("999 B", 999L.formatBytes())
        assertEquals(
            String.format(Locale.getDefault(), "%.1f GB", 1.0),
            1_000_000_000L.formatBytes(),
        )
    }
}
