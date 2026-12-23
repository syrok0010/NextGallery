package com.syrok0010.nextgallery.feature.collection

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.ui.theme.NextGalleryTheme
import com.syrok0010.nextgallery.string
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SelectionActionBarTest {
    @get:Rule val rule = createComposeRule()

    @Test fun currentActionsKeepOrderAndLabelsFitSingleLine() {
        val actions = listOf(action("Удалить"), action("В альбом"), action("В облако", true))
        var performed: SelectionAction? = null
        show(actions, onPerform = { performed = it })
        val delete = rule.onNodeWithText("Удалить")
        val album = rule.onNodeWithText("В альбом")
        val upload = rule.onNodeWithText("В облако")
        assertTrue(delete.getUnclippedBoundsInRoot().left < album.getUnclippedBoundsInRoot().left)
        assertTrue(album.getUnclippedBoundsInRoot().left < upload.getUnclippedBoundsInRoot().left)
        val layouts = mutableListOf<TextLayoutResult>()
        upload.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(1, layouts.single().lineCount)
        rule.onNodeWithText(string(R.string.selection_actions_less)).assertDoesNotExist()
        album.performClick()
        rule.runOnIdle { assertSame(actions[1], performed) }
    }

    @Test fun singleVisibleActionCentersTheLabelBesideTheIconAndPerformsOnlyThatAction() {
        val hidden = SelectionAction(
            icon = ColorPainter(Color.Black),
            label = "В облако",
            visibleFor = { false },
        ) { _, _ -> }
        val download = action("Скачать")
        val performed = mutableListOf<SelectionAction>()
        show(listOf(hidden, download), onPerform = { performed += it })

        rule.onNodeWithText(hidden.label).assertDoesNotExist()
        val button = rule.onNodeWithText(download.label)
        val label = rule.onNodeWithText(download.label, useUnmergedTree = true)
        val buttonCenter = button.fetchSemanticsNode().boundsInRoot.center
        val labelCenter = label.fetchSemanticsNode().boundsInRoot.center
        assertEquals(buttonCenter.y, labelCenter.y, 1f)
        assertTrue(labelCenter.x > buttonCenter.x)
        button.performClick()
        rule.runOnIdle { assertEquals(listOf(download), performed) }
    }

    @Test fun fiveActionsExpandAndCollapseViaAllLessAndMoreTile() {
        val actions = listOf(
            action("Удалить"),
            action("В альбом"),
            action("Поделиться"),
            action("Избранное"),
            action("В облако", true),
        )
        var performed: SelectionAction? = null
        show(actions, onPerform = { performed = it })

        rule.onNodeWithText("Поделиться").assertDoesNotExist()
        rule.onNodeWithText("В облако").assertExists()
        rule.onNodeWithText(string(R.string.selection_actions_all, 5)).assertExists()

        // Expand via the "More 2" tile.
        rule.onNodeWithText(string(R.string.selection_actions_more, 2)).performClick()
        rule.onNodeWithText("Поделиться").assertExists()
        rule.onNodeWithText("Избранное").assertExists()
        rule.onNodeWithText(string(R.string.selection_actions_less)).assertExists()

        // Collapse via "Less".
        rule.onNodeWithText(string(R.string.selection_actions_less)).performClick()
        rule.onNodeWithText("Поделиться").assertDoesNotExist()

        // Expand via "All (5)" and trigger a hidden action.
        rule.onNodeWithText(string(R.string.selection_actions_all, 5)).performClick()
        rule.onNodeWithText("Избранное").performClick()
        rule.runOnIdle { assertSame(actions[3], performed) }
        rule.onNodeWithText("Избранное").assertDoesNotExist()
    }

    @Test fun emptySelectionDisablesActionsButAllowsCancellation() {
        show(listOf(action("В альбом"), action("В облако", true)), count = 0)
        rule.onNodeWithText("В альбом").assertIsNotEnabled()
        rule.onNodeWithText("В облако").assertIsNotEnabled()
        rule.onNodeWithContentDescription(string(R.string.selection_cancel)).assertIsEnabled()
    }

    private fun show(
        actions: List<SelectionAction>,
        count: Int = 2,
        onPerform: (SelectionAction) -> Unit = {},
    ) {
        rule.setContent {
            NextGalleryTheme {
                Box(Modifier.fillMaxWidth()) {
                    SelectionActionBar(count, {}, actions, onPerform)
                }
            }
        }
    }

    private fun action(label: String, primary: Boolean = false) =
        SelectionAction(
            icon = ColorPainter(Color.Black),
            label = label,
            isPrimary = primary,
            isDestructive = label == "Удалить",
            perform = { _, _ -> },
        )
}
