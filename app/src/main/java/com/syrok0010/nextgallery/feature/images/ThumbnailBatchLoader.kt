package com.syrok0010.nextgallery.feature.images

import com.syrok0010.nextgallery.core.session.AccountCredentials
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext

internal class ThumbnailBatchLoader(
    /** Emits each key as soon as its thumbnail is available; absent keys are unavailable. */
    private val loadBatch: (AccountCredentials, List<ThumbnailKey>) -> Flow<ThumbnailKey>,
    private val scope: CoroutineScope,
    private val batchWindowMillis: Long = DEFAULT_BATCH_WINDOW_MILLIS,
    private val batchSize: Int = DEFAULT_BATCH_SIZE,
    maxConcurrentBatches: Int = DEFAULT_MAX_CONCURRENT_BATCHES,
) {
    init {
        require(batchWindowMillis >= 0) { "Batch window must not be negative" }
        require(batchSize > 0) { "Batch size must be positive" }
        require(maxConcurrentBatches > 0) { "Maximum concurrent batches must be positive" }
    }

    private val batchSemaphore = Semaphore(maxConcurrentBatches)

    private val mailbox = Channel<Command>(
        capacity = Channel.BUFFERED,
        onUndeliveredElement = { command ->
            if (command is Command.Ensure) {
                command.result.complete(false)
            }
        },
    )

    init {
        scope.launch {
            processCommands()
        }
    }

    suspend fun ensureAvailable(request: ThumbnailRequest): Boolean {
        val result = CompletableDeferred<Boolean>()
        try {
            mailbox.send(Command.Ensure(request, result))
            return result.await()
        } finally {
            withContext(NonCancellable) {
                runCatching { mailbox.send(Command.Cancel(request, result)) }
            }
            result.cancel()
        }
    }

    private suspend fun processCommands() {
        val pending = mutableMapOf<BatchIdentity, PendingBatch>()
        val inFlight = mutableMapOf<ThumbnailKey, InFlightRequest>()
        val executions = mutableMapOf<Long, BatchExecution>()
        var nextBatchId = 0L

        try {
            for (command in mailbox) {
                when (command) {
                    is Command.Ensure -> {
                        if (!command.result.isActive) continue
                        val existingRequest = inFlight[command.request.key]
                        if (existingRequest != null) {
                            existingRequest.waiters += command.result
                            continue
                        }

                        val identity = BatchIdentity(command.request.key)
                        val batch = pending.getOrPut(identity) {
                            PendingBatch(
                                id = nextBatchId++,
                                credentials = command.request.credentials,
                            )
                        }
                        inFlight[command.request.key] = InFlightRequest(
                            batchId = batch.id,
                            waiters = mutableListOf(command.result),
                        )
                        batch.keys += command.request.key

                        if (batch.keys.size >= batchSize) {
                            startBatch(identity, batch, pending, inFlight, executions)
                        } else if (batch.flushJob == null) {
                            batch.flushJob = scope.launch {
                                delay(batchWindowMillis.milliseconds)
                                mailbox.send(Command.Flush(identity, batch.id))
                            }
                        }
                    }

                    is Command.Cancel -> cancelWaiter(
                        request = command.request,
                        result = command.result,
                        pending = pending,
                        executions = executions,
                        inFlight = inFlight,
                    )

                    is Command.Flush -> {
                        val batch = pending[command.identity]
                        if (batch?.id == command.batchId) {
                            startBatch(command.identity, batch, pending, inFlight, executions)
                        }
                    }

                    is Command.KeyReady ->
                        complete(inFlight, command.batchId, command.key, available = true)

                    // Keys not reported ready by the end of their batch are unavailable.
                    is Command.BatchCompleted -> {
                        command.keys.forEach { key ->
                            complete(inFlight, command.batchId, key, available = false)
                        }
                        executions.remove(command.batchId)
                    }
                }
            }
        } finally {
            mailbox.cancel()
            pending.values.forEach { batch -> batch.flushJob?.cancel() }
            inFlight.values
                .flatMap(InFlightRequest::waiters)
                .forEach { result -> result.complete(false) }
        }
    }

    private fun startBatch(
        identity: BatchIdentity,
        batch: PendingBatch,
        pending: MutableMap<BatchIdentity, PendingBatch>,
        inFlight: MutableMap<ThumbnailKey, InFlightRequest>,
        executions: MutableMap<Long, BatchExecution>,
    ) {
        if (!pending.remove(identity, batch)) {
            return
        }
        batch.flushJob?.cancel()
        // Drop abandoned requests before dispatch. Dispatched batches finish even
        // without waiters; keeping their in-flight entries lets new callers join.
        val keys = batch.keys.filter { key ->
            val request = inFlight.getValue(key)
            request.waiters.removeAll { !it.isActive }
            if (request.waiters.isEmpty()) {
                inFlight.remove(key)
                false
            } else {
                true
            }
        }
        if (keys.isEmpty()) return

        val execution = BatchExecution(
            id = batch.id,
            credentials = batch.credentials,
            keys = keys.toMutableList(),
        )
        executions[execution.id] = execution
        execution.job = scope.launch {
            var acquired = false
            var cancelled = false
            try {
                batchSemaphore.acquire()
                acquired = true
                execution.started.set(true)
                val activeKeys = execution.keys.toList()
                loadBatch(execution.credentials, activeKeys).collect { key ->
                    mailbox.send(Command.KeyReady(execution.id, key))
                }
            } catch (cancellation: CancellationException) {
                cancelled = true
                throw cancellation
            } catch (_: Exception) {
                // Keys delivered before the failure stay available; the rest complete as false.
            } finally {
                if (acquired) batchSemaphore.release()
                if (!cancelled) {
                    mailbox.send(Command.BatchCompleted(execution.id, execution.keys.toList()))
                }
            }
        }
    }

    private fun cancelWaiter(
        request: ThumbnailRequest,
        result: CompletableDeferred<Boolean>,
        pending: MutableMap<BatchIdentity, PendingBatch>,
        executions: MutableMap<Long, BatchExecution>,
        inFlight: MutableMap<ThumbnailKey, InFlightRequest>,
    ) {
        val inFlightRequest = inFlight[request.key] ?: return
        if (!inFlightRequest.waiters.remove(result)) return
        val execution = executions[inFlightRequest.batchId]
        if (execution != null && !execution.started.get()) {
            if (inFlightRequest.waiters.isNotEmpty()) return
            execution.keys.remove(request.key)
            inFlight.remove(request.key)
            if (execution.keys.isEmpty()) {
                executions.remove(execution.id)
                execution.job?.cancel()
            }
            return
        }
        if (inFlightRequest.waiters.isNotEmpty()) return

        val pendingBatch = pending.values.firstOrNull { it.id == inFlightRequest.batchId }
        if (pendingBatch != null) {
            // Keep the abandoned key until dispatch. A later request can fill this
            // batch and start it without waiting for the original time window.
            return
        } else if (execution == null) {
            inFlight.remove(request.key)
        }
    }

    /**
     * A key may join a newer batch once an earlier one reported it ready, so completions only
     * apply to the batch that owns the in-flight entry.
     */
    private fun complete(
        inFlight: MutableMap<ThumbnailKey, InFlightRequest>,
        batchId: Long,
        key: ThumbnailKey,
        available: Boolean,
    ) {
        val request = inFlight[key]?.takeIf { it.batchId == batchId } ?: return
        inFlight.remove(key)
        request.waiters.forEach { result -> result.complete(available) }
    }

    private sealed interface Command {
        data class Ensure(
            val request: ThumbnailRequest,
            val result: CompletableDeferred<Boolean>,
        ) : Command

        data class Cancel(
            val request: ThumbnailRequest,
            val result: CompletableDeferred<Boolean>,
        ) : Command

        data class Flush(val identity: BatchIdentity, val batchId: Long) : Command

        data class KeyReady(val batchId: Long, val key: ThumbnailKey) : Command

        data class BatchCompleted(val batchId: Long, val keys: List<ThumbnailKey>) : Command
    }

    private data class BatchIdentity(val width: Int, val height: Int) {
        constructor(key: ThumbnailKey) : this(
            width = key.width,
            height = key.height,
        )
    }

    private class PendingBatch(
        val id: Long,
        val credentials: AccountCredentials,
        val keys: MutableSet<ThumbnailKey> = linkedSetOf(),
        var flushJob: Job? = null,
    )

    private class InFlightRequest(
        val batchId: Long,
        val waiters: MutableList<CompletableDeferred<Boolean>>,
    )

    private class BatchExecution(
        val id: Long,
        val credentials: AccountCredentials,
        val keys: MutableList<ThumbnailKey>,
        val started: AtomicBoolean = AtomicBoolean(false),
        var job: Job? = null,
    )

    private companion object {
        const val DEFAULT_BATCH_WINDOW_MILLIS = 60L
        const val DEFAULT_BATCH_SIZE = 20
        const val DEFAULT_MAX_CONCURRENT_BATCHES = 4
    }
}
