package com.syrok0010.nextgallery.feature.collection

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.ui.theme.NextGalleryTheme
import com.syrok0010.nextgallery.di.MediaTestContext
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaScrollIndicatorDragTest {
    @get:Rule val rule = createComposeRule()

    @Test fun draggingScrollbarMovesGridContinuouslyWithoutCancelling() {
        val gridState = LazyGridState()
        val slots = makeSlots(dayCount = 60, itemsPerDay = 6)

        rule.setContent {
            MediaTestContext {
                NextGalleryTheme {
                    Box(Modifier.width(360.dp).height(640.dp)) {
                        MediaGridPanel(
                            slots = slots,
                            emptyContent = {},
                            revealMediaId = null,
                            onMediaRevealed = {},
                            registerTimelineTile = { _, _ -> {} },
                            onSelect = {},
                            gridState = gridState,
                        )
                    }
                }
            }
        }

        rule.waitForIdle()
        assertTrue(gridState.firstVisibleItemIndex == 0)

        val track = rule.onNodeWithTag("media_scroll_track")
        val trackHeight = track.fetchSemanticsNode().size.height.toFloat()
        val centerX = track.fetchSemanticsNode().size.width / 2f

        track.performTouchInput {
            down(Offset(centerX, trackHeight * 0.1f))
            moveTo(Offset(centerX, trackHeight * 0.5f))
        }
        rule.waitForIdle()
        val midIndex = gridState.firstVisibleItemIndex
        assertTrue(
            "Expected drag to 50% to scroll well past top, was $midIndex",
            midIndex > 100,
        )

        track.performTouchInput {
            moveTo(Offset(centerX, trackHeight * 0.9f))
        }
        rule.waitForIdle()
        val nearBottomIndex = gridState.firstVisibleItemIndex
        assertTrue(
            "Expected continuous drag to 90% to scroll past mid ($midIndex), was $nearBottomIndex",
            nearBottomIndex > midIndex + 80,
        )

        track.performTouchInput {
            moveTo(Offset(centerX, trackHeight * 0.2f))
            up()
        }
        rule.waitForIdle()
        val backUpIndex = gridState.firstVisibleItemIndex
        assertTrue(
            "Expected continuous drag back to 20% to scroll above mid ($midIndex), was $backUpIndex",
            backUpIndex < midIndex - 50,
        )
    }

    @Test fun tappingScrollbarTrackJumpsToPosition() {
        val gridState = LazyGridState()
        val slots = makeSlots(dayCount = 60, itemsPerDay = 6)

        rule.setContent {
            MediaTestContext {
                NextGalleryTheme {
                    Box(Modifier.width(360.dp).height(640.dp)) {
                        MediaGridPanel(
                            slots = slots,
                            emptyContent = {},
                            revealMediaId = null,
                            onMediaRevealed = {},
                            registerTimelineTile = { _, _ -> {} },
                            onSelect = {},
                            gridState = gridState,
                        )
                    }
                }
            }
        }

        rule.waitForIdle()
        val track = rule.onNodeWithTag("media_scroll_track")
        val size = track.fetchSemanticsNode().size

        track.performTouchInput {
            down(Offset(size.width / 2f, size.height * 0.8f))
            up()
        }
        rule.waitForIdle()
        assertTrue(
            "Expected tap at 80% to scroll near bottom, was ${gridState.firstVisibleItemIndex}",
            gridState.firstVisibleItemIndex > 200,
        )
    }

    private fun makeSlots(dayCount: Int, itemsPerDay: Int): List<MediaSlot> =
        buildList {
            val baseDay = 20_600
            for (dayOffset in 0 until dayCount) {
                val dayId = baseDay - dayOffset
                for (indexInDay in 0 until itemsPerDay) {
                    val id = "d$dayId-i$indexInDay"
                    val item = MediaItem(
                        mediaId = MediaId(id),
                        dayId = dayId,
                        displayName = "$id.jpg",
                        mimeType = "image/jpeg",
                        width = 100,
                        height = 100,
                        etag = null,
                        livePhotoId = null,
                        auid = null,
                        buid = null,
                        sharedBy = null,
                        takenAtEpochSeconds = null,
                        isVideo = false,
                        videoDurationSeconds = null,
                        isFavorite = false,
                        isHidden = false,
                        assetRef = MediaAssetRef.LocalContent("content://scroll/$id", null, 1),
                    )
                    add(MediaSlot(MediaSlotKey(dayId, indexInDay), dayId, indexInDay, item))
                }
            }
        }
}
