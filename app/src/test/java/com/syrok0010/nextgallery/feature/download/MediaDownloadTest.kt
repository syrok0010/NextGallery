package com.syrok0010.nextgallery.feature.download

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityCandidate
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.MediaSourceKind
import com.syrok0010.nextgallery.core.network.memories.MediaStreamBody
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.timeline.remote.InMemoryMediaIdentityRegistry
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
    @Test fun `downloads cloud-only photo and video, writes bytes, and links local copies`() =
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
                publish(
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
            val savedUris = linkedMapOf<DownloadDisplayName, LocalMediaUri>()
            val nextId = AtomicInteger(10)
            val refreshed = CountDownLatch(2)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val repository = MediaDownloadRepository(
                    library = library,
                    remote = remoteStream { fileId ->
                        val bytes = payloads.getValue(fileId)
                        MediaStreamBody(
                            source = Buffer().write(bytes),
                            contentLengthBytes = bytes.size.toLong(),
                            mimeType = null,
                        )
                    },
                    saver = PhoneMediaSaver { request, write ->
                        val buffer = Buffer()
                        write(buffer)
                        val id = nextId.incrementAndGet()
                        val collection = when (request.kind) {
                            DownloadMediaKind.Image -> "images"
                            DownloadMediaKind.Video -> "video"
                        }
                        val uri = LocalMediaUri("content://media/external/$collection/media/$id")
                        synchronized(saved) {
                            saved[request] = buffer.readByteArray()
                            savedUris[request.displayName] = uri
                        }
                        uri
                    },
                    identities = identities,
                    scope = scope,
                    onDownloaded = { refreshed.countDown() },
                )

                assertEquals(
                    DownloadEnqueueResult.Accepted(2),
                    repository.submit(listOf(photoId, videoId)),
                )
                val done = withTimeout(5_000) {
                    repository.state.first { it.running == null && it.unseen != null }
                }
                assertEquals(DownloadResult(downloaded = 2, failed = 0), done.unseen)
                assertTrue(refreshed.await(5, TimeUnit.SECONDS))
                assertEquals(2, saved.size)
                assertArrayEquals(
                    payloads.getValue(101L),
                    saved.entries.single { it.key.displayName.value == "IMG_101.jpg" }.value,
                )
                assertArrayEquals(
                    payloads.getValue(202L),
                    saved.entries.single { it.key.displayName.value == "VID_202.mp4" }.value,
                )

                // Re-resolving the newly saved local URIs must yield the exact same MediaIds.
                val photoUri = savedUris.getValue(DownloadDisplayName.sanitize("IMG_101.jpg"))
                val videoUri = savedUris.getValue(DownloadDisplayName.sanitize("VID_202.mp4"))
                val photoLocal = MediaSourceIdentity(MediaSourceKind.Local, photoUri.value)
                val videoLocal = MediaSourceIdentity(MediaSourceKind.Local, videoUri.value)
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

    @Test fun `skips items already on phone or without a cloud copy`() =
        runBlocking {
            val library = MediaLibraryIndex().apply {
                publish(
                    listOf(
                        localOnlyItem(MediaId("local-only")),
                        mergedItem(MediaId("merged"), 42L),
                    ),
                )
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val repository = MediaDownloadRepository(
                    library = library,
                    remote = remoteStream { error("Should not stream") },
                    saver = PhoneMediaSaver { _, _ -> error("Should not save") },
                    identities = InMemoryMediaIdentityRegistry(),
                    scope = scope,
                    onDownloaded = { error("Should not refresh") },
                )
                assertEquals(
                    DownloadEnqueueResult.NothingToDownload,
                    repository.submit(listOf(MediaId("local-only"), MediaId("merged"))),
                )
                assertNull(repository.state.value.running)
                assertNull(repository.state.value.unseen)
            } finally {
                scope.cancel()
            }
        }

    @Test fun `deduplicates in-flight downloads and reports operation status`() =
        runBlocking {
            val gate = CompletableDeferred<Unit>()
            val mediaId = MediaId("cloud-1")
            val library = MediaLibraryIndex().apply {
                publish(
                    listOf(cloudItem(mediaId, 77L, "IMG_77.jpg", "image/jpeg", isVideo = false)),
                )
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val repository = MediaDownloadRepository(
                    library = library,
                    remote = remoteStream {
                        gate.await()
                        val bytes = ByteArray(1024) { 1 }
                        MediaStreamBody(
                            source = Buffer().write(bytes),
                            contentLengthBytes = bytes.size.toLong(),
                            mimeType = "image/jpeg",
                        )
                    },
                    saver = PhoneMediaSaver { _, write ->
                        write(Buffer())
                        LocalMediaUri("content://media/external/images/media/99")
                    },
                    identities = InMemoryMediaIdentityRegistry(),
                    scope = scope,
                    onDownloaded = {},
                )

                assertEquals(DownloadEnqueueResult.Accepted(1), repository.submit(listOf(mediaId)))
                assertEquals(
                    DownloadEnqueueResult.NothingToDownload,
                    repository.submit(listOf(mediaId)),
                )
                val runningSnapshots = withTimeout(5_000) {
                    repository.operations.first { list -> list.any { it.running } }
                }
                assertEquals(OperationKind.Download, runningSnapshots.single().kind)
                assertEquals(listOf(mediaId), runningSnapshots.single().media.map { it.mediaId })

                gate.complete(Unit)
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

    @Test fun `partial failure preserves error snapshot until consumeAll`() =
        runBlocking {
            val okId = MediaId("ok")
            val failId = MediaId("fail")
            val library = MediaLibraryIndex().apply {
                publish(
                    listOf(
                        cloudItem(okId, 1L, "ok.jpg", "image/jpeg", isVideo = false),
                        cloudItem(failId, 2L, "fail.jpg", "image/jpeg", isVideo = false),
                    ),
                )
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val repository = MediaDownloadRepository(
                    library = library,
                    remote = remoteStream { fileId ->
                        if (fileId == 2L) throw IOException("network error")
                        val bytes = "ok".encodeToByteArray()
                        MediaStreamBody(
                            source = Buffer().write(bytes),
                            contentLengthBytes = bytes.size.toLong(),
                            mimeType = "image/jpeg",
                        )
                    },
                    saver = PhoneMediaSaver { _, write ->
                        write(Buffer())
                        LocalMediaUri("content://media/external/images/media/50")
                    },
                    identities = InMemoryMediaIdentityRegistry(),
                    scope = scope,
                    onDownloaded = {},
                )

                repository.submit(listOf(okId, failId))
                val done = withTimeout(5_000) {
                    repository.state.first { it.running == null && it.unseen != null }
                }
                assertEquals(DownloadResult(downloaded = 1, failed = 1), done.unseen)
                val snapshots = withTimeout(5_000) {
                    repository.operations.first { list -> list.any { it.failed } }
                }
                assertTrue(snapshots.single().failed)

                // consumeSucceeded must leave failed results visible.
                repository.consumeSucceeded()
                assertEquals(
                    DownloadResult(downloaded = 1, failed = 1),
                    repository.state.value.unseen,
                )

                repository.consumeAll()
                assertNull(repository.state.value.unseen)
            } finally {
                scope.cancel()
            }
        }

    @Test fun `DownloadDisplayName sanitize strips paths and handles blank names`() {
        assertEquals("photo.jpg", DownloadDisplayName.sanitize("photo.jpg").value)
        assertEquals("photo.jpg", DownloadDisplayName.sanitize("folder/sub/photo.jpg").value)
        assertEquals("photo.jpg", DownloadDisplayName.sanitize("folder\\photo.jpg").value)
        assertEquals("media", DownloadDisplayName.sanitize("   ").value)
        assertEquals("media", DownloadDisplayName.sanitize("..").value)
        assertEquals("media", DownloadDisplayName.sanitize("/").value)
    }

    private fun remoteStream(open: suspend (fileId: Long) -> MediaStreamBody): RemoteMediaStream =
        object : RemoteMediaStream {
            override suspend fun <T> stream(
                fileId: Long,
                read: suspend (MediaStreamBody) -> T,
            ): T {
                val body = open(fileId)
                return body.source.use { read(body) }
            }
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
