package com.syrok0010.nextgallery.feature.collection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.feature.viewer.ViewerSequence

@Composable
internal fun rememberViewerSequence(slots: List<MediaSlot>): ViewerSequence =
    remember(slots) { slots.toViewerSequence() }

internal fun List<MediaSlot>.toViewerSequence(): ViewerSequence =
    ViewerSequence(mapNotNull { it.mediaId })

/** App-owned mapping: viewer never needs timeline slots or hydration policy. */
internal class ViewerMediaIndex(slots: List<MediaSlot>) {
    private val slotsByMediaId = buildMap {
        slots.forEachIndexed { index, slot ->
            slot.mediaId?.let { put(it, index) }
        }
    }

    fun slotIndex(mediaId: MediaId): Int? = slotsByMediaId[mediaId]

    fun prefetchRange(mediaId: MediaId): IntRange? =
        slotIndex(mediaId)?.let { slot ->
            (slot - PREFETCH_SLOTS).coerceAtLeast(0)..(slot + PREFETCH_SLOTS)
        }

    private companion object {
        const val PREFETCH_SLOTS = 240
    }
}
