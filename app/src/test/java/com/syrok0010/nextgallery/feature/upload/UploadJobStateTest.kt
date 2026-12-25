package com.syrok0010.nextgallery.feature.upload

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UploadJobStateTest {
    @Test fun `system stopped job waits for an explicit retry`() {
        val job = UploadJob(
            id = "stopped",
            selection = UploadSelection(
                local = MediaAssetRef.LocalContent("content://media/1", 1L, 1L),
                displayName = "photo.jpg",
                mimeType = "image/jpeg",
            ),
            state = TransferState.Stopped,
            problem = UploadProblem.Stopped,
        )

        assertTrue(job.unfinished)
        assertTrue(job.hasAttention)
        assertFalse(job.runnable)
        assertFalse(job.waiting)
    }
}
