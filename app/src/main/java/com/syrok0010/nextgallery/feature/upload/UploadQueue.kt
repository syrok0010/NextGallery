package com.syrok0010.nextgallery.feature.upload

import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.TransferProgress
import com.syrok0010.nextgallery.core.network.dav.DavFilePath
import com.syrok0010.nextgallery.core.operation.OperationStatusSource
import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.core.transfer.EnqueueResult
import com.syrok0010.nextgallery.core.transfer.TransferActivity
import com.syrok0010.nextgallery.core.transfer.TransferPassResult
import com.syrok0010.nextgallery.core.transfer.sampleTransferProgress
import com.syrok0010.nextgallery.core.transfer.trackTransferPass
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Manual uploads. Room keeps every job, so a queue survives the process; the screen, the status
 * pill and the notification all show projections of the journal. [UploadWorker] runs the jobs
 * through [drain]. Accepted jobs call [schedule], while manual starts use [scheduleManual] on
 * API 34+ so a visible user action can run as a user-initiated data transfer job.
 */
internal class UploadQueue(
    private val credentials: AccountCredentials,
    private val library: MediaLibraryIndex,
    private val scope: CoroutineScope,
    private val journal: UploadJournal,
    private val snapshot: (UploadSelection) -> SourceStamp,
    private val followUps: UploadFollowUps,
    private val refreshLibrary: () -> Unit,
    private val processId: String = UUID.randomUUID().toString(),
    private val schedule: suspend () -> Unit = {},
    private val scheduleManual: suspend () -> Unit = schedule,
    /** Starts a manual executor at once, even when a worker waits out its backoff. */
    private val restart: suspend () -> Unit = scheduleManual,
) : OperationStatusSource {
    private val commands = Mutex()

    /** WorkManager does not wait for a stopped worker's cleanup before it starts the next one. */
    private val passes = Mutex()
    private val rows = MutableStateFlow<List<UploadJob>>(emptyList())

    /**
     * Bytes of the file on the wire. It outlives its transfer: the screens read it only while the
     * journal still shows the file running, and the journal reports the outcome a moment after
     * the transfer ends. Cleared then, it would leave the running file without progress meanwhile.
     */
    private val progress = MutableStateFlow<TransferProgress?>(null)
    private val running = ConcurrentHashMap<String, Job>()

    /** Set when a pass left a job for another attempt, until the next pass starts. */
    private val backoff = MutableStateFlow(false)

    private val displayedProgress = progress.sampleTransferProgress(scope)

    val entries: StateFlow<List<UploadEntry>> =
        combine(rows, displayedProgress, ::uploadEntries)
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val pass = rows.trackTransferPass(id = { it.id }, active = { it.active })

    val activity: StateFlow<TransferActivity?> =
        combine(pass, displayedProgress) { (jobs, ids), progress ->
            uploadActivity(jobs, ids, progress)
        }.stateIn(scope, SharingStarted.Eagerly, null)

    /** Files wait out the worker's backoff, and nothing runs: [retryNow] can start them. */
    val paused: StateFlow<Boolean> =
        combine(rows, backoff) { jobs, backoff -> backoff && jobs.any { it.waiting } }
            .stateIn(scope, SharingStarted.Eagerly, false)
    val result: StateFlow<UploadResult?> =
        rows.map(::uploadResult).stateIn(scope, SharingStarted.Eagerly, null)
    override val operations =
        combine(activity, result, ::uploadOperationSnapshots)
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    init {
        scope.launch {
            // Claims of an earlier process died with it.
            journal.release { it != processId }
            if (journal.jobs().any { it.waiting }) scheduleWorker()
            journal.observe().collect { rows.value = it }
        }
    }

    /** Queues the phone-only objects among [mediaIds]; [album] gets them once they are uploaded. */
    suspend fun submit(mediaIds: Collection<MediaId>, album: UploadAlbum? = null): EnqueueResult =
        commands.withLock {
            val index = library.current.byId
            val files = mediaIds.distinct().mapNotNull { id -> index[id]?.let(::uploadSelection) }
            if (files.isEmpty()) return@withLock EnqueueResult.NothingToTransfer
            // A file that cannot be read now is still queued and then needs attention.
            val stamped = withContext(Dispatchers.IO) { files.map { it.copy(stamp = stamp(it)) } }
            journal.enqueue(stamped, album).also {
                if (it is EnqueueResult.Accepted) scheduleManualWork()
            }
        }

    fun cancelAll() =
        command {
            journal.cancel()
            running.values.forEach(Job::cancel)
        }

    fun cancel(id: String) =
        command {
            // The journal decides first, so a response arriving meanwhile cannot be accepted.
            journal.cancel(setOf(id))
            running[id]?.cancel()
        }

    /** Stops claims synchronously before cancelling their coroutines, fencing late network results. */
    suspend fun stopByUser() {
        journal.stop(processId)
        running.values.forEach(Job::cancel)
    }

    /** A receipt prevents another PUT when retrying a failed follow-up. */
    fun retry(id: String) =
        command {
            journal.retry(setOf(id))
            scheduleManualWork()
        }

    /** The user knows the server is reachable again and does not want to wait out the backoff. */
    fun retryNow() =
        command {
            // The UI can still show the pause after another tap has claimed this retry.
            if (!paused.value || !backoff.compareAndSet(true, false)) return@command
            try {
                restart()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The backoff still runs; the user can tap again.
                backoff.value = true
            }
        }

    fun clearFinished() = command { journal.clearFinished() }

    fun consumeResult() = command { journal.seen() }

    override fun consumeSucceeded() {
        if (result.value?.failed == false) consumeResult()
    }

    override fun consumeAll() = consumeResult()

    /** Runs [clearSession] unless some upload work is unfinished; null once it ran. */
    suspend fun logout(clearSession: () -> Unit): LogoutRefusal? =
        commands.withLock {
            try {
                if (journal.hasUnfinished()) return@withLock LogoutRefusal.UnfinishedWork
                clearSession()
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                LogoutRefusal.Failed
            }
        }

    /**
     * Runs jobs one by one until none is waiting. [put] transfers the bytes and reports sent and total bytes;
     * it returns null when every free name holds a different file. Returns true when a job failed
     * temporarily and waits for another attempt. A server supplied retry delay is returned for
     * the scheduler, while a null delay keeps WorkManager's exponential backoff.
     */
    suspend fun drain(
        put: suspend (AccountCredentials, UploadJob, (Long, Long) -> Unit) -> UploadedFile?,
    ): Boolean = drainResult(put).retry

    suspend fun drainResult(
        put: suspend (AccountCredentials, UploadJob, (Long, Long) -> Unit) -> UploadedFile?,
    ): TransferPassResult =
        passes.withLock {
            val account = credentials
            var reachedServer = false
            var retryAfterMillis: Long? = null
            val deferred = HashSet<String>()
            // A pass that does not end normally makes the worker retry with backoff as well.
            var retry = true
            backoff.value = false
            try {
                // Passes never overlap, so every claim left now is stale: a dead process, or an
                // earlier pass here that could not release its own.
                journal.release { true }
                while (true) {
                    val claim = journal.claimNext(processId, deferred) ?: break
                    reachedServer = runJob(account, claim, deferred, put) { delay ->
                        if (delay != null) {
                            retryAfterMillis = maxOf(retryAfterMillis ?: 0L, delay)
                        }
                    } ||
                        reachedServer
                }
                deferred.isNotEmpty().also { retry = it }
            } finally {
                backoff.value = retry
                withContext(NonCancellable) {
                    journal.release { it == processId }
                }
                if (reachedServer) refreshLibrary()
            }
            TransferPassResult(retry, retryAfterMillis)
        }

    /** Read from the journal, so it already counts the job [drain] finished last. */
    suspend fun unseenResult(): UploadResult? = uploadResult(journal.jobs().filterNot { it.hidden })

    /** The original name the job keeps across restarts, pinned on its first attempt. */
    suspend fun pin(claim: UploadJob, path: DavFilePath): DavFilePath =
        journal.pin(claim, path.segments)?.destination?.let { DavFilePath(path.user, it) }
            ?: throw IOException("Upload no longer claimed")

    /** True when the file reached the server. A job cancelled by the user ends quietly. */
    private suspend fun runJob(
        account: AccountCredentials,
        claim: UploadJob,
        deferred: MutableSet<String>,
        put: suspend (AccountCredentials, UploadJob, (Long, Long) -> Unit) -> UploadedFile?,
        onRetryAfter: (Long?) -> Unit,
    ): Boolean =
        coroutineScope {
            // A file that runs again starts without the percent of its earlier attempt.
            progress.value = TransferProgress(claim.id, 0L, -1L)
            val work = async {
                execute(account, claim, put) { delay ->
                    deferred += claim.id
                    onRetryAfter(delay)
                }
            }
            running[claim.id] = work
            try {
                work.await()
            } catch (cancelled: CancellationException) {
                ensureActive()
                false
            } finally {
                running.remove(claim.id)
            }
        }

    /** [defer] is called when the job gave up on a temporary failure. */
    private suspend fun execute(
        account: AccountCredentials,
        start: UploadJob,
        put: suspend (AccountCredentials, UploadJob, (Long, Long) -> Unit) -> UploadedFile?,
        defer: (Long?) -> Unit,
    ): Boolean {
        var claim = start
        var acceptedNow = false
        if (claim.receipt == null) {
            claim = transfer(account, claim, put, defer) ?: return false
            acceptedNow = true
        }
        val receipt = checkNotNull(claim.receipt)
        val file =
            UploadedFile(
                claim.selection,
                DavFilePath(account.userId, receipt.path),
                receipt.created,
                receipt.fileId,
            )
        for (step in FollowUp.entries) {
            if (claim.steps[step] != StepState.Pending) continue
            val state = attempt { followUps[step].run(account, claim, file, !acceptedNow) }
            if (state == null) {
                journal.defer(claim)
                defer(null)
                return true
            }
            claim = journal.step(claim, step, state) ?: return true
        }
        journal.finish(claim)
        return true
    }

    /** Returns the accepted job, or null when the file did not reach the server as this job. */
    private suspend fun transfer(
        account: AccountCredentials,
        claim: UploadJob,
        put: suspend (AccountCredentials, UploadJob, (Long, Long) -> Unit) -> UploadedFile?,
        defer: (Long?) -> Unit,
    ): UploadJob? {
        if (!sourceUnchanged(claim.selection)) return problem(claim, UploadProblem.Source)
        val uploaded = try {
            put(
                account,
                claim,
            ) { sent, total -> progress.value = TransferProgress(claim.id, sent, total) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (error.temporary) {
                journal.defer(claim)
                defer(
                    when (error) {
                        is UploadException -> error.retryAfterDelayMillis()

                        is com.syrok0010.nextgallery.core.network.dav.DavHttpException ->
                            error.retryAfterDelayMillis()

                        else -> null
                    },
                )
                return null
            }
            val failure = error as? UploadException
            return problem(claim, failure?.problem ?: UploadProblem.Unexpected, failure?.httpStatus)
        }
        if (uploaded == null) return problem(claim, null, conflict = true)
        // The file may change while it is read; then the server copy is not this phone file.
        if (!sourceUnchanged(claim.selection)) return problem(claim, UploadProblem.Source)
        return journal.accept(
            claim,
            UploadReceipt(uploaded.path.segments, uploaded.created, uploaded.fileId),
        )
    }

    /** Leaves the job to the user; null, so [transfer] returns it. */
    private suspend fun problem(
        claim: UploadJob,
        problem: UploadProblem?,
        httpStatus: Int? = null,
        conflict: Boolean = false,
    ): UploadJob? {
        journal.problem(claim, problem, conflict, httpStatus)
        return null
    }

    private fun command(action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The journal is unchanged; the user can repeat the action.
            }
        }
    }

    private suspend fun scheduleWorker() {
        try {
            schedule()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The jobs stay in the journal; the next start of the app schedules them.
        }
    }

    private suspend fun scheduleManualWork() {
        try {
            scheduleManual()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The jobs stay in the journal; the next visible action can schedule them again.
        }
    }

    private fun stamp(file: UploadSelection): SourceStamp? =
        try {
            snapshot(file)
        } catch (_: Exception) {
            null
        }

    private suspend fun sourceUnchanged(file: UploadSelection): Boolean =
        file.stamp != null && withContext(Dispatchers.IO) { stamp(file) } == file.stamp
}

/** Done or Attention; null when the step failed temporarily and should run again later. */
private suspend fun attempt(action: suspend () -> Boolean): StepState? =
    try {
        if (action()) StepState.Done else StepState.Attention
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        if (error.temporary) null else StepState.Attention
    }

/** Why [UploadQueue.logout] kept the session. */
internal enum class LogoutRefusal {
    UnfinishedWork,
    Failed,
}
