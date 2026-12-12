package com.syrok0010.nextgallery.feature.download

import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.MediaSourceKind
import com.syrok0010.nextgallery.core.media.hasLocalCopy
import com.syrok0010.nextgallery.core.network.memories.MediaStreamBody
import com.syrok0010.nextgallery.core.network.memories.MemoriesStreamHttpException
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.operation.OperationMediaActivity
import com.syrok0010.nextgallery.core.operation.OperationStatusSnapshot
import com.syrok0010.nextgallery.core.operation.OperationStatusSource
import com.syrok0010.nextgallery.core.ui.UiText
import com.syrok0010.nextgallery.core.ui.uiText
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import java.io.IOException
import java.net.URLConnection
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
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
import okio.Buffer
import okio.ForwardingSink
import okio.Sink

internal sealed interface DownloadEnqueueResult {
    data class Accepted(val count: Int) : DownloadEnqueueResult

    data object NothingToDownload : DownloadEnqueueResult
}

internal sealed interface DownloadItemProgress {
    data object Indeterminate : DownloadItemProgress

    @JvmInline
    value class Fraction(val value: Float) : DownloadItemProgress {
        init {
            require(value in 0f..1f) { "Progress must be in 0..1, got $value" }
        }
    }
}

internal data class DownloadActivity(
    val processed: Int,
    val total: Int,
    val activeMediaIds: List<MediaId>,
    val currentMediaId: MediaId?,
    val currentProgress: DownloadItemProgress?,
    val copiedBytes: Long?,
    val totalBytes: Long?,
) {
    val overallProgress: Float?
        get() = if (total > 0) {
            val activeFraction = (currentProgress as? DownloadItemProgress.Fraction)?.value ?: 0f
            ((processed + activeFraction) / total).coerceIn(0f, 1f)
        } else {
            null
        }

    val percent: Int?
        get() = overallProgress?.let { (it * 100f).toInt().coerceIn(0, 100) }
}

internal data class DownloadResult(val downloaded: Int, val failed: Int) {
    val hasErrors: Boolean get() = failed > 0
}

private data class ByteTransferProgress(
    val mediaId: MediaId,
    val progress: DownloadItemProgress,
    val copiedBytes: Long,
    val totalBytes: Long?,
)

private sealed interface DownloadAttempt {
    data object Saved : DownloadAttempt

    data object RetryLater : DownloadAttempt

    data object Failed : DownloadAttempt
}

/**
 * Persistent queue of remote-to-phone downloads. Room keeps every job across process death;
 * [DownloadWorker] drains the queue in the background with a foreground notification, while the
 * library header pill, tile indicators, and notification all project the same queue state.
 */
