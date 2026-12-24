package com.syrok0010.nextgallery.feature.collection

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.app.library.MediaLibraryStore
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.ui.theme.NextGalleryTheme
import com.syrok0010.nextgallery.di.MediaTestContext
import com.syrok0010.nextgallery.feature.library.seed
import com.syrok0010.nextgallery.string
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaCollectionSelectionTest {
    @get:Rule val rule = createComposeRule()

    @Test fun actionReceivesSelectionSnapshotAndKeepsSelectionUntilDone() {
        var received = emptyList<MediaItem>()
        var done: (() -> Unit)? = null
        show { items, onDone ->
            received = items
            done = onDone
        }
        rule.onNodeWithContentDescription("first.jpg").performTouchInput { longClick() }
        rule.onNodeWithContentDescription("second.jpg").performClick()
        rule.onNodeWithText("Действие").performClick()
        rule.runOnIdle { assertEquals(listOf(first, second), received) }
        rule.onNodeWithContentDescription(string(R.string.selection_cancel)).assertExists()
        rule.onNodeWithContentDescription("second.jpg").performClick()
        rule.runOnIdle {
            assertEquals(listOf(first, second), received)
            done!!()
        }
        rule.onNodeWithContentDescription(string(R.string.selection_cancel)).assertDoesNotExist()
    }

    @Test fun selectedTileAndActionReadTheLatestRecordWithoutReplacingTheSlots() {
        var received = emptyList<MediaItem>()
        show { items, _ -> received = items }
        rule.onNodeWithContentDescription("second.jpg").performTouchInput { longClick() }
        val updated = second.copy(displayName = "changed.jpg", isFavorite = true, etag = "v2")
        rule.runOnIdle { library.seed(listOf(first, updated)) }
        rule.onNodeWithContentDescription("changed.jpg").assertIsDisplayed()
        rule.onNodeWithText("Действие").performClick()
        rule.runOnIdle { assertEquals(listOf(updated), received) }
    }

    @Test fun dragAfterLongPressSelectsEveryTileUpToTheFinger() {
        var received = emptyList<MediaItem>()
        show { items, _ -> received = items }
        val grid = rule.onNodeWithTag("media_grid")
        val origin = grid.fetchSemanticsNode().boundsInRoot.topLeft
        fun center(name: String) =
            rule
                .onNodeWithContentDescription(
                    name,
                ).fetchSemanticsNode()
                .boundsInRoot.center -
                origin
        grid.performTouchInput {
            down(center("first.jpg"))
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            moveTo(center("second.jpg"))
            up()
        }
        rule.onNodeWithText("Действие").performClick()
        rule.runOnIdle { assertEquals(listOf(first, second), received) }
    }

    private fun show(perform: (List<MediaItem>, () -> Unit) -> Unit) {
        rule.setContent {
            MediaTestContext(store = library) {
                NextGalleryTheme {
                    MediaCollectionScreen(
                        tileActivity = { null },
                        slots = listOf(first, second).mapIndexed { index, item ->
                            MediaSlot(MediaSlotKey(item.dayId, index), item.dayId, index, item)
                        },
                        emptyContent = {},
                        selection = rememberMediaSelection(),
                        selectionActions = listOf(
                            SelectionAction(
                                ColorPainter(Color.Black),
                                "Действие",
                                isPrimary = true,
                                perform = perform,
                            ),
                        ),
                        scaffold = { _, _, content -> content() },
                    )
                }
            }
        }
    }

    private val first = MediaItem(
        mediaId = MediaId("selection-first"), dayId = 20660, displayName = "first.jpg",
        mimeType = "image/jpeg", width = 100, height = 100, etag = null, livePhotoId = null,
        auid = null, buid = null, sharedBy = null, takenAtEpochSeconds = null, isVideo = false,
        videoDurationSeconds = null, isFavorite = false, isHidden = false,
        assetRef = MediaAssetRef.LocalContent("content://selection/first", null, 1),
    )
    private val second = first.copy(
        mediaId = MediaId("selection-second"),
        displayName = "second.jpg",
    )
    private val library = MediaLibraryStore().apply { seed(listOf(first, second)) }
}
