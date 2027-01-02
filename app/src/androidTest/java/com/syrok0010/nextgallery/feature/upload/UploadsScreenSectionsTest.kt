package com.syrok0010.nextgallery.feature.upload

import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.hasProgressBarRangeInfo
import com.syrok0010.nextgallery.feature.deletion.CopyIssue
import com.syrok0010.nextgallery.feature.deletion.CopyProblem
import com.syrok0010.nextgallery.feature.deletion.DeletionStep
import com.syrok0010.nextgallery.feature.deletion.PhoneDeletion
import com.syrok0010.nextgallery.feature.deletion.VerificationResult
import com.syrok0010.nextgallery.core.media.MediaIdentity
import com.syrok0010.nextgallery.feature.deletion.DeletionItem
import com.syrok0010.nextgallery.feature.deletion.DeletionJob
import com.syrok0010.nextgallery.feature.deletion.DeletionScope
import com.syrok0010.nextgallery.feature.deletion.DeletionStage
import com.syrok0010.nextgallery.feature.deletion.DeletionState
import com.syrok0010.nextgallery.feature.deletion.DeletionTarget
import kotlinx.coroutines.flow.flowOf
import com.syrok0010.nextgallery.feature.albums.AlbumAdditionState
import com.syrok0010.nextgallery.feature.albums.AlbumAddResult
import com.syrok0010.nextgallery.feature.albums.AlbumRemovalState
import com.syrok0010.nextgallery.feature.albums.AlbumRemovalResult
import com.syrok0010.nextgallery.feature.library.LocalLibraryStatus
import android.text.format.Formatter
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.platform.app.InstrumentationRegistry
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.app.library.MediaLibraryStore
import com.syrok0010.nextgallery.app.ui.OperationStatus
import com.syrok0010.nextgallery.app.ui.rememberOperationStatus
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.TransferProgress
import com.syrok0010.nextgallery.core.network.dav.DavFilePath
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.operation.OperationState
import com.syrok0010.nextgallery.core.operation.OperationStatusSource
import com.syrok0010.nextgallery.core.operation.OperationSummary
import com.syrok0010.nextgallery.core.phone.PhoneVersion
import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.core.session.CredentialsStore
import com.syrok0010.nextgallery.core.session.SessionStore
import com.syrok0010.nextgallery.core.ui.uiText
import com.syrok0010.nextgallery.di.FakeMediaDownloadSource
import com.syrok0010.nextgallery.di.MediaTestContext
import com.syrok0010.nextgallery.feature.download.DownloadJobEntity
import com.syrok0010.nextgallery.feature.download.DownloadJobState
import com.syrok0010.nextgallery.feature.download.DownloadProblem
import com.syrok0010.nextgallery.feature.library.seed
import com.syrok0010.nextgallery.string
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** The uploads screen sorts files by what is left to do and offers actions for each section. */
class UploadsScreenSectionsTest {
    @get:Rule val rule = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val dbName = "uploads-screen-sections-test.db"
    private val account = AccountCredentials("http://test.syrok", "test", "fixture", "test")
    private val files = listOf(UPLOADED, REFUSED, OFFLINE)
    private val restarts = AtomicInteger()
    private lateinit var db: UploadQueueDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var queue: UploadQueue

    @Before fun setup() {
        context.deleteDatabase(dbName)
        db = UploadQueueDatabase.open(context, dbName)
        val sessions = SessionStore(
            object : CredentialsStore {
                override fun load() = account

                override fun save(credentials: AccountCredentials) = Unit
            },
        )
        val library = MediaLibraryStore().apply { seed(files.mapIndexed(::media)) }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        queue = UploadQueue(
            credentials = sessions.requireCredentials(),
            library = library,
            scope = scope,
            journal = UploadJournal(db),
            snapshot = { PhoneVersion(10, 1, 1) },
            followUps = UploadFollowUps(
                verify = { _, _, _, _ -> true },
                link = { _, _, _, _ -> true },
                album = { _, _, _, _ -> true },
            ),
            refreshLibrary = {},
            restart = { restarts.incrementAndGet() },
            discardParts = {},
        )
    }

    @After fun cleanup() =
        runBlocking {
            scope.coroutineContext[Job]!!.cancelAndJoin()
            db.close()
            context.deleteDatabase(dbName)
            Unit
        }

