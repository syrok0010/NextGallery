package com.syrok0010.nextgallery.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.ui.theme.NextGalleryTheme
import com.syrok0010.nextgallery.di.MediaTestContext
import com.syrok0010.nextgallery.feature.deletion.FreeSpaceSelection
import com.syrok0010.nextgallery.string
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class FreeSpaceConfirmationTest {
    @get:Rule val rule = createComposeRule()

    @Test fun onlyExplicitConfirmationDeletesTheCurrentSelectionOnce() {
        val first = photo(1)
        val second = photo(2)
        var selected by mutableStateOf(FreeSpaceSelection(listOf(first)))
        val requests = mutableListOf<List<MediaItem>>()
        val restoration = StateRestorationTester(rule)
        restoration.setContent {
            NextGalleryTheme {
                MediaTestContext {
                    Box {
                        FreeSpaceSelectionBar(
                            selected = selected,
                            onCancel = { error("Dismissing the dialog must preserve selection") },
                            onConfirm = { requests.add(it) },
                        )
                    }
                }
            }
        }
        val size = selected.sizeBytes.formatBytes()
        val action = rule.onNodeWithText(string(R.string.free_space_action, size))
        val confirm = rule.onNodeWithText(string(R.string.free_space_confirm))
        action.performClick()
        rule.onNodeWithText(string(R.string.free_space_confirm_title, size)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.free_space_confirm_message, 1)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.album_add_cancel)).performClick()
        confirm.assertDoesNotExist()

        action.performClick()
        rule.runOnIdle { selected = FreeSpaceSelection(listOf(second)) }
        confirm.assertDoesNotExist()
        action.performClick()
        restoration.emulateSavedInstanceStateRestore()
        rule.runOnIdle { assertEquals(0, requests.size) }
        confirm.performClick()
        confirm.assertDoesNotExist()
        restoration.emulateSavedInstanceStateRestore()
        confirm.assertDoesNotExist()
        rule.runOnIdle { assertEquals(listOf(listOf(second)), requests) }
    }

    private fun photo(id: Long) =
        MediaItem(
            mediaId = MediaId("photo-$id"),
            dayId = 1,
            displayName = "$id.jpg",
            mimeType = "image/jpeg",
            width = 10,
            height = 10,
            etag = null,
            livePhotoId = null,
            auid = null,
            buid = null,
            sharedBy = null,
            takenAtEpochSeconds = 1,
            isVideo = false,
            videoDurationSeconds = null,
            isFavorite = false,
            isHidden = false,
            assetRef = MediaAssetRef.LocalFirst(
                MediaAssetRef.LocalContent(
                    "content://fixture/$id",
                    modifiedAtEpochSeconds = 1,
                    sizeBytes = 1024,
                ),
                MediaAssetRef.MemoriesFile(id),
            ),
        )
}
