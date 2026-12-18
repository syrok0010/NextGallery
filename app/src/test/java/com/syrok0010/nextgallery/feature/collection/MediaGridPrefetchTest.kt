package com.syrok0010.nextgallery.feature.collection

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaGridPrefetchTest {
    private val day = LocalDate.of(2026, 11, 29).toEpochDay().toInt()

    @Test
    fun `scrolling down prefetches ahead local items before behind items and skips remote-only`() {
        val layout = layoutOf(
            localSlot("l0", 0),
            localSlot("l1", 1),
            localSlot("l2", 2),
            localSlot("l3", 3),
            remoteSlot("r4", 4),
            localFirstSlot("lf5", 5),
            placeholderSlot(6),
            localSlot("l7", 7),
        )

        val candidates = selectLocalPrefetchCandidates(
            layout = layout,
            visibleSlots = 1..2,
            columns = 2,
            scrollingDown = true,
        )

        assertEquals(
            listOf(MediaId("l3"), MediaId("lf5"), MediaId("l7"), MediaId("l0")),
            candidates.map { it.mediaId },
        )
    }

    @Test
    fun `scrolling up prefetches items above viewport before items below`() {
        val layout = layoutOf(
            localSlot("l0", 0),
            localSlot("l1", 1),
            localSlot("l2", 2),
            localSlot("l3", 3),
            localSlot("l4", 4),
            localSlot("l5", 5),
        )

        val candidates = selectLocalPrefetchCandidates(
            layout = layout,
            visibleSlots = 2..3,
            columns = 2,
            scrollingDown = false,
        )

        assertEquals(
            listOf(MediaId("l1"), MediaId("l0"), MediaId("l4"), MediaId("l5")),
            candidates.map { it.mediaId },
        )
    }

    @Test
    fun `dense zoom levels including 12 and 15 columns do not fail budget bounds`() {
        val layout = layoutOf(*(0 until 200).map { localSlot("l$it", it) }.toTypedArray())

        for (columns in MediaGridZoomLevel.entries.map { it.columns } + listOf(15, 20)) {
            val down = selectLocalPrefetchCandidates(
                layout = layout,
                visibleSlots = 20..100,
                columns = columns,
                scrollingDown = true,
            )
            assertTrue("Expected candidates for $columns columns", down.isNotEmpty())
        }
    }

    @Test
    fun `prefetch only scans neighboring rows when local media is far away`() {
        val layout = layoutOf(
            *(0 until 120)
                .map { index ->
                    if (index == 80) localSlot("far", index) else placeholderSlot(index)
                }.toTypedArray(),
        )

        val candidates = selectLocalPrefetchCandidates(
            layout = layout,
            visibleSlots = 0..11,
            columns = 12,
            scrollingDown = true,
        )

        assertTrue(candidates.toString(), candidates.isEmpty())
    }

    @Test
    fun `scan limit bounds mediaAfter and mediaBefore symmetrically`() {
        val layout = layoutOf(*(0 until 10).map { localSlot("l$it", it) }.toTypedArray())

        assertTrue(layout.mediaAfter(slotIndex = 2, limit = 5, scanLimit = 0).isEmpty())
        assertTrue(layout.mediaBefore(slotIndex = 5, limit = 5, scanLimit = 0).isEmpty())
        assertEquals(
            listOf(MediaId("l3"), MediaId("l4")),
            layout.mediaAfter(slotIndex = 2, limit = 5, scanLimit = 2).map(MediaItem::mediaId),
        )
        assertEquals(
            listOf(MediaId("l4"), MediaId("l3")),
            layout.mediaBefore(slotIndex = 5, limit = 5, scanLimit = 2).map(MediaItem::mediaId),
        )
    }

    @Test
    fun `stale visible slots past shrunk layout size are safely handled`() {
        val layout = layoutOf(*(0 until 20).map { localSlot("l$it", it) }.toTypedArray())

        val candidates = selectLocalPrefetchCandidates(
            layout = layout,
            visibleSlots = 40..80,
            columns = 12,
            scrollingDown = true,
        )

        assertEquals(candidates.toString(), 18, candidates.size)
        assertEquals(candidates.toString(), MediaId("l19"), candidates.first().mediaId)
    }

    @Test
    fun `empty layout or inverted range produce no candidates`() {
        assertTrue(selectLocalPrefetchCandidates(layoutOf(), 0..0, 3, true).isEmpty())
        assertTrue(
            selectLocalPrefetchCandidates(layoutOf(localSlot("l0", 0)), 3..1, 3, true).isEmpty(),
        )
    }

    private fun layoutOf(vararg slots: MediaSlot) =
        MediaGridLayout(slots = slots.toList(), measured = { emptyList() })

    private fun localSlot(id: String, index: Int) =
        MediaSlot(
            key = MediaSlotKey(day, index),
            dayId = day,
            indexInDay = index,
            mediaItem = mediaItem(
                id = id,
                assetRef = MediaAssetRef.LocalContent(
                    "content://media/external/images/media/$id",
                    1L,
                    10L,
                ),
            ),
        )

    private fun localFirstSlot(id: String, index: Int) =
        MediaSlot(
            key = MediaSlotKey(day, index),
            dayId = day,
            indexInDay = index,
            mediaItem = mediaItem(
                id = id,
                assetRef = MediaAssetRef.LocalFirst(
                    local = MediaAssetRef.LocalContent(
                        "content://media/external/images/media/$id",
                        1L,
                        10L,
                    ),
                    remote = MediaAssetRef.MemoriesFile(99L),
                ),
            ),
        )

    private fun remoteSlot(id: String, index: Int) =
        MediaSlot(
            key = MediaSlotKey(day, index),
            dayId = day,
            indexInDay = index,
            mediaItem = mediaItem(id = id, assetRef = MediaAssetRef.MemoriesFile(42L)),
        )

    private fun placeholderSlot(index: Int) =
        MediaSlot(
            key = MediaSlotKey(day, index),
            dayId = day,
            indexInDay = index,
            mediaItem = null,
        )

    private fun mediaItem(id: String, assetRef: MediaAssetRef) =
        MediaItem(
            mediaId = MediaId(id),
            dayId = day,
            displayName = "$id.jpg",
            mimeType = "image/jpeg",
            width = 4000,
            height = 3000,
            etag = null,
            livePhotoId = null,
            auid = null,
            buid = null,
            sharedBy = null,
            takenAtEpochSeconds = 1_700_000_000L,
            isVideo = false,
            videoDurationSeconds = null,
            isFavorite = false,
            isHidden = false,
            assetRef = assetRef,
        )
}
