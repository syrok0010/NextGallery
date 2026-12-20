package com.syrok0010.nextgallery.feature.download

import com.syrok0010.nextgallery.core.transfer.EnqueueResult

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityCandidate
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.MediaSourceKind
import com.syrok0010.nextgallery.core.network.memories.MediaStreamBody
import com.syrok0010.nextgallery.core.network.memories.MemoriesStreamHttpException
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.library.seed
import com.syrok0010.nextgallery.feature.timeline.remote.InMemoryMediaIdentityRegistry
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaDownloadTest {
    @Test fun `drains cloud-only photo and video, writes bytes, and links local copies`() =
        runBlocking {
            val identities = InMemoryMediaIdentityRegistry()
            val photoSource = MediaSourceIdentity(MediaSourceKind.Memories, "101")
            val videoSource = MediaSourceIdentity(MediaSourceKind.Memories, "202")
            val resolved = identities.resolve(
                listOf(
                    MediaIdentityCandidate(photoSource, aliases = emptySet()),
                    MediaIdentityCandidate(videoSource, aliases = emptySet()),
                ),
            )
            val photoId = resolved.mediaIds.getValue(photoSource)
            val videoId = resolved.mediaIds.getValue(videoSource)
            val library = MediaLibraryIndex().apply {
                seed(
                    listOf(
                        cloudItem(photoId, 101L, "IMG_101.jpg", "image/jpeg", isVideo = false),
                        cloudItem(videoId, 202L, "VID_202.mp4", "video/mp4", isVideo = true),
                    ),
                )
            }
            val payloads = mapOf(
                101L to "photo-bytes".encodeToByteArray(),
                202L to "video-bytes".encodeToByteArray(),
            )
            val saved = linkedMapOf<DownloadMediaRequest, ByteArray>()
            val savedUris = linkedMapOf<DownloadDisplayName, String>()
            val nextId = AtomicInteger(10)
            val refreshed = AtomicInteger(0)
            val scheduled = AtomicInteger(0)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val repository = MediaDownloadRepository(
                    hasAccess = { true },
                    library = library,
                    store = InMemoryDownloadStore(),
                    streamRemote = remoteStream { fileId ->
                        val bytes = payloads.getValue(fileId)
                        MediaStreamBody(
                            source = Buffer().write(bytes),
                            contentLengthBytes = bytes.size.toLong(),
                            mimeType = null,
                        )
                    },
                    saver = PhoneMediaSaver { request, onSaved, write ->
                        val buffer = Buffer()
                        write(buffer)
                        val id = nextId.incrementAndGet()
                        val collection = when (request.kind) {
                            DownloadMediaKind.Image -> "images"
                            DownloadMediaKind.Video -> "video"
                        }
                        val uri = "content://media/external/$collection/media/$id"
                        saved[request] = buffer.readByteArray()
                        savedUris[request.displayName] = uri
                        onSaved(uri)
                    },
                    identities = identities,
                    scope = scope,
                    onDownloaded = { refreshed.incrementAndGet() },
                    schedule = { scheduled.incrementAndGet() },
                )

                assertEquals(
                    EnqueueResult.Accepted(2),
                    repository.submit(listOf(photoId, videoId)),
                )
                assertEquals(1, scheduled.get())
                assertFalse(repository.drain())

                assertEquals(DownloadResult(downloaded = 2, failed = 0), repository.unseenResult())
                assertEquals(2, refreshed.get())
                assertEquals(2, saved.size)
                assertArrayEquals(
                    payloads.getValue(101L),
                    saved.entries.single { it.key.displayName.value == "IMG_101.jpg" }.value,
                )
                assertArrayEquals(
                    payloads.getValue(202L),
                    saved.entries.single { it.key.displayName.value == "VID_202.mp4" }.value,
                )

                val photoUri = savedUris.getValue(DownloadDisplayName.sanitize("IMG_101.jpg"))
                val videoUri = savedUris.getValue(DownloadDisplayName.sanitize("VID_202.mp4"))
                val photoLocal = MediaSourceIdentity(MediaSourceKind.Local, photoUri)
                val videoLocal = MediaSourceIdentity(MediaSourceKind.Local, videoUri)
                val localResolution = identities.resolve(
                    listOf(
                        MediaIdentityCandidate(photoLocal, aliases = emptySet()),
                        MediaIdentityCandidate(videoLocal, aliases = emptySet()),
                    ),
                )
                assertEquals(photoId, localResolution.mediaIds.getValue(photoLocal))
                assertEquals(videoId, localResolution.mediaIds.getValue(videoLocal))
            } finally {
                scope.cancel()
            }
        }

    @Test fun `access is required at submission and checked again before streaming`() =
        runBlocking {
            var access = false
            var opened = false
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val repository = repository(
                    scope,
                    hasAccess = { access },
                    stream = remoteStream {
                        opened = true
                        error("Unexpected stream")
                    },
                )
                assertEquals(EnqueueResult.NothingToTransfer, repository.submit(listOf(id)))
                access = true
                assertEquals(EnqueueResult.Accepted(1), repository.submit(listOf(id)))
                access = false
                assertFalse(repository.drain())
                assertFalse(opened)
                assertEquals(DownloadResult(0, 1), repository.unseenResult())
            } finally {
                scope.cancel()
            }
        }

    private val id = MediaId("cloud")

    private fun repository(
        scope: CoroutineScope,
        hasAccess: () -> Boolean = { true },
        store: DownloadJobDao = InMemoryDownloadStore(),
        schedule: suspend () -> Unit = {},
        saver: PhoneMediaSaver = PhoneMediaSaver { _, _, _ -> error("Unexpected save") },
        stream: suspend (Long, suspend (MediaStreamBody) -> Unit) -> Unit = remoteStream {
            MediaStreamBody(Buffer().writeUtf8("ok"), 2, "image/jpeg")
        },
    ) = MediaDownloadRepository(
        library = MediaLibraryIndex().apply {
            seed(listOf(cloudItem(id, 1L, "photo.jpg", "image/jpeg", false)))
        },
        store = store,
        hasAccess = hasAccess,
        streamRemote = stream,
        saver = saver,
        identities = InMemoryMediaIdentityRegistry(),
        scope = scope,
        onDownloaded = {},
        schedule = schedule,
    )

    @Test fun `user cancellation stops the active stream and keeps a clearable outcome`() = runTest {
        val started = CompletableDeferred<Unit>()
        val store = InMemoryDownloadStore()
        val repository = repository(backgroundScope, store = store, stream = remoteStream {
            started.complete(Unit)
            awaitCancellation()
        })
        repository.submit(listOf(id))
        val worker = async { repository.drain() }
        started.await()
        repository.cancel(store.jobs().single().id).join()
        assertFalse(worker.await())
        assertEquals(DownloadJobState.Cancelled, store.jobs().single().state)
        assertNull(repository.unseenResult())
        repository.clearFinished().join()
        assertTrue(store.jobs().isEmpty())
    }

    @Test fun `dismissing the summary preserves failures for retry and rechecks access`() = runTest {
        val store = InMemoryDownloadStore()
        var access = true
        var schedules = 0
        val repository = repository(
            backgroundScope, store = store, hasAccess = { access }, schedule = { schedules++ },
            stream = remoteStream { throw IOException("offline") },
        )
        repository.submit(listOf(id))
        repeat(3) { repository.drain() }
        repository.consumeAll()
        repository.entries.first { it.singleOrNull()?.seen == true }
        repository.clearFinished().join()
        val failed = store.jobs().single()
        assertEquals(DownloadProblem.Network, failed.problem)
        access = false
        repository.retry(failed.id).join()
        assertEquals(DownloadProblem.Access, store.jobs().single().problem)
        assertEquals(1, schedules)
        access = true
        repository.retry(failed.id).join()
        assertEquals(2, schedules)
        assertEquals(DownloadJobState.Queued, store.jobs().single().state)
        assertEquals(0, store.jobs().single().failures)
        repository.cancelAll().join()
        assertFalse(repository.drain())
        assertEquals(DownloadJobState.Cancelled, store.jobs().single().state)
    }

    @Test fun `cancelling queued items during a pass skips them without stopping the current file`() = runTest {
        val store = InMemoryDownloadStore(
            listOf("first", "second").mapIndexed { index, key ->
                DownloadJobEntity(key, key, index.toLong(), "$key.jpg", null)
            },
        )
        val opened = mutableListOf<Long>()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val repository = repository(backgroundScope, store = store, stream = remoteStream {
            opened += it
            started.complete(Unit)
            release.await()
            throw MemoriesStreamHttpException(404)
        })
        val worker = async { repository.drain() }
        started.await()
        repository.cancel("second").join()
        release.complete(Unit)
        assertFalse(worker.await())
        assertEquals(listOf(0L), opened)
        assertEquals(DownloadJobState.Failed, store.job("first")?.state)
        assertEquals(DownloadJobState.Cancelled, store.job("second")?.state)
    }

    @Test fun `cancelled worker leaves job available to the next pass in the same process`() = runTest {
        val started = CompletableDeferred<Unit>()
        var attempts = 0
        val repository = repository(backgroundScope, stream = remoteStream {
            if (++attempts == 1) {
                started.complete(Unit)
                awaitCancellation()
            }
            throw MemoriesStreamHttpException(404)
        })
        repository.submit(listOf(id))
        val worker = async { repository.drain() }
        started.await()
        worker.cancelAndJoin()
        assertNull(repository.unseenResult())
        assertFalse(repository.drain())
        assertEquals(2, attempts)
        assertEquals(DownloadResult(0, 1), repository.unseenResult())
    }

    @Test fun `failed scheduling or insert rejects submission without orphaned jobs`() = runTest {
        val store = InMemoryDownloadStore()
        val schedulingFailure = repository(backgroundScope, store = store, schedule = { error("Unavailable") })
        assertEquals(EnqueueResult.Rejected, schedulingFailure.submit(listOf(id)))
        val failingStore = object : DownloadJobDao by store {
            override suspend fun insert(jobs: List<DownloadJobEntity>) = error("Full")
        }
        val insertionFailure = repository(backgroundScope, store = failingStore)
        assertEquals(EnqueueResult.Rejected, insertionFailure.submit(listOf(id)))
        assertTrue(store.jobs().isEmpty())
    }

    @Test fun `local write failure does not retry the download`() = runTest {
        val repository = repository(backgroundScope, saver = PhoneMediaSaver { _, _, write ->
            write(object : okio.ForwardingSink(Buffer()) {
                override fun write(source: Buffer, byteCount: Long) = throw IOException("ENOSPC")
            })
        })
        repository.submit(listOf(id))
        assertFalse(repository.drain())
        assertEquals(DownloadResult(0, 1), repository.unseenResult())
    }

    @Test fun `incomplete response stops after three attempts across worker passes`() = runTest {
        val repository = repository(backgroundScope, saver = PhoneMediaSaver { _, _, write ->
            write(Buffer())
        }, stream = remoteStream { MediaStreamBody(Buffer().writeUtf8("x"), 2, "image/jpeg") })
        repository.submit(listOf(id))
        assertTrue(repository.drain())
        assertTrue(repository.drain())
        assertFalse(repository.drain())
        assertEquals(DownloadResult(0, 1), repository.unseenResult())
    }

    @Test fun `missing remote identity aborts publication instead of claiming success`() = runTest {
        var published = false
        val repository = repository(backgroundScope, saver = PhoneMediaSaver { _, onSaved, write ->
            write(Buffer())
            onSaved("content://media/external/images/media/7")
            published = true
        })
        repository.submit(listOf(id))
        assertFalse(repository.drain())
        assertFalse(published)
        assertEquals(DownloadResult(0, 1), repository.unseenResult())
    }

    @Test fun `skips items already on phone or without a cloud copy`() =
        runBlocking {
            val library = MediaLibraryIndex().apply {
                seed(
                    listOf(
                        localOnlyItem(MediaId("local-only")),
                        mergedItem(MediaId("merged"), 42L),
                    ),
                )
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val repository = MediaDownloadRepository(
                    hasAccess = { true },
                    library = library,
                    store = InMemoryDownloadStore(),
                    streamRemote = remoteStream { error("Should not stream") },
                    saver = PhoneMediaSaver { _, _, _ -> error("Should not save") },
                    identities = InMemoryMediaIdentityRegistry(),
                    scope = scope,
                    onDownloaded = { error("Should not refresh") },
                    schedule = { error("Should not schedule") },
                )
                assertEquals(
                    EnqueueResult.NothingToTransfer,
                    repository.submit(listOf(MediaId("local-only"), MediaId("merged"))),
                )
                assertNull(repository.unseenResult())
            } finally {
                scope.cancel()
            }
        }

    @Test fun `deduplicates active downloads and publishes operation status`() =
        runBlocking {
            val gate = CompletableDeferred<Unit>()
            val mediaId = MediaId("cloud-1")
            val library = MediaLibraryIndex().apply {
                seed(
                    listOf(cloudItem(mediaId, 77L, "IMG_77.jpg", "image/jpeg", isVideo = false)),
                )
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val repository = MediaDownloadRepository(
                    hasAccess = { true },
                    library = library,
                    store = InMemoryDownloadStore(),
                    streamRemote = remoteStream {
                        gate.await()
                        val bytes = ByteArray(1024) { 1 }
                        MediaStreamBody(
                            source = Buffer().write(bytes),
                            contentLengthBytes = bytes.size.toLong(),
                            mimeType = "image/jpeg",
                        )
                    },
                    saver = PhoneMediaSaver { _, onSaved, write ->
                        write(Buffer())
                        onSaved("content://media/external/images/media/99")
                    },
                    identities = InMemoryMediaIdentityRegistry().apply {
                        resolve(
                            listOf(
                                MediaIdentityCandidate(
                                    MediaSourceIdentity(MediaSourceKind.Memories, "77"),
                                    aliases = emptySet(),
                                ),
                            ),
                        )
                    },
                    scope = scope,
                    onDownloaded = {},
                )

                assertEquals(EnqueueResult.Accepted(1), repository.submit(listOf(mediaId)))
                assertEquals(
                    EnqueueResult.NothingToTransfer,
                    repository.submit(listOf(mediaId)),
                )
                val drainJob = async(Dispatchers.Default) { repository.drain() }
                val runningSnapshots = withTimeout(5_000) {
                    repository.operations.first { list -> list.any { it.running } }
                }
                assertEquals(OperationKind.Download, runningSnapshots.single().kind)
                assertEquals(listOf(mediaId), runningSnapshots.single().media.map { it.mediaId })

                gate.complete(Unit)
                assertFalse(drainJob.await())
                val doneSnapshots = withTimeout(5_000) {
                    repository.operations.first { list ->
                        list.isNotEmpty() && list.none { it.running }
                    }
                }
                assertFalse(doneSnapshots.single().failed)
                repository.consumeSucceeded()
                assertTrue(
                    withTimeout(5_000) { repository.operations.first { it.isEmpty() } }.isEmpty(),
                )
            } finally {
                scope.cancel()
            }
        }

    @Test fun `transient IO error requests worker retry while 404 fails permanently`() =
        runBlocking {
            val retryId = MediaId("retry")
            val missingId = MediaId("missing")
            val library = MediaLibraryIndex().apply {
                seed(
                    listOf(
                        cloudItem(retryId, 1L, "retry.jpg", "image/jpeg", isVideo = false),
                        cloudItem(missingId, 2L, "missing.jpg", "image/jpeg", isVideo = false),
                    ),
                )
            }
            val store = InMemoryDownloadStore()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val repository = MediaDownloadRepository(
                    hasAccess = { true },
                    library = library,
                    store = store,
                    streamRemote = remoteStream { fileId ->
                        when (fileId) {
                            1L -> throw IOException("network lost")
                            2L -> throw MemoriesStreamHttpException(404)
                            else -> error("unexpected")
                        }
                    },
                    saver = PhoneMediaSaver { _, onSaved, write ->
                        write(Buffer())
                        onSaved("content://media/external/images/media/50")
                    },
                    identities = InMemoryMediaIdentityRegistry(),
                    scope = scope,
                    onDownloaded = {},
                )

                repository.submit(listOf(retryId, missingId))
                assertTrue(repository.drain())

                val jobs = store.jobs()
                assertEquals(
                    DownloadJobState.Queued,
                    jobs.single { it.fileId == 1L }.state,
                )
                assertEquals(
                    DownloadJobState.Failed,
                    jobs.single { it.fileId == 2L }.state,
                )
                assertEquals(DownloadResult(downloaded = 0, failed = 1), repository.unseenResult())
                repository.consumeSucceeded()
                assertEquals(DownloadResult(downloaded = 0, failed = 1), repository.unseenResult())
                repository.consumeAll()
                assertNull(
                    withTimeout(5_000) {
                        repository.result.first { it == null }
                    },
                )
            } finally {
                scope.cancel()
            }
        }

    @Test fun `reschedules queued downloads after process death`() =
        runBlocking {
            val store = InMemoryDownloadStore(
                listOf(
                    DownloadJobEntity(
                        id = "stale-1",
                        mediaId = "cloud-stale",
                        fileId = 55L,
                        displayName = "stale.jpg",
                        takenAtEpochSeconds = 1_700_000_000L,
                    ),
                ),
            )
            val scheduled = CompletableDeferred<Unit>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                MediaDownloadRepository(
                    hasAccess = { true },
                    library = MediaLibraryIndex(),
                    store = store,
                    streamRemote = remoteStream { error("unused") },
                    saver = PhoneMediaSaver { _, _, _ -> error("unused") },
                    identities = InMemoryMediaIdentityRegistry(),
                    scope = scope,
                    onDownloaded = {},
                    schedule = { scheduled.complete(Unit) },
                )
                withTimeout(5_000) { scheduled.await() }
                val recovered = store.jobs().single()
                assertEquals(DownloadJobState.Queued, recovered.state)
            } finally {
                scope.cancel()
            }
        }

    @Test fun `resolveMediaKind derives image or video from mime type or display name`() {
        assertEquals(
            DownloadMediaKind.Video,
            resolveMediaKind("video/mp4", DownloadDisplayName.sanitize("clip")),
        )
        assertEquals(
            DownloadMediaKind.Video,
            resolveMediaKind(null, DownloadDisplayName.sanitize("VID_202.mp4")),
        )
        assertEquals(
            DownloadMediaKind.Image,
            resolveMediaKind("image/jpeg", DownloadDisplayName.sanitize("IMG_101.jpg")),
        )
        assertEquals(
            DownloadMediaKind.Image,
            resolveMediaKind(null, DownloadDisplayName.sanitize("IMG_101.jpg")),
        )
    }

    @Test fun `DownloadDisplayName sanitize strips paths and handles blank names`() {
        assertEquals("photo.jpg", DownloadDisplayName.sanitize("photo.jpg").value)
        assertEquals("photo.jpg", DownloadDisplayName.sanitize("folder/sub/photo.jpg").value)
        assertEquals("photo.jpg", DownloadDisplayName.sanitize("folder\\photo.jpg").value)
        assertEquals("media", DownloadDisplayName.sanitize("   ").value)
        assertEquals("media", DownloadDisplayName.sanitize("..").value)
        assertEquals("media", DownloadDisplayName.sanitize("/").value)
    }

    private fun remoteStream(
        open: suspend (fileId: Long) -> MediaStreamBody,
    ): suspend (Long, suspend (MediaStreamBody) -> Unit) -> Unit =
        { fileId, read ->
            val body = open(fileId)
            body.source.use { read(body) }
        }

    private fun cloudItem(
        mediaId: MediaId,
        fileId: Long,
        displayName: String,
        mimeType: String?,
        isVideo: Boolean,
    ) = MediaItem(
        mediaId = mediaId,
        dayId = 20_000,
        displayName = displayName,
        mimeType = mimeType,
        width = 100,
        height = 100,
        etag = "etag-$fileId",
        livePhotoId = null,
        auid = null,
        buid = null,
        sharedBy = null,
        takenAtEpochSeconds = 1_700_000_000L,
        isVideo = isVideo,
        videoDurationSeconds = null,
        isFavorite = false,
        isHidden = false,
        assetRef = MediaAssetRef.MemoriesFile(fileId),
    )

    private fun localOnlyItem(mediaId: MediaId) =
        MediaItem(
            mediaId = mediaId,
            dayId = 20_000,
            displayName = "local.jpg",
            mimeType = "image/jpeg",
            width = 100,
            height = 100,
            etag = null,
            livePhotoId = null,
            auid = null,
            buid = null,
            sharedBy = null,
            takenAtEpochSeconds = 1_700_000_000L,
            isVideo = false,
            videoDurationSeconds = null,
            isFavorite = false,
            isHidden = false,
            assetRef = MediaAssetRef.LocalContent(
                contentUri = "content://media/external/images/media/1",
                modifiedAtEpochSeconds = 1_700_000_000L,
                sizeBytes = 10L,
            ),
        )

    private fun mergedItem(mediaId: MediaId, fileId: Long) =
        cloudItem(mediaId, fileId, "merged.jpg", "image/jpeg", isVideo = false).copy(
            assetRef = MediaAssetRef.LocalFirst(
                local = MediaAssetRef.LocalContent(
                    contentUri = "content://media/external/images/media/2",
                    modifiedAtEpochSeconds = 1_700_000_000L,
                    sizeBytes = 10L,
                ),
                remote = MediaAssetRef.MemoriesFile(fileId),
            ),
        )
}

private class InMemoryDownloadStore(initial: List<DownloadJobEntity> = emptyList()) :
    DownloadJobDao {
    private val state = MutableStateFlow(initial)

    override suspend fun job(id: String) = state.value.find { it.id == id }

    override suspend fun jobs(): List<DownloadJobEntity> = state.value

    override fun observe(): Flow<List<DownloadJobEntity>> = state

    override suspend fun insert(jobs: List<DownloadJobEntity>) {
        state.value = state.value + jobs
    }

    override suspend fun update(job: DownloadJobEntity) {
        update(listOf(job))
    }

    override suspend fun update(jobs: List<DownloadJobEntity>) {
        val byId = jobs.associateBy { it.id }
        state.value = state.value.map { byId[it.id] ?: it }
    }

    override suspend fun clearFinished() {
        state.value = state.value.filterNot { it.state == DownloadJobState.Done || it.state == DownloadJobState.Cancelled }
    }
}
