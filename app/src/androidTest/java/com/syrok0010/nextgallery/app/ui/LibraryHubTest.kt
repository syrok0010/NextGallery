package com.syrok0010.nextgallery.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.ui.theme.NextGalleryTheme
import com.syrok0010.nextgallery.string
import org.junit.Rule
import org.junit.Test

class LibraryHubTest {
    @get:Rule val rule = createComposeRule()

    @Test fun freeSpaceActionIsVisibleButDisabled() {
        rule.setContent {
            NextGalleryTheme {
                LibraryHub(
                    visible = true,
                    onDismiss = {},
                    onTransfers = {},
                    onRefresh = {},
                    onLogout = {},
                    logoutEnabled = true,
                )
            }
        }

        rule.onNodeWithText(string(R.string.library_hub_free_space)).assertIsDisplayed()
        rule
            .onNodeWithText(string(R.string.library_hub_free_space_unavailable))
            .assertIsDisplayed()
        rule.onNodeWithTag("library_hub_free_space").assertIsNotEnabled()
    }
}
