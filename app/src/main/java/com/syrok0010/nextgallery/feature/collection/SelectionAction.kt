package com.syrok0010.nextgallery.feature.collection

import androidx.compose.ui.graphics.painter.Painter
import com.syrok0010.nextgallery.core.media.MediaItem

/**
 * A caller-owned action over a selection snapshot. Calling [perform]'s onDone clears selection;
 * dismissing a confirmation or rejecting a request must leave it untouched.
 */
internal class SelectionAction(
    val icon: Painter,
    val label: String,
    val isPrimary: Boolean = false,
    val isDestructive: Boolean = false,
    /** When false for the current selection, the action is hidden. */
    val visibleFor: (List<MediaItem>) -> Boolean = { true },
    val perform: (items: List<MediaItem>, onDone: () -> Unit) -> Unit,
)

/** A null click handler represents a status in the viewer. */
internal class ViewerAction(
    val icon: Painter,
    val label: String,
    val isDestructive: Boolean = false,
    val onClick: (() -> Unit)? = null,
)

internal fun SelectionAction.forViewer(item: MediaItem) =
    ViewerAction(icon, label, isDestructive) {
        perform(listOf(item)) {}
    }

internal data class SelectionActionPlacement(
    val buttons: List<SelectionAction>,
    val overflow: List<SelectionAction>,
)

/**
 * Shows up to 4 actions in a single row. When more than 4 exist and [expanded] is false, reserves
 * the 4th slot for the expand button while keeping the first primary action visible.
 */
internal fun placeSelectionActions(
    actions: List<SelectionAction>,
    expanded: Boolean = false,
): SelectionActionPlacement {
    if (expanded || actions.size <= MAX_COLLAPSED_SLOTS) {
        return SelectionActionPlacement(buttons = actions, overflow = emptyList())
    }
    val primary = actions.firstOrNull { it.isPrimary }
    val secondary = actions.filter { it !== primary }
    val visibleSecondary = secondary
        .take(COLLAPSED_ACTION_SLOTS - if (primary == null) 0 else 1)
        .toSet()
    return SelectionActionPlacement(
        buttons = actions.filter { it === primary || it in visibleSecondary },
        overflow = actions.filter { it !== primary && it !in visibleSecondary },
    )
}

internal const val MAX_COLLAPSED_SLOTS = 4
private const val COLLAPSED_ACTION_SLOTS = MAX_COLLAPSED_SLOTS - 1
