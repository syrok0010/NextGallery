package com.syrok0010.nextgallery.feature.download

import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.MediaSourceKind
import com.syrok0010.nextgallery.core.media.hasLocalCopy
import com.syrok0010.nextgallery.core.network.memories.MediaStreamBody
import com.syrok0010.nextgallery.core.network.memories.MemoriesStreamHttpException
import com.syrok0010.nextgallery.core.operation.OperationStatusSnapshot
import com.syrok0010.nextgallery.core.operation.OperationStatusSource
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import java.io.IOException
import java.net.URLConnection
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal sealed interface DownloadEnqueueResult {
    data class Accepted(val count: Int) : DownloadEnqueueResult

    data object Rejected : DownloadEnqueueResult

    data object NothingToDownload : DownloadEnqueueResult
}

private enum class DownloadAttempt { Saved, RetryLater, Failed }

/**
 * Persistent queue of remote-to-phone downloads. Room keeps every job across process death;
 * [DownloadWorker] drains the queue in the background with a foreground notification, while the
 * library header pill, tile indicators, and notification all project the same queue state.
 */
internal class MediaDownloadRepository(
    private val library: MediaLibraryIndex,
    private val store: DownloadJobDao,
    private val hasAccess: () -> Boolean,
    private val streamRemote: suspend (Long, suspend (MediaStreamBody) -> Unit) -> Unit,
    private val saver: PhoneMediaSaver,
    private val identities: MediaIdentityRegistry,
    private val scope: CoroutineScope,
    private val onDownloaded: () -> Unit,
    private val schedule: suspend () -> Unit = {},
) : OperationStatusSource {
    private val commands = Mutex()
    private val passes = Mutex()
    private var scheduledOnStartupOrSubmit = false
    private val rows = MutableStateFlow<List<DownloadJobEntity>>(emptyList())
    private val transfer = MutableStateFlow<ByteTransferProgress?>(null)

    @OptIn(FlowPreview::class)
    private val displayedTransfer =
        transfer.sample(100L).stateIn(scope, SharingStarted.Eagerly, null)

    /** Ids belonging to the current pass: stays intact until no active job remains. */
    private val pass =
        rows.runningFold(emptyList<DownloadJobEntity>() to emptySet<String>()) { (_, ids), jobs ->
            val active = jobs.filter { it.active }.mapTo(HashSet()) { it.id }
            jobs to if (active.isEmpty()) emptySet() else ids + active
        }

    val activity: StateFlow<DownloadActivity?> =
        combine(pass, displayedTransfer) { (jobs, passIds), progress ->
            downloadActivity(jobs, passIds, progress)
        }.stateIn(scope, SharingStarted.Eagerly, null)

    val result: StateFlow<DownloadResult?> =
        rows.map(::downloadResult).stateIn(scope, SharingStarted.Eagerly, null)

    override val operations: StateFlow<List<OperationStatusSnapshot>> =
        combine(activity, result, ::downloadOperationSnapshots)
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    init {
        scope.launch {
            commands.withLock {
                if (!scheduledOnStartupOrSubmit) {
                    val pending = store.jobs().filter { it.active }
                    if (pending.isNotEmpty()) {
                        try {
                            schedule()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            store.update(pending.map { it.copy(state = DownloadJobState.Failed) })
                        }
                    }
                }
            }
            store.observe().collect { rows.value = it }
        }
    }

    /**
     * Queues cloud-only items from [mediaIds] that are not already queued or downloading, and
     * schedules [DownloadWorker].
     */
    suspend fun submit(mediaIds: Collection<MediaId>): DownloadEnqueueResult =
        try {
            commands.withLock {
                if (!hasAccess()) return@withLock DownloadEnqueueResult.NothingToDownload
                val catalog = library.state.value
                val existingActive = store
                    .jobs()
                    .filter { it.active }
                    .mapTo(HashSet()) { it.mediaId }
                val jobs = mediaIds
                    .distinct()
                    .filterNot { it.value in existingActive }
                    .mapNotNull { catalog[it] }
                    .mapNotNull(::toDownloadJob)
                if (jobs.isEmpty()) return@withLock DownloadEnqueueResult.NothingToDownload
                // The worker takes the same lock before reading. Scheduling first leaves no
                // stranded rows on enqueue failure, and an empty pass is harmless if insert fails.
                schedule()
                store.insert(jobs)
                scheduledOnStartupOrSubmit = true
                DownloadEnqueueResult.Accepted(jobs.size)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            DownloadEnqueueResult.Rejected
        }

    /**
     * One serialized pass per scheduled worker. Later submissions append another worker.
     * Jobs stay queued until completion, including across cancellation and process death.
     */
    suspend fun drain(): Boolean =
        passes.withLock {
            val pending = commands.withLock { store.jobs().filter { it.active } }
            var retry = false
            for (job in pending) {
                currentCoroutineContext().ensureActive()
                val attempt = try {
                    downloadOne(job)
                } finally {
                    transfer.value = null
                }
                if (attempt != DownloadAttempt.Saved) currentCoroutineContext().ensureActive()
                val next = when {
                    attempt == DownloadAttempt.Saved -> job.copy(state = DownloadJobState.Done)

                    attempt == DownloadAttempt.RetryLater && job.failures + 1 < MAX_ATTEMPTS -> {
                        retry = true
                        job.copy(failures = job.failures + 1)
                    }

                    else -> job.copy(state = DownloadJobState.Failed)
                }
                withContext(NonCancellable) { store.update(next) }
                if (attempt == DownloadAttempt.Saved) onDownloaded()
            }
            retry
        }

    suspend fun unseenResult(): DownloadResult? = downloadResult(store.jobs())

    override fun consumeSucceeded() {
        if (result.value?.hasErrors == false) consumeAll()
    }

    override fun consumeAll() {
        scope.launch {
            commands.withLock {
                val unseen = store.jobs().filter { !it.active && !it.seen }
                if (unseen.isNotEmpty()) {
                    store.update(unseen.map { it.copy(seen = true) })
                }
                store.deleteSeenFinished()
            }
        }
    }

    private suspend fun downloadOne(job: DownloadJobEntity): DownloadAttempt {
        if (!hasAccess()) return DownloadAttempt.Failed
        val mediaId = MediaId(job.mediaId)
        if (library[mediaId]?.hasLocalCopy == true) return DownloadAttempt.Saved
        val displayName = DownloadDisplayName.sanitize(job.displayName)
        var saved = false
        try {
            streamRemote(job.fileId) { body ->
                val request = DownloadMediaRequest(
                    displayName = displayName,
                    mimeType = body.mimeType,
                    kind = resolveMediaKind(body.mimeType, displayName),
                    takenAtEpochSeconds = job.takenAtEpochSeconds,
                )
                try {
                    saver.save(request, onSaved = { uri ->
                        check(
                            identities.link(
                                existing = MediaSourceIdentity(
                                    MediaSourceKind.Memories,
                                    job.fileId.toString(),
                                ),
                                linked = MediaSourceIdentity(MediaSourceKind.Local, uri),
                            ),
                        ) { "Cannot link downloaded copy" }
                        saved = true
                    }) { sink ->
                        body.copyToPhone(sink) { progress, copied ->
                            transfer.value = ByteTransferProgress(
                                mediaId,
                                progress,
                                copied,
                                body.contentLengthBytes,
                            )
                        }
                        check(hasAccess()) { "Media access revoked" }
                    }
                } catch (_: IOException) {
                    // Local storage failures (including ENOSPC) need user action.
                    return@streamRemote
                }
            }
        } catch (cancelled: CancellationException) {
            if (!saved) throw cancelled
        } catch (http: MemoriesStreamHttpException) {
            if (http.code in 400..499 && http.code != 408 && http.code != 429) {
                return DownloadAttempt.Failed
            }
            return DownloadAttempt.RetryLater
        } catch (_: RemoteReadFailure) {
            return DownloadAttempt.RetryLater
        } catch (_: IOException) {
            if (!saved) return DownloadAttempt.RetryLater
        } catch (_: Exception) {
            return DownloadAttempt.Failed
        }
        return if (saved) DownloadAttempt.Saved else DownloadAttempt.Failed
    }

    private companion object {
        const val MAX_ATTEMPTS = 3
    }
}

private fun toDownloadJob(item: MediaItem): DownloadJobEntity? {
    if (item.hasLocalCopy) return null
    val fileId = item.remoteFileId ?: return null
    return DownloadJobEntity(
        id = UUID.randomUUID().toString(),
        mediaId = item.mediaId.value,
        fileId = fileId,
        displayName = DownloadDisplayName.sanitize(item.displayName).value,
        takenAtEpochSeconds = item.takenAtEpochSeconds,
    )
}

internal fun resolveMediaKind(
    mimeType: String?,
    displayName: DownloadDisplayName,
): DownloadMediaKind {
    val effectiveMime = mimeType?.takeIf(String::isNotBlank)
        ?: URLConnection.guessContentTypeFromName(displayName.value)
    return if (effectiveMime?.startsWith("video/", ignoreCase = true) == true) {
        DownloadMediaKind.Video
    } else {
        DownloadMediaKind.Image
    }
}
