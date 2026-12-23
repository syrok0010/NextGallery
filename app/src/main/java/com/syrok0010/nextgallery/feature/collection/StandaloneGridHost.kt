package com.syrok0010.nextgallery.feature.collection

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.syrok0010.nextgallery.core.media.MediaId

internal class StandaloneGridHost(override val selection: MediaSelection) : MediaGridHost() {
    override val revealRequest: GridRevealRequest? = null
    override fun activate(id: MediaId) = selection.select(id)

    @Composable
    override fun tileModifier(id: MediaId): Modifier = Modifier
}
