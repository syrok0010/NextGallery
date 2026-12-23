package com.syrok0010.nextgallery.feature.collection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import com.syrok0010.nextgallery.core.media.MediaId

/** The target and its acknowledgement always belong to the same viewer. */
internal data class GridRevealRequest(
    val id: MediaId,
    private val transition: ViewerTransitionCoordinator,
) {
    fun complete() = transition.onTimelineMediaRevealed(id)
}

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

internal class ViewerGridHost(
    private val transition: ViewerTransitionCoordinator,
    override val selection: MediaSelection?,
) : MediaGridHost() {
    override val revealRequest: GridRevealRequest?
        get() = transition.revealMediaId?.let { GridRevealRequest(it, transition) }

    override fun activate(id: MediaId) = transition.open(id)

    @Composable
    override fun tileModifier(id: MediaId): Modifier {
        val tile = remember(id) { TimelineTileCoordinates() }
        DisposableEffect(id, transition) {
            onDispose(transition.registerTimelineTile(id, tile::boundsInRoot))
        }
        return Modifier.onGloballyPositioned { tile.coordinates = it }
    }
}

internal class StandaloneGridHost(override val selection: MediaSelection) : MediaGridHost() {
    override val revealRequest: GridRevealRequest? = null
    override fun activate(id: MediaId) = selection.select(id)

    @Composable
    override fun tileModifier(id: MediaId): Modifier = Modifier
}

private class TimelineTileCoordinates {
    var coordinates: LayoutCoordinates? = null

    fun boundsInRoot(): Rect? =
        coordinates
            ?.takeIf(LayoutCoordinates::isAttached)
            ?.boundsInRoot()
}
