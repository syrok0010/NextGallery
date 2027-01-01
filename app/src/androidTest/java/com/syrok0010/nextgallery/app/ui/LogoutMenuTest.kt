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

    @Test fun transfersHubTileOpensTheSharedScreen() {
        val navigator = AppNavigator()
        val hubOpen = mutableStateOf(true)
        rule.setContent {
            NextGalleryTheme {
                LibraryHub(
                    visible = hubOpen.value,
                    onDismiss = { hubOpen.value = false },
                    onOperations = {
                        hubOpen.value = false
                        navigator.open(NextGalleryRoute.Operations)
                    },
                    onFreeSpace = {},
                    onRefresh = {},
                    onLogout = {},
                    logoutEnabled = true,
                )
            }
        }
        rule.onNodeWithTag("library_hub_transfers").performClick()
        rule.onNodeWithTag("library_hub").assertDoesNotExist()
        assertEquals(
            NavigationCommand.Open(NextGalleryRoute.Operations),
            navigator.commands.value.single().command,
        )
    }

    @Test fun openHubDisablesLogoutWhenOperationStartsAndEnablesItWhenFinished() {
        val running = mutableStateOf(false)
        var logouts = 0
        rule.setContent {
            NextGalleryTheme {
                LibraryHub(
                    visible = true,
                    onDismiss = {},
                    onOperations = {},
                    onFreeSpace = {},
                    onRefresh = {},
                    onLogout = { logouts++ },
                    logoutEnabled = !running.value,
                )
            }
        }
        rule.onNodeWithTag("library_hub_logout").assertIsEnabled()
        rule.runOnIdle { running.value = true }
        rule.onNodeWithTag("library_hub_logout").assertIsNotEnabled()
        rule
            .onNodeWithText(
                string(R.string.logout_wait_for_operations),
                substring = true,
            ).assertIsDisplayed()
        rule.onNodeWithTag("library_hub_logout").performClick()
        rule.runOnIdle {
            assertEquals(0, logouts)
            running.value = false
        }
        rule.onNodeWithTag("library_hub_logout").assertIsEnabled()
        rule
            .onNodeWithText(
                string(R.string.logout_wait_for_operations),
                substring = true,
            ).assertDoesNotExist()
        rule.onNodeWithTag("library_hub_logout").performClick()
        rule.runOnIdle { assertEquals(1, logouts) }
    }
}
