package com.syrok0010.nextgallery.feature.images

import com.syrok0010.nextgallery.core.session.AccountCredentials
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

internal class ThumbnailBatchLoader(
    loadBatch: (
        AccountCredentials,
        List<ThumbnailKey>,
        suspend (ThumbnailKey) -> Boolean,
    ) -> Flow<ThumbnailKey>,
    scope: CoroutineScope,
    batchWindowMillis: Long = DEFAULT_BATCH_WINDOW_MILLIS,
    batchSize: Int = DEFAULT_BATCH_SIZE,
    maxConcurrentBatches: Int = DEFAULT_MAX_CONCURRENT_BATCHES,
) {
    constructor(
        loadBatch: (AccountCredentials, List<ThumbnailKey>) -> Flow<ThumbnailKey>,
        scope: CoroutineScope,
        batchWindowMillis: Long = DEFAULT_BATCH_WINDOW_MILLIS,
        batchSize: Int = DEFAULT_BATCH_SIZE,
        maxConcurrentBatches: Int = DEFAULT_MAX_CONCURRENT_BATCHES,
    ) : this(
        loadBatch = { credentials, keys, _ -> loadBatch(credentials, keys) },
        scope = scope,
        batchWindowMillis = batchWindowMillis,
        batchSize = batchSize,
        maxConcurrentBatches = maxConcurrentBatches,
    )

    init {
        require(batchWindowMillis >= 0) { "Batch window must not be negative" }
        require(batchSize > 0) { "Batch size must be positive" }
        require(maxConcurrentBatches > 0) { "Maximum concurrent batches must be positive" }
    }

    private val registry = ThumbnailRequestRegistry()
    private val runner = ThumbnailBatchRunner(
        registry = registry,
        loadBatch = loadBatch,
        scope = scope,
        maxConcurrentBatches = maxConcurrentBatches,
    )
    private val batcher = ThumbnailBatcher(
        runner = runner,
        scope = scope,
        batchWindowMillis = batchWindowMillis,
        batchSize = batchSize,
    )

    suspend fun ensureAvailable(request: ThumbnailRequest): Boolean {
        val lease = registry.acquire(request)
        if (lease.isNew) {
            withContext(NonCancellable) {
                if (!batcher.enqueue(lease)) registry.reject(lease)
            }
        }
        return try {
            lease.result.await()
        } finally {
            withContext(NonCancellable) {
                registry.release(lease)
            }
        }
    }

    private companion object {
        const val DEFAULT_BATCH_WINDOW_MILLIS = 60L
        const val DEFAULT_BATCH_SIZE = 20
        const val DEFAULT_MAX_CONCURRENT_BATCHES = 4
    }
}
