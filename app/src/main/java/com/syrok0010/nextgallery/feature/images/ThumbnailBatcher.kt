package com.syrok0010.nextgallery.feature.images

import com.syrok0010.nextgallery.core.session.AccountCredentials
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class ThumbnailBatcher(
    private val runner: ThumbnailBatchRunner,
    private val scope: CoroutineScope,
    private val batchWindowMillis: Long,
    private val batchSize: Int,
) {
    private val mutex = Mutex()
    private val pending = mutableMapOf<ThumbnailBatchIdentity, PendingBatch>()

    suspend fun enqueue(request: ThumbnailRequestLease): Boolean {
        if (scope.coroutineContext[Job]?.isActive == false) return false
        val dispatch = mutex.withLock {
            val identity = ThumbnailBatchIdentity(request.request.key)
            val batch = pending.getOrPut(identity) {
                PendingBatch(identity, request.request.credentials)
            }
            batch.requests += request
            if (batch.requests.size < batchSize) {
                if (batch.flushJob == null) {
                    batch.flushJob = scope.launch {
                        delay(batchWindowMillis.milliseconds)
                        flush(identity, batch)
                    }
                }
                null
            } else {
                pending.remove(identity)
                batch.flushJob?.cancel()
                batch.toBatch()
            }
        }
        dispatch?.let(runner::submit)
        return true
    }

    private suspend fun flush(identity: ThumbnailBatchIdentity, batch: PendingBatch) {
        val dispatch = mutex.withLock {
            if (pending[identity] !== batch) return@withLock null
            pending.remove(identity)
            batch.toBatch()
        }
        dispatch?.let(runner::submit)
    }

    private class PendingBatch(
        val identity: ThumbnailBatchIdentity,
        val credentials: AccountCredentials,
        val requests: MutableList<ThumbnailRequestLease> = mutableListOf(),
        var flushJob: Job? = null,
    ) {
        fun toBatch() = ThumbnailBatch(identity, credentials, requests.toList())
    }
}
