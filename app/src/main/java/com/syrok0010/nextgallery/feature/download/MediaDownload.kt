package com.syrok0010.nextgallery.feature.download

import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.MediaSourceKind
import com.syrok0010.nextgallery.core.media.hasLocalCopy
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.operation.OperationMediaActivity
import com.syrok0010.nextgallery.core.operation.OperationStatusSnapshot
import com.syrok0010.nextgallery.core.operation.OperationStatusSource
import com.syrok0010.nextgallery.core.ui.UiText
import com.syrok0010.nextgallery.core.ui.uiText
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import java.io.InputStream
import java.io.OutputStream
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

internal sealed interface DownloadEnqueueResult {
    data class Accepted(val count: Int) : DownloadEnqueueResult

    data object NothingToDownload : DownloadEnqueueResult
}

internal data class DownloadProgress(
    val queued: List<MediaId>,
    val total: Int,
    val processed: Int,
    val activeProgress: Map<MediaId, Float?> = emptyMap(),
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
    val displayName: String,
    val mimeType: String?,
    val isVideo: Boolean,
    val takenAtEpochSeconds: Long?,
)

/**
 * Downloads cloud-only media copies into the device MediaStore in a session-scoped coroutine,
 * links each saved file to its cloud copy in [identities], and publishes live status for the
 * library header and tiles.
 */
internal class MediaDownloadRepository(
    private val library: MediaLibraryIndex,
    private val remote: RemoteMediaStream,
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
        val succeeded = permits.withPermit {
            try {
                val localUri = remote.stream(target.fileId) { body, contentLength, contentType ->
                    val request = DownloadMediaRequest(
                        displayName = target.displayName,
                        mimeType = target.mimeType ?: contentType,
                        isVideo = target.isVideo,
                        takenAtEpochSeconds = target.takenAtEpochSeconds,
                    )
                    saver.save(request) { output ->
                        copyWithProgress(body, output, contentLength) { fraction ->
                            updateFileProgress(target.mediaId, fraction)
                        }
                    }
                }
                identities.link(
                    existing = MediaSourceIdentity(
                        MediaSourceKind.Memories,
                        target.fileId.toString(),
                    ),
                    linked = MediaSourceIdentity(MediaSourceKind.Local, localUri),
                )
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }
        val singleResult = if (succeeded) {
            DownloadResult(downloaded = 1, failed = 0)
        } else {
            DownloadResult(downloaded = 0, failed = 1)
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
        if (succeeded) onDownloaded()
    }

    private fun updateFileProgress(mediaId: MediaId, fraction: Float?) {
        mutableState.update { current ->
            val running = current.running ?: return@update current
            if (mediaId !in running.mediaIds) return@update current
            if (running.activeProgress[mediaId] == fraction) return@update current
            current.copy(
                running = running.copy(
                    activeProgress = running.activeProgress + (mediaId to fraction),
                ),
            )
        }
    }

    private companion object {
        const val PARALLEL_DOWNLOADS = 2
        const val COPY_BUFFER_BYTES = 64 * 1024
        const val MIN_PROGRESS_STEP = 0.02f
    }

    private suspend fun copyWithProgress(
        input: InputStream,
        output: OutputStream,
        contentLength: Long,
        onProgress: (Float?) -> Unit,
    ) {
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        var copied = 0L
        var lastReported = -1f
        if (contentLength > 0L) {
            onProgress(0f)
            lastReported = 0f
        } else {
            onProgress(null)
        }
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
            copied += read
            if (contentLength > 0L) {
                val fraction = (copied.toFloat() / contentLength.toFloat()).coerceIn(0f, 1f)
                if (fraction >= 1f || fraction - lastReported >= MIN_PROGRESS_STEP) {
                    onProgress(fraction)
                    lastReported = fraction
                }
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
        displayName = item.displayName,
        mimeType = item.mimeType,
        isVideo = item.isVideo,
        takenAtEpochSeconds = item.takenAtEpochSeconds,
    )
}

private fun downloadOperationSnapshots(state: DownloadState): List<OperationStatusSnapshot> =
    buildList {
        state.running?.let { running ->
            val activeSum = running.activeProgress.values.sumOf { (it ?: 0f).toDouble() }.toFloat()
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
                        OperationMediaActivity(id, running.activeProgress[id])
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
        if (result.downloaded > 0) add(uiText(R.string.download_done_saved, result.downloaded))
        if (result.failed > 0) add(uiText(R.string.download_done_failed, result.failed))
    }
