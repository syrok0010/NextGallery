package com.syrok0010.nextgallery.app.ui

import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.feature.download.DownloadActivity
import com.syrok0010.nextgallery.feature.download.DownloadJobEntity
import com.syrok0010.nextgallery.feature.download.DownloadJobState
import org.junit.Assert.*
import org.junit.Test

class TransferEntryTest {
    private val job = DownloadJobEntity("job", "media", 42, "file.jpg", null)

    @Test fun `only the active download gets progress and other jobs stay queued`() {
        val media = MediaId(job.mediaId)
        val activity =
            DownloadActivity(0, 2, listOf(media, MediaId("next")), media, null, 125, null)
        val current = job.asTransfer(activity, emptyMap(), true)
        val next = job.copy(id = "2", mediaId = "next").asTransfer(activity, emptyMap(), true)
        assertEquals(TransferPhase.Active, current.phase)
        assertEquals(125L, current.bytes)
        assertNull(current.totalBytes)
        assertEquals(TransferPhase.Waiting, next.phase)
        assertNull(next.bytes)
        assertTrue(next.cancellable)
        assertNotEquals(current.key, current.copy(direction = TransferDirection.ToCloud).key)
    }

    @Test fun `only failed downloads with full access offer retry`() {
        val failure = job.copy(state = DownloadJobState.Failed, seen = true)
        val denied = failure.asTransfer(null, emptyMap(), false)
        assertEquals(TransferPhase.NeedsAttention, denied.phase)
        assertNull(denied.retryLabel)
        assertTrue(denied.cancellable)
        assertEquals(R.string.transfer_retry, failure.asTransfer(null, emptyMap(), true).retryLabel)
        val done = job.copy(state = DownloadJobState.Done).asTransfer(null, emptyMap(), true)
        assertNull(done.retryLabel)
        assertFalse(done.cancellable)
    }
}
