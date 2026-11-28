package com.syrok0010.nextgallery.feature.download

import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.MediaSourceKind
import com.syrok0010.nextgallery.core.media.hasLocalCopy
import com.syrok0010.nextgallery.core.network.memories.MediaStreamBody
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.operation.OperationMediaActivity
import com.syrok0010.nextgallery.core.operation.OperationStatusSnapshot
import com.syrok0010.nextgallery.core.operation.OperationStatusSource
import com.syrok0010.nextgallery.core.ui.UiText
import com.syrok0010.nextgallery.core.ui.uiText
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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

internal data class DownloadProgress(
    val queued: List<MediaId>,
    val total: Int,
    val processed: Int,
    val activeProgress: Map<MediaId, DownloadItemProgress> = emptyMap(),
) {
    val mediaIds: Set<MediaId> get() = queued.toSet()
}

internal data class DownloadResult(val downloaded: Int, val failed: Int) {
    val hasErrors: Boolean get() = failed > 0

    operator fun plus(other: DownloadResult) =
        DownloadResult(
            downloaded = downloaded + other.downloaded,
            failed = failed + other.failed,
        )
}

internal data class DownloadState(
    val running: DownloadProgress? = null,
    val unseen: DownloadResult? = null,
)

private data class DownloadTarget(
    val mediaId: MediaId,
    val fileId: Long,
    val displayName: DownloadDisplayName,
    val mimeType: String?,
    val kind: DownloadMediaKind,
    val takenAtEpochSeconds: Long?,
)

private sealed interface DownloadOutcome {
    data object Saved : DownloadOutcome

    data object Failed : DownloadOutcome
}

/**
 * Downloads cloud-only media copies into the device MediaStore in a session-scoped coroutine,
 * links each saved file to its cloud copy in [identities], and publishes live status for the
 * library header and tiles.
 */
