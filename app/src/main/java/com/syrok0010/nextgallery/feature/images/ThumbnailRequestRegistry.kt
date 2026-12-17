package com.syrok0010.nextgallery.feature.images

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class ThumbnailRequestRegistry {
    private val mutex = Mutex()
    private val requests = mutableMapOf<ThumbnailKey, ThumbnailRequestState>()

    suspend fun acquire(request: ThumbnailRequest): ThumbnailRequestLease = mutex.withLock {
        val existing = requests[request.key]
        val state = existing ?: ThumbnailRequestState().also { requests[request.key] = it }
        state.consumers += 1
        ThumbnailRequestLease(request, state.result, state, existing == null)
    }

    suspend fun start(batch: ThumbnailBatch): List<ThumbnailRequestLease> = mutex.withLock {
        batch.requests.mapNotNull { lease ->
            val state = requests[lease.request.key]
                ?.takeIf { it === lease.state && it.consumers > 0 && it.batch == null }
            if (state == null) {
                if (requests[lease.request.key] === lease.state) requests.remove(lease.request.key)
                null
            } else {
                state.batch = batch
                lease
            }
        }
    }

    suspend fun complete(batch: ThumbnailBatch, key: ThumbnailKey, available: Boolean) {
        val result = mutex.withLock {
            val state = requests[key]?.takeIf { it.batch === batch } ?: return@withLock null
            requests.remove(key)
            state.result to available
        }
        result?.first?.complete(result.second)
    }

    suspend fun isActive(batch: ThumbnailBatch, key: ThumbnailKey): Boolean = mutex.withLock {
        requests[key]?.let { it.batch === batch && it.consumers > 0 } == true
    }

    suspend fun completeRemaining(batch: ThumbnailBatch, active: List<ThumbnailRequestLease>) {
        val results = mutex.withLock {
            active.mapNotNull { lease ->
                val state = requests[lease.request.key]
                    ?.takeIf { it === lease.state && it.batch === batch }
                    ?: return@mapNotNull null
                requests.remove(lease.request.key)
                state.result
            }
        }
        results.forEach { it.complete(false) }
    }

    suspend fun reject(lease: ThumbnailRequestLease) {
        val result = mutex.withLock {
            val state = requests[lease.request.key]
                ?.takeIf { it === lease.state }
                ?: return@withLock null
            requests.remove(lease.request.key)
            state.result
        }
        result?.complete(false)
    }

    suspend fun release(lease: ThumbnailRequestLease) {
        mutex.withLock {
            val state = lease.state
            if (state.consumers == 0) return@withLock
            state.consumers -= 1
            if (state.consumers == 0 && state.batch == null) {
                requests.remove(lease.request.key, state)
            }
        }
    }
}

internal class ThumbnailRequestState(
    val result: CompletableDeferred<Boolean> = CompletableDeferred(),
    var consumers: Int = 0,
    var batch: ThumbnailBatch? = null,
)

internal class ThumbnailRequestLease internal constructor(
    val request: ThumbnailRequest,
    val result: CompletableDeferred<Boolean>,
    internal val state: ThumbnailRequestState,
    val isNew: Boolean,
)
