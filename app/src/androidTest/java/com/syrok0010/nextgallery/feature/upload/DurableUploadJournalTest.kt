package com.syrok0010.nextgallery.feature.upload

import androidx.test.platform.app.InstrumentationRegistry
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.phone.PhoneVersion
import com.syrok0010.nextgallery.core.transfer.EnqueueResult
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*

/** Real on-disk Room, tested through the production journal protocol, never DAO mutations. */
class DurableUploadJournalTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "durable-upload-protocol-test.db"
    private lateinit var db: UploadQueueDatabase
    private lateinit var journal: UploadJournal
    private val file =
        UploadSelection(
            MediaAssetRef.LocalContent("content://media/external_primary/images/media/42", 1, 123),
            "slice1.jpg",
            "image/jpeg",
            stamp = PhoneVersion(123, 1, 2),
            takenAtEpochSeconds = 1_750_000_000L,
        )
    private val receipt =
        UploadReceipt(listOf("Photos", "slice1.jpg"), true, 42)

    @Before fun open() {
        context.deleteDatabase(name)
        db = UploadQueueDatabase.open(context, name)
        journal = UploadJournal(db)
    }

    @After fun close() {
        db.close()
        context.deleteDatabase(name)
    }

    private suspend fun enqueue(): UploadJob {
        assertTrue(
            journal.enqueue(
                listOf(file),
                UploadAlbum("test", "task-album"),
            ) is EnqueueResult.Accepted,
        )
        return journal.jobs().last()
    }

    /** A new process: claims of the previous one are released. */
    private suspend fun reopen() {
        db.close()
        db = UploadQueueDatabase.open(context, name)
        journal = UploadJournal(db)
        journal.release { it != "process-2" }
    }

    @Test fun replacementRetainsItsConsentAndVerificationAcrossRestarts() = runBlocking {
        val replacement = file.copy(replacement = ReplacementTarget(42, receipt.path, "v1"))
        journal.enqueue(listOf(replacement), null)
        val first = journal.claimNext("process-1")!!
        reopen()
        val resumed = journal.claimNext("process-2")!!
        assertEquals(first.id, resumed.id)
        assertEquals(replacement, resumed.selection)
        journal.accept(resumed, receipt)
        journal.release { true }
        reopen()
        val verify = journal.claimNext("process-3")!!
        assertEquals(receipt, verify.receipt)
        assertEquals(mapOf(FollowUp.Verify to StepState.Pending), verify.steps)
        journal.cancel()
        val cancelled = journal.jobs().single()
        assertEquals(UploadPhase.Cancelled, uploadEntries(listOf(cancelled), null).single().phase)
        assertEquals(0, uploadResult(listOf(cancelled))?.uploaded)
    }

    @Test fun cancelBeforeAcceptSurvivesReopenAndSuppressesEveryFollowUp() =
        runBlocking {
            enqueue()
            val claim = journal.claimNext("process-1")!!
            journal.cancel(setOf(claim.id))
            assertNull(journal.accept(claim, receipt))
            reopen()
            val restored = journal.jobs().single()
            assertEquals(TransferState.Cancelled, restored.state)
            assertNull(restored.receipt)
            assertFalse(restored.runnable)
            assertFalse(journal.hasUnfinished())
        }

    @Test fun cancelAfterAcceptKeepsTheReceipt() =
        runBlocking {
            enqueue()
            assertNotNull(journal.accept(journal.claimNext("process-1")!!, receipt))
            journal.cancel()
            reopen()
            val restored = journal.jobs().single()
            assertEquals(receipt, restored.receipt)
            assertEquals(TransferState.Accepted, restored.state)
            assertEquals(
                mapOf(
                    FollowUp.Verify to StepState.Suppressed,
                ),
                restored.steps,
            )
            assertFalse(journal.hasUnfinished())
        }

    @Test fun interruptedPutKeepsDestinationAndFencesTheOldExecutor() =
        runBlocking {
            enqueue()
            val claim = journal.claimNext("process-1")!!
            journal.pin(claim, receipt.path)
            assertNull(journal.claimNext("other-runner"))
            reopen()
            val uncertain = journal.jobs().single()
            assertEquals(TransferState.Uncertain, uncertain.state)
            assertEquals(receipt.path, uncertain.destination)
            assertNull(journal.accept(claim, receipt))
            val resumed = journal.claimNext("process-2")!!
            assertEquals(
                receipt.path,
                journal.pin(resumed, listOf("wrong", "new", "path"))!!.destination,
            )
            assertNotNull(journal.accept(resumed, receipt.copy(created = false)))
        }

    @Test fun failedVerificationCannotReleaseLinkOrAlbumEvenAfterReopen() = runBlocking {
        val id = enqueue().id
        val accepted = journal.accept(journal.claimNext("process-1")!!, receipt)!!
        assertEquals(mapOf(FollowUp.Verify to StepState.Pending), accepted.steps)
        journal.step(accepted, FollowUp.Verify, StepState.Attention)
        reopen()
        assertNull(journal.claimNext("process-2"))
        val failed = journal.jobs().single()
        assertTrue(failed.hasAttention)
        assertFalse(failed.active)
        assertEquals(0, uploadResult(listOf(failed))?.uploaded)
        journal.retry(setOf(id))
        val retry = journal.claimNext("process-2")!!
        assertEquals(receipt, retry.receipt)
        assertEquals(mapOf(FollowUp.Verify to StepState.Pending), retry.steps)
        journal.step(retry, FollowUp.Verify, StepState.Done)
        journal.release { true }
        reopen()
        val checked = journal.claimNext("process-3")!!
        assertEquals(
            mapOf(FollowUp.Verify to StepState.Done, FollowUp.Link to StepState.Pending, FollowUp.Album to StepState.Pending),
            checked.steps,
        )
    }

    @Test fun unfinishedStepsRunAfterReopenAndAFinishedOneDoesNot() =
        runBlocking {
            enqueue()
            val accepted = journal.accept(journal.claimNext("process-1")!!, receipt)!!
            val checked = journal.step(accepted, FollowUp.Verify, StepState.Done)!!
            journal.step(checked, FollowUp.Link, StepState.Done)
            reopen()
            val restored = journal.jobs().single()
            assertEquals(
                mapOf(FollowUp.Verify to StepState.Done, FollowUp.Link to StepState.Done, FollowUp.Album to StepState.Pending),
                restored.steps,
            )
            assertNull(restored.executor)
            assertTrue(restored.runnable)
            assertTrue(journal.hasUnfinished())
            assertNotNull(journal.claimNext("process-2"))
        }

    @Test fun deferredJobIsSkippedForTheRestOfThePassAndFencesItsOldClaim() =
        runBlocking {
            enqueue()
            val claim = journal.claimNext("process-1")!!
            val deferred = journal.defer(claim)!!
            assertEquals(TransferState.Uncertain, deferred.state)
            assertNull(deferred.executor)
            assertNull(journal.claimNext("process-1", skip = setOf(claim.id)))
            assertNull(journal.accept(claim, receipt))
            assertNotNull(journal.claimNext("process-1"))
        }

    @Test fun selectionSurvivesReopen() =
        runBlocking {
            enqueue()
            reopen()
            val restored = journal.jobs().single()
            assertEquals(file, restored.selection)
            assertEquals("content://media/external/images/media/42", restored.selection.identityUri)
            assertEquals(UploadAlbum("test", "task-album"), restored.album)
        }

    @Test fun rejectedStorageCommitDoesNotAcknowledgeEnqueue() =
        runBlocking {
            // Room opens lazily; a database never opened would open again on the next write.
            journal.jobs()
            db.close()
            assertEquals(EnqueueResult.Rejected, journal.enqueue(listOf(file), null))
        }
}
