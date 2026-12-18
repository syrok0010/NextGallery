package com.syrok0010.nextgallery.app.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.ui.theme.NextGalleryTheme
import com.syrok0010.nextgallery.router.AppNavigator
import com.syrok0010.nextgallery.router.NavigationCommand
import com.syrok0010.nextgallery.router.NextGalleryRoute
import com.syrok0010.nextgallery.string
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class LogoutMenuTest {
    @get:Rule val rule = createComposeRule()

    @Test fun transfersMenuOpensTheSharedScreen() {
        val navigator = AppNavigator()
        rule.setContent {
            NextGalleryTheme {
                LibraryHeader(
                    destination = TopLevelDestination.Photos,
                    onRefresh = {},
                    onLogout = {},
                    navigator = navigator,
                )
            }
        }
        rule.onNodeWithContentDescription(string(R.string.library_menu)).performClick()
        rule.onNodeWithText(string(R.string.transfers_title)).performClick()
        rule.onNodeWithText(string(R.string.transfers_title)).assertDoesNotExist()
        assertEquals(
            NavigationCommand.Open(NextGalleryRoute.Transfers),
            navigator.commands.value.single().command,
        )
    }

    @Test fun freeSpaceMenuOpensTheFreeSpaceScreen() {
        val navigator = AppNavigator()
        rule.setContent {
            NextGalleryTheme {
                LibraryHeader(
                    destination = TopLevelDestination.Photos,
                    onRefresh = {},
                    onLogout = {},
                    navigator = navigator,
                )
            }
        }
        rule.onNodeWithContentDescription(string(R.string.library_menu)).performClick()
        rule.onNodeWithText(string(R.string.free_space_title)).performClick()
        assertEquals(
            NavigationCommand.Open(NextGalleryRoute.FreeSpace),
            navigator.commands.value.single().command,
        )
    }

    @Test fun openMenuDisablesLogoutWhenOperationStartsAndEnablesItWhenFinished() {
        val running = mutableStateOf(false)
        var logouts = 0
        rule.setContent {
            NextGalleryTheme {
                LibraryHeader(
                    navigator = AppNavigator(),
                    destination = TopLevelDestination.Photos,
                    onRefresh = {},
                    onLogout = { logouts++ },
                    logoutEnabled = !running.value,
                )
            }
        }
        rule.onNodeWithContentDescription(string(R.string.library_menu)).performClick()
        rule.onNodeWithText(string(R.string.action_logout)).assertIsEnabled()
        rule.runOnIdle { running.value = true }
        rule.onNodeWithText(string(R.string.action_logout)).assertIsNotEnabled()
        rule
            .onNodeWithText(
                string(R.string.logout_wait_for_operations),
                substring = true,
            ).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.action_logout)).performClick()
        rule.runOnIdle {
            assertEquals(0, logouts)
            running.value = false
        }
        rule.onNodeWithText(string(R.string.action_logout)).assertIsEnabled()
        rule
            .onNodeWithText(
                string(R.string.logout_wait_for_operations),
                substring = true,
            ).assertDoesNotExist()
        rule.onNodeWithText(string(R.string.action_logout)).performClick()
        rule.runOnIdle { assertEquals(1, logouts) }
    }
}
