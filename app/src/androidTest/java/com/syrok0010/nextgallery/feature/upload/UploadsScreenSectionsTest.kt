package com.syrok0010.nextgallery.feature.upload

import android.text.format.Formatter
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.platform.app.InstrumentationRegistry
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.di.MediaTestContext
import com.syrok0010.nextgallery.app.ui.TransferEntry
import com.syrok0010.nextgallery.app.ui.TransfersScreen
import com.syrok0010.nextgallery.app.ui.TransferDirection
import com.syrok0010.nextgallery.app.ui.TransferPhase
import com.syrok0010.nextgallery.feature.download.DownloadProblem
import androidx.compose.ui.test.onFirst
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.network.dav.DavFilePath
import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.core.session.CredentialsStore
import com.syrok0010.nextgallery.core.session.SessionStore
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.router.AppNavigator
import com.syrok0010.nextgallery.string
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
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
        val library = MediaLibraryIndex().apply { publish(files.mapIndexed(::media)) }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        queue = UploadQueue(
            credentials = sessions.requireCredentials(),
            library = library,
            scope = scope,
            journal = UploadJournal(db),
            snapshot = { SourceStamp(10, 1, 1) },
            followUps = UploadFollowUps(
                link = { _, _, _, _ -> true },
                album = { _, _, _, _ -> true },
            ),
            refreshLibrary = {},
            restart = { restarts.incrementAndGet() },
        )
    }

    @After fun cleanup() =
        runBlocking {
            scope.coroutineContext[Job]!!.cancelAndJoin()
            db.close()
            context.deleteDatabase(dbName)
            Unit
        }

    @Test fun simultaneousTransfersShowBothDirectionsAndDispatchDownloadActions() = runBlocking {
        queue.submit(files.map(::MediaId))
        val incoming = listOf(
            TransferEntry("a", TransferDirection.ToPhone, "Lake.jpg", TransferPhase.Active,
                bytes = 400000, totalBytes = 1000000, cancellable = true),
            TransferEntry("b", TransferDirection.ToPhone, "Beach.jpg", TransferPhase.Waiting, cancellable = true),
            TransferEntry("c", TransferDirection.ToPhone, "Mountains.jpg", TransferPhase.Error.Download(DownloadProblem.Network, true), cancellable = true),
        )
        var cancelled: String? = "none"
        var retried = ""
        rule.setContent {
            MaterialTheme {
                MediaTestContext { TransfersScreen(queue, AppNavigator(), incomingOverride = incoming, cancelDownloadOverride = { cancelled = it }, retryDownloadOverride = { retried = it }, clearDownloadsOverride = {}) }
            }
        }
        queue.drain { _, job, report ->
            report(500000L, 1000000L)
            rule.waitUntil(5000) { visible(R.string.transfer_to_cloud) }
            rule.onNodeWithText(string(R.string.transfer_to_phone)).assertIsDisplayed()
            rule.onNodeWithText(string(R.string.transfer_to_cloud)).assertIsDisplayed()
            rule.onNodeWithText(string(R.string.transfer_retry)).performClick()
            rule.onAllNodesWithContentDescription(string(R.string.uploads_cancel_file)).onFirst().performClick()
            assertEquals("c", retried)
            assertEquals("c", cancelled)
            list().performScrollToNode(hasText(string(R.string.uploads_cancel_all)))
            rule.onNodeWithText(string(R.string.uploads_cancel_all)).performClick()
            rule.waitUntil(5000) { queue.entries.value.all { it.phase == UploadPhase.Cancelled } }
            throw IOException("cancelled")
        }
        assertEquals(null, cancelled)
    }

    @Test fun byteCounterChangesBeforeTheFirstPercent() =
        runBlocking {
            queue.submit(listOf(MediaId(UPLOADED)))
            rule.setContent {
                MediaTestContext { MaterialTheme { TransfersScreen(queue, AppNavigator(), incomingOverride = emptyList(), cancelDownloadOverride = {}, retryDownloadOverride = {}, clearDownloadsOverride = {}) } }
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
                MediaTestContext { MaterialTheme { TransfersScreen(queue, AppNavigator(), incomingOverride = emptyList(), cancelDownloadOverride = {}, retryDownloadOverride = {}, clearDownloadsOverride = {}) } }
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
