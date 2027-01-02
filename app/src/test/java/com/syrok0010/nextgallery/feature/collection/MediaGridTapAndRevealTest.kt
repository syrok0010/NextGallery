package com.syrok0010.nextgallery.feature.collection

import com.syrok0010.nextgallery.core.media.MediaId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaGridTapAndRevealTest {
    private val first = MediaId("first")
    private val second = MediaId("second")

    @Test fun `standalone taps start selection and toggle individual items`() {
        val selection = MediaSelection()
        onMediaGridTileTap(first, selection = selection, viewer = null)
        onMediaGridTileTap(second, selection = selection, viewer = null)
        onMediaGridTileTap(first, selection = selection, viewer = null)
        assertEquals(setOf(second), selection.selectedIds)
    }

    @Test fun `collection taps toggle during selection and open the viewer after clearing`() {
        val selection = MediaSelection()
        val transition = DefaultViewerTransitionCoordinator()
        selection.select(first)
        onMediaGridTileTap(second, selection = selection, viewer = transition)
        assertEquals(setOf(first, second), selection.selectedIds)
        assertNull(transition.viewerMediaId)

        selection.clear()
        onMediaGridTileTap(second, selection = selection, viewer = transition)
        assertEquals(second, transition.viewerMediaId)
    }

    @Test fun `finishing a previous scroll does not consume the next viewer target`() {
        val transition = DefaultViewerTransitionCoordinator()
        onMediaGridTileTap(first, selection = null, viewer = transition)
        assertEquals(first, transition.viewerMediaId)
        transition.onCurrentItemChanged(first, isTimelineTargetAvailable = true)
        val previous = requireNotNull(transition.revealRequest())
        transition.onCurrentItemChanged(second, isTimelineTargetAvailable = true)

        previous.complete()
        val current = requireNotNull(transition.revealRequest())
        assertEquals(second, current.id)
        current.complete()
        assertNull(transition.revealRequest())
    }
}
