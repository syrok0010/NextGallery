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

private class TimelineTileCoordinates {
    var coordinates: LayoutCoordinates? = null

    fun boundsInRoot(): Rect? =
        coordinates
            ?.takeIf(LayoutCoordinates::isAttached)
            ?.boundsInRoot()
}
