package com.syrok0010.nextgallery.feature.collection

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.syrok0010.nextgallery.core.media.MediaId

internal sealed class MediaGridHost {
    abstract val selection: MediaSelection?
    abstract val revealRequest: GridRevealRequest?

    @Composable
    abstract fun tileModifier(id: MediaId): Modifier

    fun onTap(id: MediaId) {
        val current = selection
        if (current != null && current.active) current.toggle(id) else activate(id)
    }

    protected abstract fun activate(id: MediaId)
}

/** The target and its acknowledgement always belong to the same viewer. */
internal data class GridRevealRequest(
    val id: MediaId,
    private val transition: ViewerTransitionCoordinator,
) {
    fun complete() = transition.onTimelineMediaRevealed(id)
}
