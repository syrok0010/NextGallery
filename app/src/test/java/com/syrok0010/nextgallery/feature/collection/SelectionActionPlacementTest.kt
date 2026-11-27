package com.syrok0010.nextgallery.feature.collection

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import org.junit.Assert.assertEquals
import org.junit.Test

class SelectionActionPlacementTest {
    @Test fun upToFourActionsKeepTheirOrderAndStayVisible() {
        val three = listOf(action("delete"), action("album"), action("upload", primary = true))
        assertEquals(SelectionActionPlacement(three, emptyList()), placeSelectionActions(three))

        val four = three + action("share")
        assertEquals(SelectionActionPlacement(four, emptyList()), placeSelectionActions(four))
    }

    @Test fun fiveOrMoreActionsReserveExpandSlotAndKeepPrimaryVisible() {
        val actions = listOf(
            action("delete"),
            action("album"),
            action("share"),
            action("favorite"),
            action("upload", primary = true),
        )
        val collapsed = placeSelectionActions(actions, expanded = false)
        assertEquals(listOf(actions[0], actions[1], actions[4]), collapsed.buttons)
        assertEquals(listOf(actions[2], actions[3]), collapsed.overflow)

        val expanded = placeSelectionActions(actions, expanded = true)
        assertEquals(actions, expanded.buttons)
        assertEquals(emptyList<SelectionAction>(), expanded.overflow)
    }

    @Test fun actionsWithoutPrimaryStillReserveFourthSlotForExpand() {
        val actions = List(6) { action("action $it") }
        val placement = placeSelectionActions(actions)
        assertEquals(actions.take(3), placement.buttons)
        assertEquals(actions.drop(3), placement.overflow)
        assertEquals(
            SelectionActionPlacement(emptyList(), emptyList()),
            placeSelectionActions(emptyList()),
        )
    }

    @Test fun albumSecondaryActionsStayInMenuWhilePrimaryHasRoomForItsLabel() {
        val primary = action("Убрать из альбома", primary = true)
        val secondary = listOf("Добавить в другой альбом", "Удалить").map {
            SelectionAction(ColorPainter(Color.Black), it, inOverflow = true) { _, _ -> }
        }
        assertEquals(
            SelectionActionPlacement(listOf(primary), secondary),
            placeSelectionActions(listOf(primary) + secondary),
        )
    }

    private fun action(label: String, primary: Boolean = false) =
        SelectionAction(
            icon = ColorPainter(Color.Black),
            label = label,
            isPrimary = primary,
            perform = { _, _ -> },
        )
}
