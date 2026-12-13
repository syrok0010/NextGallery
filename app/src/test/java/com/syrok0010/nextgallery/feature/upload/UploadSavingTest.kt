package com.syrok0010.nextgallery.feature.upload

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.TransferProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UploadSavingTest {
    private val job = UploadJob(
        id = "job",
        selection = UploadSelection(
            MediaAssetRef.LocalContent("content://media/external/file/1", 1, 1),
            "a.jpg",
            "image/jpeg",
        ),
        state = TransferState.Running,
        executor = "worker",
    )

    @Test fun `bytes on the wire show their percent`() {
        val entry = uploadEntries(listOf(job), TransferProgress("job", 99L, 100L)).single()
        assertEquals(99, entry.percent)
        assertFalse(entry.saving)

        val tile = tileTransferProgress(TransferProgress("job", 99L, 100L))
        assertEquals(0.99f, checkNotNull(tile), 0.0001f)
    }

    @Test fun `once every byte is sent the server stores the file without progress`() {
        val entry = uploadEntries(listOf(job), TransferProgress("job", 100L, 100L)).single()
        assertTrue(entry.saving)

        val activity =
            checkNotNull(
                uploadActivity(listOf(job), setOf("job"), TransferProgress("job", 100L, 100L)),
            )
        assertTrue(activity.saving)
        // The tile ring spins instead of standing full.
        assertNull(tileTransferProgress(TransferProgress("job", 100L, 100L)))
    }

    @Test fun `entries keep real bytes even before one percent`() {
        val entry = uploadEntries(
            listOf(job),
            TransferProgress("job", 1_048_576L, 4_294_967_296L),
        ).single()
        assertEquals(0, entry.percent)
        assertEquals(1_048_576L, entry.sentBytes)
        assertEquals(4_294_967_296L, entry.totalBytes)
        assertFalse(entry.saving)
    }

    @Test fun `notification activity changes inside the same percent of one large file`() {
        val first =
            uploadActivity(
                listOf(job),
                setOf("job"),
                TransferProgress("job", 1_048_576L, 4_294_967_296L),
            )
        val next =
            uploadActivity(
                listOf(job),
                setOf("job"),
                TransferProgress("job", 2_097_152L, 4_294_967_296L),
            )
        assertEquals(first?.percent, next?.percent)
        assertNotEquals(first, next)
        assertEquals(2_097_152L, next?.sentBytes)
        assertEquals(4_294_967_296L, next?.totalBytes)
    }

    @Test fun `notification does not retain bytes of a previous file`() {
        val activity =
            checkNotNull(
                uploadActivity(listOf(job), setOf("job"), TransferProgress("previous", 50L, 100L)),
            )
        assertNull(activity.sentBytes)
        assertNull(activity.totalBytes)
        assertNull(activity.percent)
    }

    private fun tileTransferProgress(progress: TransferProgress): Float? {
        val activity = uploadActivity(listOf(job), setOf("job"), progress)
        val upload = uploadOperationSnapshots(activity, result = null).single()
        return upload.media.single().progress
    }
}
