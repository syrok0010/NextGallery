package com.syrok0010.nextgallery.app.ui

import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.TransferProgress
import com.syrok0010.nextgallery.core.operation.OperationState
import com.syrok0010.nextgallery.core.transfer.TransferActivity
import com.syrok0010.nextgallery.core.ui.uiText
import com.syrok0010.nextgallery.feature.download.DownloadJobEntity
import com.syrok0010.nextgallery.feature.download.DownloadJobState
import com.syrok0010.nextgallery.feature.download.DownloadProblem
import com.syrok0010.nextgallery.feature.upload.*
import org.junit.Assert.*
import org.junit.Test

class TransferOperationTest {
    private val job = DownloadJobEntity("job", "media", 42, "file.jpg", null)

    @Test fun `a row keeps its key as a job goes from waiting to attention and completion`() {
        val waiting = job.asTransferOperation(null, emptyMap(), true)
        val failed = job
            .copy(
                state = DownloadJobState.Failed,
            ).asTransferOperation(null, emptyMap(), true)
        val done = job
            .copy(
                state = DownloadJobState.Done,
            ).asTransferOperation(null, emptyMap(), true)
        val rows: List<Operation> = listOf(waiting, failed, done)
        assertEquals(1, rows.map { it.key }.distinct().size)
        assertEquals(
            listOf(
                OperationState.Waiting,
                OperationState.Attention,
                OperationState.Done,
            ),
            rows.map {
                it.state
            },
        )
        assertEquals(
            OperationState.Done,
            failed.copy(phase = TransferPhase.Error.NameConflict).state,
        )
    }

    @Test fun `only the active download gets progress and other jobs stay queued`() {
        val media = MediaId(job.mediaId)
        val activity = TransferActivity(
            processed = 0,
            total = 2,
            activeMediaIds = listOf(media, MediaId("next")),
            currentMediaId = media,
            currentProgress = TransferProgress(job.mediaId, 125L, null),
        )
        val current = job.asTransferOperation(activity, emptyMap(), true)
        val next = job
            .copy(
                id = "2",
                mediaId = "next",
            ).asTransferOperation(activity, emptyMap(), true)
        assertEquals(TransferPhase.Active, current.phase)
        assertEquals(125L, current.bytes)
        assertNull(current.totalBytes)
        assertEquals(TransferPhase.Waiting, next.phase)
        assertNull(next.bytes)
        assertTrue(next.cancellable)
        assertNotEquals(current.key, current.copy(direction = TransferDirection.ToCloud).key)
    }

    @Test fun `only failed downloads with full access offer retry`() {
        val failure = job.copy(state = DownloadJobState.Failed, problem = DownloadProblem.Network)
        val denied = failure.asTransferOperation(null, emptyMap(), false)
        val error = denied.phase as TransferPhase.Error.Download
        assertEquals(DownloadProblem.Network, error.problem)
        assertEquals(uiText(R.string.download_error_access), error.message)
        assertNull(error.retryLabel)
        assertTrue(denied.cancellable)
        val allowed = failure
            .asTransferOperation(
                null,
                emptyMap(),
                true,
            ).phase as TransferPhase.Error.Download
        assertEquals(uiText(R.string.download_error_network), allowed.message)
        assertEquals(R.string.transfer_retry, allowed.retryLabel)
        val done = job
            .copy(
                state = DownloadJobState.Done,
            ).asTransferOperation(null, emptyMap(), true)
        assertEquals(TransferPhase.Done, done.phase)
        assertFalse(done.cancellable)
    }

    @Test fun `upload failure, failed follow-up and terminal conflict have different retries`() {
        val upload = UploadJob(
            "id",
            UploadSelection(
                MediaAssetRef.LocalContent("content://media/1", 1L, 10L),
                "a.jpg",
                "image/jpeg",
                mediaId = "media",
            ),
        )
        fun error(row: UploadJob) =
            uploadEntries(
                listOf(row),
                null,
            ).single().asTransferOperation().phase as TransferPhase.Error

        val failed =
            error(upload.copy(state = TransferState.Attention, problem = UploadProblem.Source))
        assertTrue(failed is TransferPhase.Error.Upload)
        assertEquals(R.string.transfer_retry, failed.retryLabel)
        for (created in listOf(true, false)) {
            val followUp = error(
                upload.copy(
                    state = TransferState.Accepted,
                    receipt = UploadReceipt(listOf("a.jpg"), created, 1L),
                    steps = mapOf(FollowUp.Album to StepState.Attention),
                ),
            )
            assertTrue(followUp is TransferPhase.Error.FollowUp)
            assertEquals(uiText(R.string.upload_error_album), followUp.message)
            assertEquals(R.string.uploads_retry_actions, followUp.retryLabel)
        }
        val conflict = error(upload.copy(state = TransferState.Conflict))
        assertEquals(TransferPhase.Error.NameConflict, conflict)
        assertNull(conflict.retryLabel)
    }
}
