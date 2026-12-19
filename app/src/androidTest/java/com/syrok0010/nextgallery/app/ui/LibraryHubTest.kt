package com.syrok0010.nextgallery.app.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.ui.theme.NextGalleryTheme
import com.syrok0010.nextgallery.router.NextGalleryRoute
import com.syrok0010.nextgallery.string
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
        rule.onNodeWithText(string(R.string.action_refresh)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.action_logout)).assertIsDisplayed()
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

    @Test fun portraitDockKeepsNavigationAndHubAlignedAndStacked() {
        rule.setContent {
            NextGalleryTheme {
                LibraryIsland(
                    page = NextGalleryRoute.Photos,
                    onPage = {},
                )
            }
        }

        val nav = rule
            .onNodeWithTag("library_nav_island")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        val capsule = rule
            .onNodeWithTag("library_action_capsule")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        assertEquals("Dock capsules must share the same height", nav.height, capsule.height, 0.5f)
        assertEquals("Dock capsules must share the same top edge", nav.top, capsule.top, 0.5f)

        val tab = rule.onNodeWithTag("library_page:Photos").fetchSemanticsNode().boundsInRoot
        val icon = rule
            .onNodeWithTag("library_page_icon:Photos", useUnmergedTree = true)
            .fetchSemanticsNode()
            .boundsInRoot
        val label = rule
            .onNodeWithText(string(R.string.library_photos), useUnmergedTree = true)
            .fetchSemanticsNode()
            .boundsInRoot
        assertTrue("The navigation icon must be above its label", icon.bottom <= label.top)
        val topGap = icon.top - tab.top
        val bottomGap = tab.bottom - label.bottom
        assertEquals("Tab icon and label must be vertically centered", topGap, bottomGap, 2f)
    }

    @Test fun pageButtonInvokesNavigationCallback() {
        var selected: TopLevelDestination? = null
        rule.setContent {
            NextGalleryTheme {
                LibraryIsland(
                    page = NextGalleryRoute.Photos,
                    onPage = { selected = it },
                )
            }
        }

        rule.onNodeWithTag("library_page:Albums").assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals(TopLevelDestination.Albums, selected) }
    }

    @Test fun hubTilesInEachRowHaveTheSameHeight() {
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

        val transfers = rule
            .onNodeWithTag("library_hub_transfers")
            .fetchSemanticsNode()
            .boundsInRoot
        val freeSpace = rule
            .onNodeWithTag("library_hub_free_space")
            .fetchSemanticsNode()
            .boundsInRoot
        assertEquals(transfers.height, freeSpace.height, 0.5f)
    }
}
