package com.syrok0010.nextgallery.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.ui.theme.NextGalleryTheme
import com.syrok0010.nextgallery.feature.deletion.FreeSpaceSort
import com.syrok0010.nextgallery.string
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class FreeSpaceToolbarTest {
    @get:Rule val rule = createComposeRule()

    @Test fun selectAllAndClearSelectionUseTheSameControl() {
        var allSelected by mutableStateOf(false)
        rule.setContent {
            NextGalleryTheme {
                FreeSpaceToolbar(
                    sort = FreeSpaceSort.SizeDescending,
                    count = 3,
                    allSelected = allSelected,
                    onSort = {},
                    onSelectAll = { allSelected = !allSelected },
                )
            }
        }

        rule.onNodeWithText(string(R.string.free_space_select_all)).performClick()
        rule.runOnIdle { assertEquals(true, allSelected) }
        rule.onNodeWithText(string(R.string.free_space_clear_all)).assertExists()
    }

    @Test fun sortMenuOffersSizeAndBothDateDirections() {
        rule.setContent {
            NextGalleryTheme {
                FreeSpaceToolbar(
                    sort = FreeSpaceSort.SizeDescending,
                    count = 1,
                    allSelected = false,
                    onSort = {},
                    onSelectAll = {},
                )
            }
        }

        rule.onNodeWithContentDescription(string(R.string.free_space_sort)).performClick()
        rule.onNodeWithText(string(R.string.free_space_sort_size)).assertExists()
        rule.onNodeWithText(string(R.string.free_space_sort_oldest)).assertExists()
        rule.onNodeWithText(string(R.string.free_space_sort_newest)).assertExists()
    }
}
