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
        val items = listOf(
            MediaGridItem.DayHeader(day),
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
            items = items,
            firstVisibleIndex = 2,
            lastVisibleIndex = 3,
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
        val items = listOf(
            localSlot("l0", 0),
            localSlot("l1", 1),
            localSlot("l2", 2),
            localSlot("l3", 3),
            localSlot("l4", 4),
            localSlot("l5", 5),
        )

        val candidates = selectLocalPrefetchCandidates(
            items = items,
            firstVisibleIndex = 2,
            lastVisibleIndex = 3,
            columns = 2,
            scrollingDown = false,
        )

        assertEquals(
            listOf(MediaId("l1"), MediaId("l0"), MediaId("l4"), MediaId("l5")),
            candidates.map { it.mediaId },
        )
    }

    @Test
    fun `empty items or inverted range produce no candidates`() {
        assertTrue(selectLocalPrefetchCandidates(emptyList(), 0, 0, 3, true).isEmpty())
        assertTrue(
            selectLocalPrefetchCandidates(listOf(localSlot("l0", 0)), 3, 1, 3, true).isEmpty(),
        )
    }

    private fun localSlot(id: String, index: Int) =
        MediaGridItem.Slot(
            slotIndex = index,
            slot = MediaSlot(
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
            ),
        )

    private fun localFirstSlot(id: String, index: Int) =
        MediaGridItem.Slot(
            slotIndex = index,
            slot = MediaSlot(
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
            ),
        )

    private fun remoteSlot(id: String, index: Int) =
        MediaGridItem.Slot(
            slotIndex = index,
            slot = MediaSlot(
                key = MediaSlotKey(day, index),
                dayId = day,
                indexInDay = index,
                mediaItem = mediaItem(id = id, assetRef = MediaAssetRef.MemoriesFile(42L)),
            ),
        )

    private fun placeholderSlot(index: Int) =
        MediaGridItem.Slot(
            slotIndex = index,
            slot = MediaSlot(
                key = MediaSlotKey(day, index),
                dayId = day,
                indexInDay = index,
                mediaItem = null,
            ),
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