internal class MediaDownloadRepository(
    private val library: MediaLibraryIndex,
    private val store: DownloadJobDao,
    private val hasAccess: () -> Boolean,
    private val streamRemote: suspend (Long, suspend (MediaStreamBody) -> String) -> String,
    private val saver: PhoneMediaSaver,
    private val identities: MediaIdentityRegistry,
    private val scope: CoroutineScope,
    private val onDownloaded: () -> Unit,
    private val processId: String = UUID.randomUUID().toString(),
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
                // Claims of an earlier process died with it; reset them so the worker resumes.
                val stale = store.jobs().filter {
                    it.state == DownloadJobState.Downloading && it.claim != processId
                }
                if (stale.isNotEmpty()) {
                    store.update(
                        stale.map { it.copy(state = DownloadJobState.Queued, claim = null) },
                    )
                }
                if (!scheduledOnStartupOrSubmit &&
                    store.jobs().any { it.state == DownloadJobState.Queued }
                ) {
                    scheduledOnStartupOrSubmit = true
                    schedule()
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
            store.insert(jobs)
            scheduledOnStartupOrSubmit = true
            schedule()
            DownloadEnqueueResult.Accepted(jobs.size)
        }

    /**
     * Drains all currently queued jobs one by one. Returns true when at least one job failed
     * temporarily and should be retried by WorkManager with backoff.
     */
    suspend fun drain(): Boolean =
        passes.withLock {
            var retry = false
            val attempted = HashSet<String>()
            while (true) {
                val job = claimNext(attempted) ?: break
                attempted += job.id
                val attempt = try {
                    downloadOne(job)
                } catch (cancelled: CancellationException) {
                    releaseClaim(job)
                    throw cancelled
                } finally {
                    transfer.value = null
                }
                when (attempt) {
                    DownloadAttempt.Saved -> {
                        finishJob(job, DownloadJobState.Done)
                        onDownloaded()
                    }

                    DownloadAttempt.Failed -> {
                        finishJob(job, DownloadJobState.Failed)
                    }

                    DownloadAttempt.RetryLater -> {
                        releaseClaim(job)
                        retry = true
                    }
                }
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

    private suspend fun claimNext(attempted: Set<String>): DownloadJobEntity? =
        commands.withLock {
            val next = store.jobs().firstOrNull {
                it.state == DownloadJobState.Queued && it.id !in attempted
            } ?: return@withLock null
            val claimed = next.copy(state = DownloadJobState.Downloading, claim = processId)
            store.update(claimed)
            claimed
        }

    private suspend fun releaseClaim(job: DownloadJobEntity) =
        commands.withLock {
            store.update(job.copy(state = DownloadJobState.Queued, claim = null))
        }

    private suspend fun finishJob(job: DownloadJobEntity, state: DownloadJobState) =
        commands.withLock {
            store.update(job.copy(state = state, claim = null, seen = false))
        }

    private suspend fun downloadOne(job: DownloadJobEntity): DownloadAttempt {
        if (!hasAccess()) return DownloadAttempt.Failed
        val mediaId = MediaId(job.mediaId)
        val displayName = DownloadDisplayName.sanitize(job.displayName)
        return try {
            val localUri = streamRemote(job.fileId) { body ->
                val request = DownloadMediaRequest(
                    displayName = displayName,
                    mimeType = body.mimeType,
                    kind = resolveMediaKind(body.mimeType, displayName),
                    takenAtEpochSeconds = job.takenAtEpochSeconds,
                )
                val context = currentCoroutineContext()
                saver.save(request) { sink ->
                    val progressSink = ProgressSink(
                        delegate = sink,
                        context = context,
                        contentLengthBytes = body.contentLengthBytes,
                        onProgress = { progress, copied ->
                            transfer.value = ByteTransferProgress(
                                mediaId = mediaId,
                                progress = progress,
                                copiedBytes = copied,
                                totalBytes = body.contentLengthBytes,
                            )
                        },
                    )
                    body.source.readAll(progressSink)
                }
            }
            identities.link(
                existing = MediaSourceIdentity(MediaSourceKind.Memories, job.fileId.toString()),
                linked = MediaSourceIdentity(MediaSourceKind.Local, localUri),
            )
            DownloadAttempt.Saved
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (http: MemoriesStreamHttpException) {
            if (http.code in 400..499 && http.code != 408 && http.code != 429) {
                DownloadAttempt.Failed
            } else {
                DownloadAttempt.RetryLater
            }
        } catch (_: IOException) {
            DownloadAttempt.RetryLater
        } catch (_: Exception) {
            DownloadAttempt.Failed
        }
    }

    private companion object {
        const val MIN_PROGRESS_STEP = 0.02f
    }

    private class ProgressSink(
        delegate: Sink,
        private val context: CoroutineContext,
        private val contentLengthBytes: Long?,
        private val onProgress: (DownloadItemProgress, Long) -> Unit,
    ) : ForwardingSink(delegate) {
        private var copiedBytes = 0L
        private var lastReportedFraction = -1f

        init {
            if (contentLengthBytes != null) {
                onProgress(DownloadItemProgress.Fraction(0f), 0L)
                lastReportedFraction = 0f
            } else {
                onProgress(DownloadItemProgress.Indeterminate, 0L)
            }
        }

        override fun write(source: Buffer, byteCount: Long) {
            context.ensureActive()
            super.write(source, byteCount)
            copiedBytes += byteCount
            val total = contentLengthBytes ?: run {
                onProgress(DownloadItemProgress.Indeterminate, copiedBytes)
                return
            }
            val fraction = (copiedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
            if (fraction >= 1f || fraction - lastReportedFraction >= MIN_PROGRESS_STEP) {
                onProgress(DownloadItemProgress.Fraction(fraction), copiedBytes)
                lastReportedFraction = fraction
            }
        }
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

private fun downloadActivity(
    jobs: List<DownloadJobEntity>,
    passIds: Set<String>,
    transfer: ByteTransferProgress?,
): DownloadActivity? {
    val active = jobs.filter { it.active }
    if (active.isEmpty()) return null
    val inPass = jobs.filter { it.id in passIds || it.active }
    val processed = inPass.count { !it.active }
    val downloading = active.firstOrNull { it.state == DownloadJobState.Downloading }
    val currentMediaId = downloading?.let { MediaId(it.mediaId) }
    val matchingTransfer = transfer?.takeIf { it.mediaId == currentMediaId }
    return DownloadActivity(
        processed = processed,
        total = inPass.size,
        activeMediaIds = active.map { MediaId(it.mediaId) },
        currentMediaId = currentMediaId,
        currentProgress = matchingTransfer?.progress,
        copiedBytes = matchingTransfer?.copiedBytes,
        totalBytes = matchingTransfer?.totalBytes,
    )
}

private fun downloadResult(jobs: List<DownloadJobEntity>): DownloadResult? {
    val unseen = jobs.filter { !it.active && !it.seen }
    if (unseen.isEmpty()) return null
    val downloaded = unseen.count { it.state == DownloadJobState.Done }
    val failed = unseen.count { it.state == DownloadJobState.Failed }
    return DownloadResult(downloaded, failed).takeIf { it.downloaded > 0 || it.failed > 0 }
}

private fun downloadOperationSnapshots(
    activity: DownloadActivity?,
    result: DownloadResult?,
): List<OperationStatusSnapshot> =
    buildList {
        activity?.let { running ->
            add(
                OperationStatusSnapshot(
                    kind = OperationKind.Download,
                    title = uiText(R.string.download_progress, running.processed, running.total),
                    running = true,
                    progress = running.overallProgress,
                    media = running.activeMediaIds.map { id ->
                        val itemProgress = if (id == running.currentMediaId) {
                            (running.currentProgress as? DownloadItemProgress.Fraction)?.value
                        } else {
                            null
                        }
                        OperationMediaActivity(id, itemProgress)
                    },
                ),
            )
        }
        result?.let { done ->
            add(
                OperationStatusSnapshot(
                    kind = OperationKind.Download,
                    title = if (done.hasErrors) {
                        uiText(R.string.download_done_with_errors)
                    } else {
                        uiText(R.string.download_done, done.downloaded)
                    },
                    details = if (done.hasErrors) mediaDownloadDetails(done) else emptyList(),
                    failed = done.hasErrors,
                ),
            )
        }
    }

internal fun mediaDownloadDetails(result: DownloadResult): List<UiText> =
    buildList {
        if (result.downloaded > 0) add(uiText(R.string.download_done, result.downloaded))
        if (result.failed > 0) add(uiText(R.string.download_done_failed, result.failed))
    }
