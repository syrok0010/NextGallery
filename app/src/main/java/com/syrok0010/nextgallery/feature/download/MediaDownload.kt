package com.syrok0010.nextgallery.feature.download

import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.TransferProgress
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.asStateFlow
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



internal interface MediaDownloadSource {
    val entries: StateFlow<List<DownloadJobEntity>>
    val activity: StateFlow<DownloadActivity?>
    fun cancel(id: String): Job
    fun cancelAll(): Job
    fun retry(id: String): Job
    fun clearFinished(): Job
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
    private val streamRemote: suspend (Long, suspend (MediaStreamBody) -> Unit) -> Unit,
    private val saver: PhoneMediaSaver,
    private val identities: MediaIdentityRegistry,
    private val scope: CoroutineScope,
    private val onDownloaded: () -> Unit,
    private val schedule: suspend () -> Unit = {},
) : MediaDownloadSource, OperationStatusSource {
    private val commands = Mutex()
    private val passes = Mutex()
    private var scheduledOnStartupOrSubmit = false
    private val rows = MutableStateFlow<List<DownloadJobEntity>>(emptyList())
    override val entries = rows.asStateFlow()
    private var running: Pair<String, Job>? = null
    private val transfer = MutableStateFlow<TransferProgress?>(null)

    @OptIn(FlowPreview::class)
    private val displayedTransfer =
        transfer.sample(100L).stateIn(scope, SharingStarted.Eagerly, null)

    /** Ids belonging to the current pass: stays intact until no active job remains. */
    private val pass =
        rows.runningFold(emptyList<DownloadJobEntity>() to emptySet<String>()) { (_, ids), jobs ->
            val active = jobs.filter { it.active }.mapTo(HashSet()) { it.id }
            jobs to if (active.isEmpty()) emptySet() else ids + active
        }

    override val activity: StateFlow<DownloadActivity?> =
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
                if (runJob(job)) retry = true
            }
            retry
        }

    private suspend fun runJob(job: DownloadJobEntity): Boolean = coroutineScope {
        val work = async(start = CoroutineStart.LAZY) { downloadOne(job) }
        commands.withLock {
            if (store.job(job.id)?.active != true) {
                work.cancel()
                return@coroutineScope false
            }
            running = job.id to work
            transfer.value = TransferProgress(
                job.mediaId, 0L, null,
            )
        }
        try {
            val problem = work.await()
            commands.withLock {
                if (store.job(job.id)?.active != true) return@withLock false
                val retry = problem == DownloadProblem.Network && job.failures + 1 < MAX_ATTEMPTS
                val next = when {
                    problem == null -> job.copy(state = DownloadJobState.Done)
                    retry -> job.copy(failures = job.failures + 1)
                    else -> job.copy(state = DownloadJobState.Failed, problem = problem)
                }
                store.update(next)
                retry
            }
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            false
        } finally {
            withContext(NonCancellable) {
                commands.withLock {
                    running = null
                    transfer.value = null
                }
            }
        }
    }

    override fun cancel(id: String) = cancelMatching { it.id == id }

    override fun cancelAll() = cancelMatching { true }

    private fun cancelMatching(matches: (DownloadJobEntity) -> Boolean) = scope.launch {
        commands.withLock {
            val targets = store.jobs().filter {
                matches(it) && (it.active || it.state == DownloadJobState.Failed)
            }
            if (targets.isEmpty()) return@withLock
            store.update(targets.map {
                it.copy(state = DownloadJobState.Cancelled, problem = null, seen = true)
            })
            running?.let { (key, work) -> if (targets.any { it.id == key }) work.cancel() }
        }
    }

    override fun retry(id: String) = scope.launch {
        commands.withLock {
            val failed = store.job(id)?.takeIf { it.state == DownloadJobState.Failed } ?: return@withLock
            if (!hasAccess()) {
                store.update(failed.copy(problem = DownloadProblem.Access))
                return@withLock
            }
            if (store.jobs().any { it.active && it.mediaId == failed.mediaId }) return@withLock
            try {
                schedule()
                store.update(failed.copy(state = DownloadJobState.Queued, failures = 0, problem = null, seen = false))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                store.update(failed.copy(problem = DownloadProblem.Other, seen = false))
            }
        }
    }

    override fun clearFinished() = scope.launch { commands.withLock { store.clearFinished() } }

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
            }
        }
    }

    private suspend fun downloadOne(job: DownloadJobEntity): DownloadProblem? {
        if (!hasAccess()) return DownloadProblem.Access
        val mediaId = MediaId(job.mediaId)
        if (library[mediaId]?.hasLocalCopy == true) return null
        val displayName = DownloadDisplayName.sanitize(job.displayName)
        var saved = false
        var linking = false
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
                        // Cancellation and publication share the lock. A rejected publication
                        // makes PhoneMediaSaver remove the new MediaStore row.
                        commands.withLock {
                            check(store.job(job.id)?.active == true)
                            check(hasAccess())
                            linking = true
                            check(identities.link(
                                existing = MediaSourceIdentity(MediaSourceKind.Memories, job.fileId.toString()),
                                linked = MediaSourceIdentity(MediaSourceKind.Local, uri),
                            )) { "Cannot link downloaded copy" }
                            store.update(job.copy(state = DownloadJobState.Done))
                            saved = true
                        }
                        onDownloaded()
                    }) { sink ->
                        body.copyToPhone(sink) { copied, total ->
                            transfer.value = TransferProgress(mediaId.value, copied, total)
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
                return DownloadProblem.Remote
            }
            return DownloadProblem.Network
        } catch (_: RemoteReadFailure) {
            return DownloadProblem.Network
        } catch (_: IOException) {
            if (!saved) return DownloadProblem.Network
        } catch (_: Exception) {
            return when {
                !hasAccess() -> DownloadProblem.Access
                linking -> DownloadProblem.Link
                else -> DownloadProblem.Other
            }
        }
        return if (saved) null else DownloadProblem.Storage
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
