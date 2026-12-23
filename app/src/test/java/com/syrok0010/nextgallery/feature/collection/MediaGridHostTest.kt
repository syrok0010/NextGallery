package com.syrok0010.nextgallery.feature.collection

import com.syrok0010.nextgallery.core.media.MediaId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaGridHostTest {
    private val first = MediaId("first")
    private val second = MediaId("second")

    @Test fun `standalone taps start selection and toggle individual items`() {
        val selection = MediaSelection()
        val host = StandaloneGridHost(selection)
        host.onTap(first)
        host.onTap(second)
        host.onTap(first)
        assertEquals(setOf(second), selection.selectedIds)
    }

    @Test fun `collection taps toggle during selection and open the viewer after clearing`() {
        val selection = MediaSelection()
        val transition = DefaultViewerTransitionCoordinator()
        val host = ViewerGridHost(transition, selection)
        selection.select(first)
        host.onTap(second)
        assertEquals(setOf(first, second), selection.selectedIds)
        assertNull(transition.viewerMediaId)

        selection.clear()
        host.onTap(second)
        assertEquals(second, transition.viewerMediaId)
    }

    @Test fun `finishing a previous scroll does not consume the next viewer target`() {
        val transition = DefaultViewerTransitionCoordinator()
        val host = ViewerGridHost(transition, selection = null)
        host.onTap(first)
        assertEquals(first, transition.viewerMediaId)
        transition.onCurrentItemChanged(first, isTimelineTargetAvailable = true)
        val previous = requireNotNull(host.revealRequest)
        transition.onCurrentItemChanged(second, isTimelineTargetAvailable = true)

        previous.complete()
        val current = requireNotNull(host.revealRequest)
        assertEquals(second, current.id)
        current.complete()
        assertNull(host.revealRequest)
    }
}