    @Test fun libraryWorkShowsWithoutTransfersAndDoesNotDuplicateTransferSummaries() {
        val indexing = flowOf(LocalLibraryStatus(hasAccess = true, loading = true))
        val upload = OperationSummary(OperationKind.Upload, uiText(R.string.transfer_to_cloud), OperationState.Active)
        val status = OperationStatus(emptyList(), mutableStateOf(listOf(upload)))
        rule.setContent {
            MediaTestContext { MaterialTheme { TestOperationsScreen(queue, status, indexing) } }
        }
        rule.onNodeWithText(string(R.string.operations_active)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.local_indexing_reindexing)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.operations_empty)).assertDoesNotExist()
        rule.onNodeWithText(string(R.string.transfer_to_cloud)).assertDoesNotExist()
    }

    @Test fun libraryAndFileResultsShareHeadingsAndOnlySuccessesAreCleared() {
        val additions = MutableStateFlow<AlbumAdditionState>(AlbumAdditionState.Done("Trip", AlbumAddResult(1, 0, 0), 0))
        val removals = flowOf(AlbumRemovalState.Done("Trip", AlbumRemovalResult(0, 1)))
        val failed = OperationSummary(
            OperationKind.RemoveFromAlbum, uiText(R.string.album_contents_error), state = OperationState.Attention,
        )
        val done = OperationSummary(OperationKind.AddToAlbum, uiText(R.string.album_add_done, "Trip", 1), OperationState.Done)
        val source = object : OperationStatusSource {
            override val operations = MutableStateFlow(listOf(failed, done))
            override fun consumeSucceeded() {
                additions.value = AlbumAdditionState.Idle
                operations.value = operations.value.filter { it.state == OperationState.Attention }
            }
            override fun consumeAll() = error("An error still needs attention")
        }
        val downloads = FakeMediaDownloadSource(
            jobs = listOf(
                DownloadJobEntity("a", "lake", 1, "Lake.jpg", null, state = DownloadJobState.Done),
                DownloadJobEntity("b", "hill", 2, "Hill.jpg", null,
                    state = DownloadJobState.Failed, problem = DownloadProblem.Network),
            ),
        )
        rule.setContent {
            MediaTestContext(downloads) {
                val status = rememberOperationStatus(listOf(source))
                MaterialTheme { TestOperationsScreen(queue, status, additions = additions, removals = removals) }
            }
        }

        fun heading(title: Int) = context.getString(R.string.transfers_count, string(title), 2)
        rule.onNodeWithText(heading(R.string.uploads_section_attention)).assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.album_remove_failed, 1)).assertIsDisplayed()
        rule.onNodeWithText("Hill.jpg").assertIsDisplayed()
        list().performScrollToNode(hasText(heading(R.string.uploads_section_done)))
        rule.onNodeWithText(string(R.string.uploads_clear)).performClick()
        rule.waitUntil(5000) { !visible(R.string.uploads_section_done) }
        assertEquals(listOf(failed), source.operations.value)
        assertEquals(listOf("b"), downloads.entries.value.map { it.id })
        rule.onNodeWithText(heading(R.string.uploads_section_attention)).assertIsDisplayed()
    }

    @Test fun queuedDeletionHasNoTransferActionsAndFailureDismissesOnlyItsOwnJob() {
        val id = MediaId("lake")
        val target = DeletionTarget(MediaIdentity(id, null, 1L), DeletionScope.CloudOnly, isVideo = false)
        val waiting = DeletionItem(target, "Lake.jpg")
        val history = TestDeletionHistory(DeletionState(jobs = listOf(
            DeletionJob("first", listOf(waiting.copy(stage = DeletionStage.Failed)), finished = true),
            DeletionJob("second", listOf(waiting)),
        )))
        rule.setContent {
            MediaTestContext { MaterialTheme { TestOperationsScreen(queue, deletions = history) } }
        }
        rule.onNodeWithText(string(R.string.deletion_queued)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.uploads_cancel_all)).assertDoesNotExist()
        rule.onNodeWithText(context.getString(android.R.string.ok)).performClick()
        assertEquals(listOf("first" to id), history.dismissed)
    }

    private fun target(id: Long) = DeletionTarget(
        MediaIdentity(MediaId("photo-$id"), "content://media/external/file/$id", id),
        DeletionScope.PhoneOnly, isVideo = false,
    )

    @Test fun confirmationAndMismatchesShareAttentionWhileVerificationMovesToInProgress() {
        val deletion = PhoneDeletion(scope, { error("Unexpected replacement") }) { _, _, _ ->
            error("Must wait for the user")
        }
        val ok = target(1)
        val different = CopyIssue(target(2), CopyProblem.Different)
        val downloads = FakeMediaDownloadSource(
            jobs = listOf(DownloadJobEntity("a", "lake", 3, "Lake.jpg", null, state = DownloadJobState.Done)),
        )
        deletion.start(listOf(ok, different.target)) { false }
        rule.setContent {
            MediaTestContext(downloads) {
                val status = rememberOperationStatus(listOf(deletion))
                MaterialTheme { TestOperationsScreen(queue, status, deletion = deletion) }
            }
        }
        rule.onNodeWithText(string(R.string.operations_active)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.delete_verifying)).assertIsDisplayed()
        rule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertExists()
        rule.onNodeWithText("photo-1").assertIsDisplayed()
        rule.onNodeWithText("photo-2").assertIsDisplayed()
        rule.runOnIdle {
            deletion.onVerificationResult(
                checkNotNull(deletion.state.value),
                VerificationResult.Completed(listOf(ok), listOf(different)),
            )
            deletion.requestDeletion(checkNotNull(deletion.state.value), canManage = false) { error("Need confirmation") }
        }
        val attention = string(R.string.uploads_section_attention)
        fun heading(count: Int) = context.getString(R.string.transfers_count, attention, count)
        rule.onNodeWithText(heading(2)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.operations_active)).assertDoesNotExist()
        rule.onNodeWithText(string(R.string.copy_continue)).assertIsDisplayed()
        rule.onNodeWithText("photo-2").assertIsDisplayed()
        list().performScrollToNode(hasText(string(R.string.uploads_clear)))
        rule.onNodeWithText(string(R.string.uploads_clear)).performClick()
        assertEquals(listOf(different), deletion.issues.value)
        assertEquals(DeletionStep.AwaitConfirmation, deletion.state.value?.step)
        rule.onNodeWithText(string(R.string.copy_continue)).performClick()
        rule.onNodeWithText(heading(1)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.operations_active)).assertIsDisplayed()
        rule.onAllNodesWithText(context.getString(android.R.string.cancel)).assertCountEquals(1)
        rule.onNodeWithText(string(R.string.copy_skip)).performClick()
        rule.onNodeWithText(heading(1)).assertDoesNotExist()
        rule.onNodeWithText(string(R.string.delete_verifying)).assertIsDisplayed()
        assertEquals(DeletionStep.Verify, deletion.state.value?.step)
    }

    @Test fun skippingAllMismatchesLeavesTheTransferErrorAndTheOngoingCheck() {
        val deletion = PhoneDeletion(scope, { error("Unexpected replacement") }) { _, _, _ ->
            error("Unexpected deletion")
        }
        deletion.start(listOf(target(1), target(2))) { false }
        deletion.onVerificationResult(checkNotNull(deletion.state.value), VerificationResult.Unavailable)
        deletion.start(listOf(target(3))) { false }
        val downloads = FakeMediaDownloadSource(
            jobs = listOf(DownloadJobEntity("a", "lake", 4, "Lake.jpg", null,
                state = DownloadJobState.Failed, problem = DownloadProblem.Network)),
        )
        rule.setContent {
            MediaTestContext(downloads) {
                val status = rememberOperationStatus(listOf(deletion))
                MaterialTheme { TestOperationsScreen(queue, status, deletion = deletion) }
            }
        }
        val heading = context.getString(R.string.transfers_count, string(R.string.uploads_section_attention), 3)
        rule.onNodeWithText(heading).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.copy_skip_all)).performClick()
        rule.onNodeWithText(heading).assertDoesNotExist()
        rule.onNodeWithText("Lake.jpg").assertIsDisplayed()
        rule.onNodeWithText(string(R.string.delete_verifying)).assertIsDisplayed()
        rule.onAllNodesWithText(context.getString(android.R.string.cancel)).assertCountEquals(1)
        assertEquals(DeletionStep.Verify, deletion.state.value?.step)
        assertEquals(emptyList<CopyIssue>(), deletion.issues.value)
    }

    @Test fun simultaneousTransfersShowBothDirectionsAndDispatchDownloadActions() = runBlocking {
        queue.submit(files.map(::MediaId))
        val downloads = FakeMediaDownloadSource(
            jobs = listOf(
                DownloadJobEntity("a", "lake", 1, "Lake.jpg", null),
                DownloadJobEntity("b", "beach", 2, "Beach.jpg", null),
                DownloadJobEntity("c", "mountains", 3, "Mountains.jpg", null,
                    state = DownloadJobState.Failed, problem = DownloadProblem.Network),
            ),
            progress = TransferProgress("lake", 400000, 1000000),
        )
        rule.setContent {
            MaterialTheme {
                MediaTestContext(downloads) { TestOperationsScreen(queue) }
            }
        }
        queue.drain { _, job, report ->
            report(500000L, 1000000L)
            rule.waitUntil(5000) { visible(R.string.transfer_to_cloud) }
            rule.onNodeWithText(string(R.string.transfer_to_phone)).assertIsDisplayed()
            rule.onNodeWithText(string(R.string.transfer_to_cloud)).assertIsDisplayed()
            rule.onNodeWithText(string(R.string.transfer_retry)).performClick()
            rule.onAllNodesWithContentDescription(string(R.string.uploads_cancel_file)).onFirst().performClick()
            assertEquals(listOf("c"), downloads.retries)
            assertEquals(listOf("c"), downloads.cancellations)
            list().performScrollToNode(hasText(string(R.string.uploads_cancel_all)))
            rule.onNodeWithText(string(R.string.uploads_cancel_all)).performClick()
            rule.waitUntil(5000) { queue.entries.value.all { it.phase == UploadPhase.Cancelled } }
            throw IOException("cancelled")
        }
        assertEquals(listOf("c"), downloads.cancellations)
        assertEquals(1, downloads.cancelledAll)
    }

    @Test fun byteCounterChangesBeforeTheFirstPercent() =
        runBlocking {
            queue.submit(listOf(MediaId(UPLOADED)))
            rule.setContent {
                MediaTestContext { MaterialTheme { TestOperationsScreen(queue) } }
            }
            queue.drain { account, job, report ->
                val total = 4_294_967_296L
                for (sent in listOf(1_048_576L, 2_097_152L)) {
                    report(sent, total)
                    val text = context.getString(
                        R.string.uploads_sent,
                        Formatter.formatShortFileSize(context, sent),
                        Formatter.formatShortFileSize(context, total),
                    )
                    rule.waitUntil(
                        5_000,
                    ) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
                    rule.onNodeWithText(text).assertIsDisplayed()
                }
                UploadedFile(
                    job.selection,
                    DavFilePath.of(account.userId, "/Photos/test.jpg"),
                    true,
                    42,
                )
            }
            Unit
        }

    @Test fun clearLeavesFilesThatNeedAttentionAndRetryNowShowsOnlyWhilePaused() =
        runBlocking {
            queue.submit(files.map(::MediaId))
            rule.setContent {
                MediaTestContext { MaterialTheme { TestOperationsScreen(queue) } }
            }

            // Queued files simply wait for the worker: nothing to hurry.
            rule.waitUntil(5_000) { visible(R.string.uploads_section_waiting) }
            noRetryNow()

            queue.drain { account, job, _ ->
                when (job.selection.displayName) {
                    "$UPLOADED.jpg" -> UploadedFile(
                        job.selection,
                        DavFilePath.of(account.userId, "/Photos/$UPLOADED.jpg"),
                        true,
                        42,
                    )

                    "$REFUSED.jpg" -> throw UploadException(UploadProblem.Http, 403)

                    else -> throw IOException("offline")
                }
            }

            // The sections follow the journal, the button follows the backoff: both must arrive.
            rule.waitUntil(
                5_000,
            ) { queue.paused.value && queue.entries.value.any { it.problem != null } }
            showSection(R.string.uploads_section_attention)
            showSection(R.string.uploads_section_done)
            showSection(R.string.uploads_section_waiting)
            rule.waitUntil(5_000) { retryNowCount() == 1 }
            rule
                .onNodeWithContentDescription(
                    string(R.string.uploads_retry_now),
                ).assertIsDisplayed()

            list().performScrollToNode(hasText(string(R.string.uploads_clear)))
            rule.onNodeWithText(string(R.string.uploads_clear)).performClick()

            rule.waitUntil(5_000) {
                queue.entries.value.none { it.selection.displayName == "$UPLOADED.jpg" } &&
                    !visible(R.string.uploads_section_done)
            }
            rule.onAllNodesWithText("$UPLOADED.jpg").assertCountEquals(0)
            showSection(R.string.uploads_section_attention)
            list().performScrollToNode(hasText("$REFUSED.jpg"))
            rule.onNodeWithText("$REFUSED.jpg").assertIsDisplayed()

            showSection(R.string.uploads_section_waiting)
            rule.onNodeWithContentDescription(string(R.string.uploads_retry_now)).performClick()

            rule.waitUntil(5_000) { restarts.get() == 1 }
            rule.waitUntil(5_000) { retryNowCount() == 0 }
            showSection(R.string.uploads_section_waiting)
            assertEquals(1, restarts.get())
        }

    private fun list() = rule.onNode(hasScrollToNodeAction())

    /** Scrolls the section into view: on a short screen a lazy list composes only what fits. */
    private fun showSection(title: Int) {
        list().performScrollToNode(hasText(string(title), substring = true))
        rule.onNodeWithText(string(title), substring = true).assertIsDisplayed()
    }

    private fun visible(title: Int) =
        rule.onAllNodesWithText(string(title), substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun retryNowCount() =
        rule
            .onAllNodesWithContentDescription(string(R.string.uploads_retry_now))
            .fetchSemanticsNodes()
            .size

    private fun noRetryNow() = assertEquals(0, retryNowCount())

    private fun media(index: Int, name: String) =
        MediaItem(
            MediaId(name), 1, "$name.jpg", "image/jpeg", null, null, null, null, null, null, null,
            1, false, null, false, false,
            MediaAssetRef.LocalContent("content://media/external/images/media/${index + 1}", 1, 10),
        )

    private companion object {
        const val UPLOADED = "uploaded"
        const val REFUSED = "refused"
        const val OFFLINE = "offline"
    }
}
