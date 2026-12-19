package com.syrok0010.nextgallery.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
            .onNodeWithText(string(R.string.library_hub_free_space_subtitle))
            .assertIsDisplayed()
        rule.onNodeWithTag("library_hub_free_space").assertIsNotEnabled()
        rule.onNodeWithContentDescription(string(R.string.action_refresh)).assertIsDisplayed()
        rule.onNodeWithContentDescription(string(R.string.action_logout)).assertIsDisplayed()
    }

    @Test fun freeSpaceSubtitleKeepsTheDesignedActionDescription() {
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

        rule.onNodeWithText(string(R.string.library_hub_free_space_subtitle)).assertIsDisplayed()
    }

    @Test fun refreshActionInvokesItsCallback() {
        var refreshes = 0
        rule.setContent {
            NextGalleryTheme {
                LibraryHub(
                    visible = true,
                    onDismiss = {},
                    onTransfers = {},
                    onRefresh = { refreshes++ },
                    onLogout = {},
                    logoutEnabled = true,
                )
            }
        }

        rule.onNodeWithText(string(R.string.action_refresh)).performClick()
        rule.runOnIdle { check(refreshes == 1) }
    }

    @Test fun portraitDockKeepsNavigationAndHubInSeparateCapsules() {
        rule.setContent {
            NextGalleryTheme {
                LibraryIsland(
                    page = com.syrok0010.nextgallery.router.NextGalleryRoute.Photos,
                    onPage = {},
                )
            }
        }

        rule.onNodeWithTag("library_nav_island").assertIsDisplayed()
        rule.onNodeWithTag("library_action_capsule").assertIsDisplayed()
    }
}
