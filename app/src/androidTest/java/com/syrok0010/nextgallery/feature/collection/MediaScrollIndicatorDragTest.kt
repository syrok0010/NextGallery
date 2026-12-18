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
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.ui.theme.NextGalleryTheme
import com.syrok0010.nextgallery.di.MediaTestContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaScrollIndicatorDragTest {
    @get:Rule val rule = createComposeRule()

    @Test fun draggingThumbMovesGridContinuouslyWithoutCancelling() {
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

        val grid = rule.onNodeWithTag("media_grid")
        val thumb = rule.onNodeWithTag("media_scroll_thumb")
        val gridBounds = grid.fetchSemanticsNode().boundsInRoot
        val thumbCenter = thumb.fetchSemanticsNode().boundsInRoot.center - gridBounds.topLeft
        val trackHeight = gridBounds.height

        grid.performTouchInput {
            down(thumbCenter)
            moveTo(Offset(thumbCenter.x, trackHeight * 0.5f))
        }
        rule.waitForIdle()
        val midIndex = gridState.firstVisibleItemIndex
        assertTrue(
            "Expected drag to 50% to scroll well past top, was $midIndex",
            midIndex > 100,
        )

        grid.performTouchInput {
            moveTo(Offset(thumbCenter.x, trackHeight * 0.9f))
        }
        rule.waitForIdle()
        val nearBottomIndex = gridState.firstVisibleItemIndex
        assertTrue(
            "Expected continuous drag to 90% to scroll past mid ($midIndex), was $nearBottomIndex",
            nearBottomIndex > midIndex + 80,
        )

        grid.performTouchInput {
            moveTo(Offset(thumbCenter.x, trackHeight * 0.2f))
            up()
        }
        rule.waitForIdle()
        val backUpIndex = gridState.firstVisibleItemIndex
        assertTrue(
            "Expected continuous drag back to 20% to scroll above mid ($midIndex), was $backUpIndex",
            backUpIndex < midIndex - 50,
        )
    }

    @Test fun scrollingNearRightEdgeAwayFromThumbScrollsGridNormally() {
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
        val grid = rule.onNodeWithTag("media_grid")
        val gridBounds = grid.fetchSemanticsNode().boundsInRoot
        val thumbBounds = rule.onNodeWithTag("media_scroll_thumb").fetchSemanticsNode().boundsInRoot
        val rightEdgeX = thumbBounds.center.x - gridBounds.left

        // Swipe vertically near the right edge, well below the thumb at the top of the screen.
        grid.performTouchInput {
            swipeUp(
                startY = gridBounds.height * 0.75f,
                endY = gridBounds.height * 0.45f,
                durationMillis = 300,
            )
            // Also verify direct touch-drag at the exact right-edge X of the scrollbar below the thumb.
            down(Offset(rightEdgeX, gridBounds.height * 0.75f))
            moveTo(Offset(rightEdgeX, gridBounds.height * 0.55f))
            up()
        }
        rule.waitForIdle()

        val index = gridState.firstVisibleItemIndex
        assertTrue(
            "Expected normal grid scroll near right edge (small index > 0, not scrollbar jump), was $index",
            index in 1..60,
        )
    }

    @Test fun thumbIsHiddenWhenListFitsOnScreen() {
        val gridState = LazyGridState()
        val slots = makeSlots(dayCount = 1, itemsPerDay = 3)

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
        rule.onNodeWithTag("media_scroll_thumb").assertDoesNotExist()
    }

    @Test fun tooltipAndThumbShareTheSameVerticalPosition() {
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
        val grid = rule.onNodeWithTag("media_grid")
        val thumb = rule.onNodeWithTag("media_scroll_thumb")
        val gridBounds = grid.fetchSemanticsNode().boundsInRoot
        val thumbCenter = thumb.fetchSemanticsNode().boundsInRoot.center - gridBounds.topLeft

        grid.performTouchInput { down(thumbCenter) }
        rule.waitForIdle()

        val tooltipBounds = rule
            .onNodeWithTag(
                "media_scroll_tooltip",
            ).fetchSemanticsNode()
            .boundsInRoot
        val thumbBounds = thumb.fetchSemanticsNode().boundsInRoot
        val expectedTooltipEndPaddingPx = with(rule.density) { 24.dp.toPx() }
        assertEquals(thumbBounds.center.y, tooltipBounds.center.y, 1f)
        assertEquals(thumbBounds.right - expectedTooltipEndPaddingPx, tooltipBounds.right, 1f)

        grid.performTouchInput { up() }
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
