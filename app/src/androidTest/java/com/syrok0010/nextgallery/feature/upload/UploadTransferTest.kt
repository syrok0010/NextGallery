package com.syrok0010.nextgallery.feature.upload

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import com.syrok0010.nextgallery.app.library.MediaLibraryStore
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.network.NextcloudTransport
import com.syrok0010.nextgallery.core.network.capabilities.NextcloudCapabilitiesClient
import com.syrok0010.nextgallery.core.network.dav.DavUploader
import com.syrok0010.nextgallery.core.network.dav.FilesDavClient
import com.syrok0010.nextgallery.core.network.dav.UploadsDavClient
import com.syrok0010.nextgallery.core.network.loopbackServer
import com.syrok0010.nextgallery.core.network.memories.MemoriesApiClient
import com.syrok0010.nextgallery.core.network.origin
import com.syrok0010.nextgallery.core.phone.MediaStoreFiles
import com.syrok0010.nextgallery.core.phone.PhoneVersion
import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.core.session.CredentialsStore
import com.syrok0010.nextgallery.core.session.SessionStore
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * One file from the phone to the timeline folder over the real DAV, Memories and capabilities
 * clients. The server is MockWebServer; the phone file comes from a test [ContentProvider].
 */
class UploadTransferTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val dbName = "upload-transfer-test.db"
    private val photo = File(context.cacheDir, "upload-transfer-photo.jpg")
    private val requests = CopyOnWriteArrayList<String>()
    private val versionReads = CopyOnWriteArrayList<String?>()
    private val recorded = CopyOnWriteArrayList<RecordedRequest>()

    /** What the server answers instead of the happy path; null falls through to it. */
    @Volatile private var override: (RecordedRequest) -> MockResponse? = { null }

    @Volatile private var stamp = PhoneVersion(PHOTO_SIZE.toLong(), 1, 1)

    @Volatile private var versionAvailable = true

    @Volatile private var timelinePath = "/Photos"

    @Volatile private var partSize = 0L

    @Volatile private var phoneRefuses: Exception? = null
    private lateinit var server: MockWebServer
    private lateinit var db: UploadQueueDatabase
    private lateinit var journal: UploadJournal
    private lateinit var scope: CoroutineScope
    private lateinit var credentials: AccountCredentials
    private lateinit var uploadsClient: UploadsDavClient
    private lateinit var queue: UploadQueue
    private lateinit var transfer: UploadTransfer
    private var jobs = 0
    private val actions = mutableListOf<String>()

    @Before fun setup() {
        photo.writeBytes(ByteArray(PHOTO_SIZE) { it.toByte() })
        server = loopbackServer { request ->
            requests += "${request.method} ${request.target}"
            recorded += request
            override(request) ?: happyPath(request)
        }
        credentials = AccountCredentials(server.origin, "test", "password", "test")
        val sessions = SessionStore(
            object : CredentialsStore {
                override fun load() = credentials

                override fun save(credentials: AccountCredentials) = Unit
            },
        )
        context.deleteDatabase(dbName)
        db = UploadQueueDatabase.open(context, dbName)
        journal = UploadJournal(db)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val transport = NextcloudTransport(Json { ignoreUnknownKeys = true })
        val dav = FilesDavClient(transport) { credentials }
        uploadsClient = UploadsDavClient(transport, credentials)
        val phone = MediaStoreFiles(ContentResolver.wrap(PhoneFiles()))
        queue = UploadQueue(
            sessions.requireCredentials(),
            MediaLibraryStore(),
            scope,
            journal,
            { stamp },
            UploadFollowUps(
                verify = VerifyUpload(dav, phone),
                link = { _, _, file, _ -> actions.add("link ${file.fileId}") },
                album = { _, _, file, _ -> actions.add("album ${file.fileId}") },
            ),
            {},
            // The queue releases claims of other processes on start; the test claims as this one.
            processId = EXECUTOR,
            discardParts = uploadsClient::cancel,
        )
        transfer = newTransfer()
    }

    /** A transfer serves one pass: it reads the folder and the part size once. */
    private fun newTransfer(): UploadTransfer {
        val transport = NextcloudTransport(Json { ignoreUnknownKeys = true })
        val dav = FilesDavClient(transport) { credentials }
        return UploadTransfer(
            MediaStoreFiles(ContentResolver.wrap(PhoneFiles())),
            dav,
            DavUploader(
                dav,
                uploadsClient,
                NextcloudCapabilitiesClient(transport) { credentials },
            ),
            MemoriesApiClient(transport) { credentials },
            queue,
        )
    }

    @After fun cleanup() =
        runBlocking {
            scope.coroutineContext[Job]!!.cancelAndJoin()
            db.close()
            context.deleteDatabase(dbName)
            server.close()
            photo.delete()
            Unit
        }

    private suspend fun enqueueNewFile() {
        journal.enqueue(
            listOf(
                UploadSelection(
                    MediaAssetRef.LocalContent("content://phone/photo/1", 1, stamp.size),
                    "photo.jpg",
                    "image/jpeg",
                    stamp = stamp,
                ),
            ),
            UploadAlbum("test", "Trip"),
        )
    }

    private suspend fun enqueueReplacement() {
        val file = UploadSelection(
            MediaAssetRef.LocalContent("content://phone/photo/1", 1, stamp.size),
            "photo.jpg",
            "image/jpeg",
            stamp = stamp,
            replacement = ReplacementTarget(42, listOf("Photos", "photo.jpg"), "v1"),
        )
        assertTrue(queue.submitReplacement(file))
    }

    private fun RecordedRequest.queriesUploadedPhoto() =
        method == "PROPFIND" && target == PHOTO_PATH &&
            recorded.any { it.method == "MOVE" || (it.method == "PUT" && it.target == PHOTO_PATH) }

    private fun photoProperties(etag: String, fileId: Long = 42) =
        MockResponse
            .Builder()
            .code(207)
            .body(
                """
        <d:multistatus xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">
          <d:response><d:href>$PHOTO_PATH</d:href><d:propstat><d:prop>
            <d:getcontentlength>$PHOTO_SIZE</d:getcontentlength>
            <d:getetag>"$etag"</d:getetag><oc:fileid>$fileId</oc:fileid>
          </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
        </d:multistatus>
                """.trimIndent(),
            ).build()

    private fun digest() =
        MockResponse
            .Builder()
            .code(204)
            .addHeader(
                "OC-Checksum",
                "SHA256:1f825aa2f0020ef7cf91dfa30da4668d791c5d4824fc8e41354b89ec05795ab3",
            ).build()

    @Test fun newFilesUseOneChecksumBeforeLinkAndAlbumForPutAndMove() = runBlocking {
        override = { r ->
            when {
                r.queriesUploadedPhoto() -> photoProperties("v1")
                r.method == "PATCH" -> digest()
                else -> null
            }
        }
        for (size in listOf(100L, 4L)) {
            partSize = size
            actions.clear()
            recorded.clear()
            enqueueNewFile()
            assertFalse(queue.drain(newTransfer()::upload))
            val finalWrite = if (size == 4L) "MOVE" else "PUT"
            assertEquals(
                listOf(finalWrite, "PROPFIND", "PATCH", "PROPFIND"),
                recorded.takeLast(4).map { it.method },
            )
            val verification = recorded.takeLast(3)
            assertTrue(verification.all { it.target == PHOTO_PATH })
            assertEquals("0", verification.first().headers["Depth"])
            assertEquals("0", verification.last().headers["Depth"])
            assertEquals("\"v1\"", verification[1].headers["If-Match"])
            assertEquals(listOf("link 42", "album 42"), actions)
            assertEquals(StepState.Done, journal.jobs().last().steps[FollowUp.Verify])
        }
    }

    @Test fun aDifferentFileAtTheUploadedPathIsRejectedBeforeHashing() = runBlocking {
        override = { r ->
            if (r.queriesUploadedPhoto()) photoProperties("v1", fileId = 99) else null
        }
        enqueueNewFile()
        assertFalse(queue.drain(transfer::upload))
        assertEquals(mapOf(FollowUp.Verify to StepState.Attention), journal.jobs().single().steps)
        assertFalse(recorded.any { it.method == "PATCH" })
        assertTrue(actions.isEmpty())
    }

    @Test fun replacementDuringHashingIsRejectedEvenWithTheSameEtagAndSize() = runBlocking {
        override = { r ->
            when {
                r.method == "PATCH" -> digest()
                r.queriesUploadedPhoto() -> photoProperties("v1", fileId = if (recorded.any { it.method == "PATCH" }) 99 else 42)
                else -> null
            }
        }
        enqueueNewFile()
        assertFalse(queue.drain(transfer::upload))
        assertEquals(1, recorded.count { it.method == "PATCH" })
        assertEquals(mapOf(FollowUp.Verify to StepState.Attention), journal.jobs().single().steps)
        assertTrue(actions.isEmpty())
    }

    @Test fun failedDigestBlocksDownstreamActionsAndRetryNeverWritesAgain() = runBlocking {
        var matches = false
        override = { r ->
            when {
                r.queriesUploadedPhoto() -> photoProperties("v1")
                r.method == "PATCH" -> if (matches) digest() else MockResponse.Builder()
                    .code(204).addHeader("OC-Checksum", "SHA256:" + "a".repeat(64)).build()
                else -> null
            }
        }
        enqueueNewFile()
        assertFalse(queue.drain(transfer::upload))
        val failed = journal.jobs().single()
        assertEquals(mapOf(FollowUp.Verify to StepState.Attention), failed.steps)
        assertEquals(0, queue.unseenResult()?.uploaded)
        assertTrue(actions.isEmpty())
        matches = true
        journal.retry(setOf(failed.id))
        assertFalse(queue.drain { _, _, _ -> error("Only the SHA-256 step should retry") })
        assertEquals(listOf("PUT $PHOTO_PATH"), uploads())
        assertEquals(2, recorded.count { it.method == "PATCH" })
        assertEquals(listOf("link 42", "album 42"), actions)
        assertEquals(1, queue.unseenResult()?.uploaded)
    }

    @Test fun interruptionThenChangedLocalVersionCannotLinkAnUnverifiedWrite() = runBlocking {
        override = { r ->
            when {
                r.queriesUploadedPhoto() -> photoProperties("v1")
                r.method == "PATCH" -> MockResponse.Builder().code(503).build()
                else -> null
            }
        }
        enqueueNewFile()
        assertTrue(queue.drain(transfer::upload))
        assertEquals(mapOf(FollowUp.Verify to StepState.Pending), journal.jobs().single().steps)
        assertNull(queue.unseenResult())
        stamp = stamp.copy(generation = 2)
        assertFalse(queue.drain { _, _, _ -> error("No second PUT") })
        assertEquals(mapOf(FollowUp.Verify to StepState.Attention), journal.jobs().single().steps)
        assertTrue(actions.isEmpty())
        assertEquals(1, recorded.count { it.method == "PATCH" })
    }

    @Test fun anExistingIdenticalFileIsNotHashedTwice() = runBlocking {
        override = { r ->
            when (r.method) {
                "PROPFIND" -> photoProperties("v1")
                "PATCH" -> digest()
                else -> null
            }
        }
        enqueueNewFile()
        assertFalse(queue.drain(transfer::upload))
        assertEquals(1, recorded.count { it.method == "PATCH" })
        assertTrue(uploads().isEmpty())
        assertEquals(listOf("link 42", "album 42"), actions)
        assertEquals(1, queue.unseenResult()?.existing)
    }

    @Test fun replacementResumesItsPartsAndRetriesOnlyVerificationAfterReceipt() =
        runBlocking {
            partSize = 4
            var attempt = 1
            var moved = false
            override = { r ->
                when {
                    r.method == "PROPFIND" && r.target == PHOTO_PATH -> photoProperties(if (moved) "v2" else "v1")

                    r.method == "PUT" &&
                        r.target.endsWith(
                            "/2",
                        ) &&
                        attempt == 1 -> MockResponse.Builder().code(503).build()

                    r.method == "PROPFIND" && attempt == 2 ->
                        MockResponse
                            .Builder()
                            .code(207)
                            .body(
                                """<d:multistatus xmlns:d="DAV:"><d:response><d:href>${r.target}/1</d:href>
                    <d:propstat><d:prop><d:getcontentlength>4</d:getcontentlength></d:prop>
                    <d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>""",
                            ).build()

                    r.method == "MOVE" -> {
                        moved = true
                        MockResponse.Builder().code(204).build()
                    }

                    r.method == "PATCH" -> if (attempt == 2) {
                        MockResponse
                            .Builder()
                            .code(
                                503,
                            ).build()
                    } else {
                        digest()
                    }

                    else -> null
                }
            }
            enqueueReplacement()
            assertTrue(queue.drain(transfer::upload))
            val job = journal.jobs().single()
            assertEquals(TransferState.Uncertain, job.state)
            assertFalse(recorded.any { it.method == "DELETE" })
            attempt = 2
            assertTrue(queue.drain(newTransfer()::upload))
            val pending = journal.jobs().single()
            assertEquals(mapOf(FollowUp.Verify to StepState.Pending), pending.steps)
            val paused = uploadEntries(listOf(pending), null).single()
            assertTrue(paused.verifying)
            assertEquals(UploadPhase.Waiting, paused.phase)
            assertNull(queue.unseenResult())
            attempt = 3
            assertFalse(queue.drain { _, _, _ -> error("Must retry the check alone") })
            val root = "/remote.php/dav/uploads/test/${job.id}"
            assertEquals(
                listOf(
                    "MKCOL $root",
                    "PUT $root/1",
                    "PUT $root/2",
                    "PUT $root/2",
                    "PUT $root/3",
                    "MOVE $root/.file",
                ),
                uploads(),
            )
            assertEquals(mapOf(FollowUp.Verify to StepState.Done), journal.jobs().single().steps)
            assertEquals(1, queue.unseenResult()?.uploaded)
        }

    @Test fun singlePartReplacementRecoversLostMoveResponseWithoutAnotherWrite() =
        runBlocking {
            partSize = 100
            var moved = false
            override = { r ->
                when (r.method) {
                    "PROPFIND" -> if (r.target == PHOTO_PATH) photoProperties(if (moved) "v2" else "v1") else null

                    "MOVE" -> {
                        moved = true
                        MockResponse.Builder().code(504).build()
                    }

                    "PATCH" -> digest()

                    else -> null
                }
            }
            enqueueReplacement()
            assertTrue(queue.drain(transfer::upload))
            assertFalse(queue.drain(newTransfer()::upload))
            assertEquals(listOf("MKCOL", "PUT", "MOVE"), uploads().map { it.substringBefore(' ') })
            assertEquals(1, recorded.count { it.method == "PATCH" })
            assertEquals(1, queue.unseenResult()?.uploaded)
            assertTrue(journal.jobs().single().steps.isEmpty())
        }

    @Test fun replacementRefusesAnotherFileAtTheConfirmedPathEvenWithTheSameEtag() = runBlocking {
        override = { r ->
            if (r.method == "PROPFIND" && r.target == PHOTO_PATH) photoProperties("v1", fileId = 99) else null
        }
        enqueueReplacement()
        assertFalse(queue.drain(transfer::upload))
        assertEquals(UploadProblem.Replacement, journal.jobs().single().problem)
        assertEquals(listOf("PROPFIND $PHOTO_PATH"), requests.toList())
    }

    @Test fun changedDestinationIsNeverOverwrittenOrRedirected() =
        runBlocking {
            override = { r ->
                when (r.method) {
                    "PROPFIND" -> if (r.target == PHOTO_PATH) photoProperties("v2") else null

                    "PATCH" ->
                        MockResponse
                            .Builder()
                            .code(
                                204,
                            ).addHeader("OC-Checksum", "SHA256:" + "a".repeat(64))
                            .build()

                    else -> null
                }
            }
            enqueueReplacement()
            assertFalse(queue.drain(transfer::upload))
            assertEquals(UploadProblem.Replacement, journal.jobs().single().problem)
            assertTrue(uploads().isEmpty())
        }

    @Test fun cancelledReplacementDropsOnlyItsTemporaryCollection() =
        runBlocking {
            partSize = 4
            val removed = kotlinx.coroutines.CompletableDeferred<String>()
            override = { r ->
                when (r.method) {
                    "PROPFIND" -> if (r.target == PHOTO_PATH) photoProperties("v1") else null

                    "PUT" -> MockResponse.Builder().code(503).build()

                    "DELETE" -> {
                        removed.complete(r.target)
                        MockResponse.Builder().code(204).build()
                    }

                    else -> null
                }
            }
            enqueueReplacement()
            assertTrue(queue.drain(transfer::upload))
            val id = journal.jobs().single().id
            queue.cancel(id)
            assertEquals(
                "/remote.php/dav/uploads/test/$id",
                kotlinx.coroutines.withTimeout(5000) {
                    removed.await()
                },
            )
            assertEquals(TransferState.Cancelled, journal.jobs().single().state)
        }

    @Test fun matchingDigestCannotAcceptAnOriginalChangedDuringTheCheck() =
        runBlocking {
            val selection = UploadSelection(
                MediaAssetRef.LocalContent("content://phone/photo/1", 1, stamp.size),
                "photo.jpg",
                "image/jpeg",
                stamp = stamp,
            )
            journal.enqueue(listOf(selection), album = null)
            // SHA-256 of the test provider's bytes 0..9.
            val checksum = "SHA256:1f825aa2f0020ef7cf91dfa30da4668d791c5d4824fc8e41354b89ec05795ab3"
            val properties = """
                <d:multistatus xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">
                  <d:response><d:propstat><d:prop>
                    <d:getcontentlength>$PHOTO_SIZE</d:getcontentlength>
                    <d:getetag>"v1"</d:getetag><oc:fileid>42</oc:fileid>
                  </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
                </d:multistatus>
            """.trimIndent()
            override = { request ->
                when (request.method) {
                    "PROPFIND" -> MockResponse.Builder().code(207).body(properties).build()

                    "PATCH" -> {
                        stamp = stamp.copy(generation = 2)
                        MockResponse.Builder().code(204).addHeader("OC-Checksum", checksum).build()
                    }

                    else -> null
                }
            }

            queue.drain(transfer::upload)

            assertEquals(
                listOf("PROPFIND", "PATCH", "PROPFIND"),
                recorded.filter { it.target == PHOTO_PATH }.map { it.method },
            )
            val job = journal.jobs().single()
            assertEquals(UploadProblem.Source, job.problem)
            assertNull(job.receipt)
        }

    @Test fun wholeAndChunkedUploadsReportBytesOfTheWholeFile() =
        runBlocking {
            for (size in listOf(0L, 4L)) {
                partSize = size
                val reports = CopyOnWriteArrayList<Pair<Long, Long>>()
                assertNotNull(
                    newTransfer().upload(
                        credentials,
                        claim(),
                    ) { sent, total -> reports += sent to total },
                )
                assertEquals(0L to PHOTO_SIZE.toLong(), reports.first())
                assertEquals(PHOTO_SIZE.toLong() to PHOTO_SIZE.toLong(), reports.last())
                assertTrue(reports.all { it.second == PHOTO_SIZE.toLong() })
                if (size > 0L) assertTrue(reports.any { it.first == 4L })
            }
        }

    @Test fun phoneFileThatCannotBeReadIsAProblemWithTheSourceNotARetry() =
        runBlocking {
            for (refusal in listOf(
                FileNotFoundException("deleted"),
                SecurityException("permission revoked"),
                UnsupportedOperationException("original unavailable"),
            )) {
                phoneRefuses = refusal

                val error = failure()

                assertEquals(
                    refusal.toString(),
                    UploadProblem.Source,
                    (error as UploadException).problem,
                )
                assertFalse(error.temporary)
            }
        }

    @Test fun lostConnectionIsTemporary() =
        runBlocking {
            server.close()

            val error = failure()

            assertFalse(error.toString(), error is UploadException)
            assertTrue(error.temporary)
        }

    @Test fun missingTimelineFolderIsAFolderProblem() =
        runBlocking {
            for (code in listOf(404, 409)) {
                override = {
                    if (it.method == "PUT") {
                        MockResponse
                            .Builder()
                            .code(
                                code,
                            ).build()
                    } else {
                        null
                    }
                }

                val error = failure() as UploadException

                assertEquals(UploadProblem.Directory to code, error.problem to error.httpStatus)
                assertFalse(error.temporary)
            }
        }

    @Test fun otherServerAnswersKeepTheirStatusAndOnlyBusyOnesAreRetried() =
        runBlocking {
            for ((code, temporary) in listOf(
                400 to false,
                403 to false,
                507 to false,
                500 to true,
                503 to true,
                423 to true,
            )) {
                override = {
                    if (it.method == "PUT") {
                        MockResponse
                            .Builder()
                            .code(
                                code,
                            ).build()
                    } else {
                        null
                    }
                }

                val error = failure() as UploadException

                assertEquals(UploadProblem.Http to code, error.problem to error.httpStatus)
                assertEquals("HTTP $code", temporary, error.temporary)
            }
        }

    @Test fun memoriesFailureAndATimelineWithoutAFolderAreReportedAsSuch() =
        runBlocking {
            override = {
                if ("memories" in it.target) {
                    MockResponse
                        .Builder()
                        .code(
                            500,
                        ).build()
                } else {
                    null
                }
            }
            val memories = failure() as UploadException
            assertEquals(UploadProblem.Memories to 500, memories.problem to memories.httpStatus)

            override = { null }
            timelinePath = " ; "
            val timeline = failure() as UploadException
            assertEquals(UploadProblem.Timeline, timeline.problem)
            assertFalse(requests.any { it.startsWith("PUT") })
        }

    @Test fun capabilitiesFailureKeepsItsStatus() =
        runBlocking {
            override = {
                if ("capabilities" in it.target) {
                    MockResponse
                        .Builder()
                        .code(
                            503,
                        ).build()
                } else {
                    null
                }
            }

            val error = failure() as UploadException

            assertEquals(UploadProblem.Http to 503, error.problem to error.httpStatus)
            assertTrue(error.temporary)
        }

    @Test fun onlyAFileLargerThanOnePartIsSentInParts() =
        runBlocking {
            for (size in listOf(0L, PHOTO_SIZE.toLong(), PHOTO_SIZE + 1L)) {
                partSize = size
                transfer = newTransfer()
                requests.clear()

                assertNotNull(transfer.upload(credentials, claim()) { _, _ -> })

                assertEquals("part size $size", listOf("PUT $PHOTO_PATH"), uploads())
            }

            assertTrue(versionReads.isEmpty())
            partSize = 4
            transfer = newTransfer()
            requests.clear()
            val uploaded = transfer.upload(credentials, claim()) { _, _ -> }

            assertEquals(
                PHOTO_PATH,
                "/remote.php/dav/files/test/" + uploaded!!.path.segments.joinToString("/"),
            )
            val upload = uploads().first().substringAfter("MKCOL ")
            assertTrue(upload, upload.startsWith("/remote.php/dav/uploads/test/"))
            assertEquals(listOf("PUT $upload/3"), versionReads.toList())
            assertEquals(
                listOf(
                    "MKCOL $upload",
                    "PUT $upload/1",
                    "PUT $upload/2",
                    "PUT $upload/3",
                    "MOVE $upload/.file",
                ),
                uploads(),
            )
        }

    @Test fun aChangedOriginalAfterTheLastPartBlocksAssemblyAndSkipsVerification() = runBlocking {
        partSize = 4
        override = { request ->
            if (request.method == "PUT" && request.target.endsWith("/3")) {
                stamp = stamp.copy(generation = 2)
            }
            null
        }
        enqueueNewFile()
        assertFalse(queue.drain(transfer::upload))
        val job = journal.jobs().single()
        val root = "/remote.php/dav/uploads/test/${job.id}"
        assertEquals(listOf("PUT $root/3", "DELETE $root"), requests.takeLast(2))
        assertFalse(recorded.any { it.method == "MOVE" || it.method == "PATCH" })
        assertEquals(UploadProblem.Source, job.problem)
        assertNull(job.receipt)
        assertTrue(actions.isEmpty())
    }

    @Test fun aMissingVersionStopsAssemblyEvenIfRemovingPartsFails() = runBlocking {
        partSize = 4
        versionAvailable = false
        override = { if (it.method == "DELETE") MockResponse.Builder().code(503).build() else null }

        val error = failure() as UploadException

        assertEquals(UploadProblem.Source, error.problem)
        assertFalse(error.temporary)
        assertEquals("DELETE", recorded.last().method)
        assertFalse(recorded.any { it.method == "MOVE" })
    }

    @Test fun wholeAndChunkedUploadsSendOriginalTimestampAsMtime() =
        runBlocking {
            val dayX = 1_750_000_000L
            for ((size, method) in listOf(0L to "PUT", 4L to "MOVE")) {
                partSize = size
                transfer = newTransfer()
                recorded.clear()

                assertNotNull(
                    transfer.upload(
                        credentials,
                        claim(takenAtEpochSeconds = dayX, modifiedAtEpochSeconds = dayX + 100),
                    ) { _, _ -> },
                )

                val finalWrite = recorded.last { it.method == method }
                assertEquals("part size $size", dayX.toString(), finalWrite.headers["X-OC-Mtime"])
            }

            partSize = 0L
            transfer = newTransfer()
            recorded.clear()
            assertNotNull(
                transfer.upload(credentials, claim(modifiedAtEpochSeconds = 1L)) { _, _ -> },
            )
            assertNull(recorded.last { it.method == "PUT" }.headers["X-OC-Mtime"])
        }

    /** Requests that create something on the server, without the reads around them. */
    private fun uploads() =
        requests.filter { it.substringBefore(' ') in setOf("PUT", "MKCOL", "MOVE") }

    private suspend fun failure(): Exception {
        try {
            transfer.upload(credentials, claim()) { _, _ -> }
        } catch (error: Exception) {
            return error
        }
        throw AssertionError("The upload succeeded")
    }

    /** A fresh job claimed by this test, so the transfer pins its own name. */
    private suspend fun claim(
        modifiedAtEpochSeconds: Long? = 1,
        takenAtEpochSeconds: Long? = null,
    ): UploadJob {
        val selection = UploadSelection(
            MediaAssetRef.LocalContent(
                "content://phone/photo/${++jobs}",
                modifiedAtEpochSeconds,
                1,
            ),
            "photo.jpg",
            "image/jpeg",
            stamp = stamp,
            takenAtEpochSeconds = takenAtEpochSeconds,
        )
        journal.enqueue(listOf(selection), album = null)
        return journal.claimNext(EXECUTOR)!!
    }

    private fun happyPath(request: RecordedRequest): MockResponse =
        when {
            "apps/memories/api/config" in request.target ->
                json("""{"version":"11.1.4","timeline_path":"$timelinePath"}""")

            "cloud/capabilities" in request.target ->
                json(
                    """{"ocs":{"data":{"capabilities":{"files":{"chunked_upload":{"max_size":$partSize}}}}}}""",
                )

            request.method == "PROPFIND" -> MockResponse.Builder().code(404).build()

            request.method == "DELETE" && "/dav/uploads/" in request.target -> MockResponse.Builder().code(204).build()

            request.method == "PUT" || request.method == "MKCOL" || request.method == "MOVE" ->
                MockResponse.Builder().code(201).addHeader("OC-FileId", "00000042ocabcdef").build()

            else -> MockResponse.Builder().code(500).build()
        }

    private fun json(body: String) =
        MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    /** The phone's media: [photo] under every URI, unless [phoneRefuses] says otherwise. */
    private inner class PhoneFiles : ContentProvider() {
        override fun onCreate() = true

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            assertTrue(MediaStore.getRequireOriginal(uri))
            phoneRefuses?.let { throw it }
            return ParcelFileDescriptor.open(photo, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor =
            MatrixCursor(checkNotNull(projection)).apply {
                versionReads += requests.lastOrNull()
                if (versionAvailable) addRow(arrayOf(stamp.size, stamp.modified, stamp.generation))
            }

        override fun getType(uri: Uri) = "image/jpeg"

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ) = 0
    }

    private companion object {
        const val EXECUTOR = "test-process"
        const val PHOTO_SIZE = 10
        const val PHOTO_PATH = "/remote.php/dav/files/test/Photos/photo.jpg"
    }
}