internal class MediaDownloadRepository(
    private val library: MediaLibraryIndex,
    private val streamRemote: suspend (Long, suspend (MediaStreamBody) -> String) -> String,
    private val saver: PhoneMediaSaver,
    private val identities: MediaIdentityRegistry,
    private val scope: CoroutineScope,
    private val onDownloaded: () -> Unit,
) : OperationStatusSource {
    private val mutableState = MutableStateFlow(DownloadState())
    val state: StateFlow<DownloadState> = mutableState.asStateFlow()
    override val operations: StateFlow<List<OperationStatusSnapshot>> = state
        .map(::downloadOperationSnapshots)
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val operationParent = SupervisorJob(scope.coroutineContext[Job])
    private val permits = Semaphore(PARALLEL_DOWNLOADS)

    /**
     * Queues cloud-only items from [mediaIds] that are not already downloading. Items that already
     * have a local copy or have no cloud copy are skipped.
     */
    fun submit(mediaIds: Collection<MediaId>): DownloadEnqueueResult {
        val catalog = library.state.value
        val candidates = mediaIds
            .distinct()
            .mapNotNull { catalog[it] }
            .mapNotNull(::toDownloadTarget)
        if (candidates.isEmpty()) return DownloadEnqueueResult.NothingToDownload

        var accepted = emptyList<DownloadTarget>()
        mutableState.update { current ->
            val inFlight = current.running?.mediaIds.orEmpty()
            val fresh = candidates.filterNot { it.mediaId in inFlight }
            accepted = fresh
            if (fresh.isEmpty()) {
                current
            } else {
                val running = current.running
                current.copy(
                    running = DownloadProgress(
                        queued = running?.queued.orEmpty() + fresh.map { it.mediaId },
                        total = (running?.total ?: 0) + fresh.size,
                        processed = running?.processed ?: 0,
                        activeProgress = running?.activeProgress.orEmpty(),
                    ),
                )
            }
        }
        if (accepted.isEmpty()) return DownloadEnqueueResult.NothingToDownload

        accepted.forEach { target ->
            scope.launch(operationParent) {
                downloadOne(target)
            }
        }
        return DownloadEnqueueResult.Accepted(accepted.size)
    }

    override fun consumeSucceeded() {
        mutableState.update { state ->
            if (state.unseen?.hasErrors == false) state.copy(unseen = null) else state
        }
    }

    override fun consumeAll() {
        mutableState.update { it.copy(unseen = null) }
    }

    private suspend fun downloadOne(target: DownloadTarget) {
        val outcome = permits.withPermit {
            try {
                val localUri = streamRemote(target.fileId) { body ->
                    val request = DownloadMediaRequest(
                        displayName = target.displayName,
                        mimeType = target.mimeType ?: body.mimeType,
                        kind = target.kind,
                        takenAtEpochSeconds = target.takenAtEpochSeconds,
                    )
                    val context = currentCoroutineContext()
                    saver.save(request) { sink ->
                        val progressSink = ProgressSink(
                            delegate = sink,
                            context = context,
                            contentLengthBytes = body.contentLengthBytes,
                            onProgress = { progress ->
                                updateFileProgress(target.mediaId, progress)
                            },
                        )
                        body.source.readAll(progressSink)
                    }
                }
                identities.link(
                    existing = MediaSourceIdentity(
                        MediaSourceKind.Memories,
                        target.fileId.toString(),
                    ),
                    linked = MediaSourceIdentity(MediaSourceKind.Local, localUri),
                )
                DownloadOutcome.Saved
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                DownloadOutcome.Failed
            }
        }
        val singleResult = when (outcome) {
            DownloadOutcome.Saved -> DownloadResult(downloaded = 1, failed = 0)
            DownloadOutcome.Failed -> DownloadResult(downloaded = 0, failed = 1)
        }
        mutableState.update { current ->
            val running = current.running
            val remaining = running?.queued.orEmpty().filterNot { it == target.mediaId }
            val nextRunning = running
                ?.copy(
                    queued = remaining,
                    processed = running.processed + 1,
                    activeProgress = running.activeProgress - target.mediaId,
                )?.takeIf { it.queued.isNotEmpty() }
            current.copy(
                running = nextRunning,
                unseen = current.unseen?.plus(singleResult) ?: singleResult,
            )
        }
        if (outcome == DownloadOutcome.Saved) onDownloaded()
    }

    private fun updateFileProgress(mediaId: MediaId, progress: DownloadItemProgress) {
        mutableState.update { current ->
            val running = current.running ?: return@update current
            if (mediaId !in running.mediaIds) return@update current
            if (running.activeProgress[mediaId] == progress) return@update current
            current.copy(
                running = running.copy(
                    activeProgress = running.activeProgress + (mediaId to progress),
                ),
            )
        }
    }

    private companion object {
        const val PARALLEL_DOWNLOADS = 2
        const val MIN_PROGRESS_STEP = 0.02f
    }

    private class ProgressSink(
        delegate: Sink,
        private val context: CoroutineContext,
        private val contentLengthBytes: Long?,
        private val onProgress: (DownloadItemProgress) -> Unit,
    ) : ForwardingSink(delegate) {
        private var copiedBytes = 0L
        private var lastReportedFraction = -1f

        init {
            if (contentLengthBytes != null) {
                onProgress(DownloadItemProgress.Fraction(0f))
                lastReportedFraction = 0f
            } else {
                onProgress(DownloadItemProgress.Indeterminate)
            }
        }

        override fun write(source: Buffer, byteCount: Long) {
            context.ensureActive()
            super.write(source, byteCount)
            copiedBytes += byteCount
            val total = contentLengthBytes ?: return
            val fraction = (copiedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
            if (fraction >= 1f || fraction - lastReportedFraction >= MIN_PROGRESS_STEP) {
                onProgress(DownloadItemProgress.Fraction(fraction))
                lastReportedFraction = fraction
            }
        }
    }
}

private fun toDownloadTarget(item: MediaItem): DownloadTarget? {
    if (item.hasLocalCopy) return null
    val fileId = item.remoteFileId ?: return null
    return DownloadTarget(
        mediaId = item.mediaId,
        fileId = fileId,
        displayName = DownloadDisplayName.sanitize(item.displayName),
        mimeType = item.mimeType,
        kind = if (item.isVideo) DownloadMediaKind.Video else DownloadMediaKind.Image,
        takenAtEpochSeconds = item.takenAtEpochSeconds,
    )
}

private fun downloadOperationSnapshots(state: DownloadState): List<OperationStatusSnapshot> =
    buildList {
        state.running?.let { running ->
            val activeSum = running.activeProgress.values
                .filterIsInstance<DownloadItemProgress.Fraction>()
                .sumOf { it.value.toDouble() }
                .toFloat()
            val overallProgress = if (running.total > 0) {
                ((running.processed + activeSum) / running.total).coerceIn(0f, 1f)
            } else {
                null
            }
            add(
                OperationStatusSnapshot(
                    kind = OperationKind.Download,
                    title = uiText(R.string.download_progress, running.processed, running.total),
                    running = true,
                    progress = overallProgress,
                    media = running.queued.map { id ->
                        val itemProgress =
                            (running.activeProgress[id] as? DownloadItemProgress.Fraction)?.value
                        OperationMediaActivity(id, itemProgress)
                    },
                ),
            )
        }
        state.unseen?.let { result ->
            val details = mediaDownloadDetails(result)
            if (result.downloaded > 0 || result.failed > 0) {
                add(
                    OperationStatusSnapshot(
                        kind = OperationKind.Download,
                        title = if (result.hasErrors) {
                            uiText(R.string.download_done_with_errors)
                        } else {
                            uiText(R.string.download_done, result.downloaded)
                        },
                        details = if (result.hasErrors) details else emptyList(),
                        failed = result.hasErrors,
                    ),
                )
            }
        }
    }

internal fun mediaDownloadDetails(result: DownloadResult): List<UiText> =
    buildList {
        if (result.downloaded > 0) add(uiText(R.string.download_done, result.downloaded))
        if (result.failed > 0) add(uiText(R.string.download_done_failed, result.failed))
    }
