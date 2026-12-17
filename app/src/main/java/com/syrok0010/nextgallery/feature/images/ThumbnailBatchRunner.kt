package com.syrok0010.nextgallery.feature.images

import com.syrok0010.nextgallery.core.session.AccountCredentials
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal class ThumbnailBatchRunner(
    private val registry: ThumbnailRequestRegistry,
    private val loadBatch: (AccountCredentials, List<ThumbnailKey>) -> Flow<ThumbnailKey>,
    private val scope: CoroutineScope,
    maxConcurrentBatches: Int,
) {
    private val semaphore = Semaphore(maxConcurrentBatches)

    fun submit(batch: ThumbnailBatch) {
        scope.launch {
            semaphore.withPermit {
                runBatch(batch)
            }
        }
    }

    private suspend fun runBatch(batch: ThumbnailBatch) {
        val active = registry.start(batch)
        if (active.isEmpty()) return
        try {
            loadBatch(batch.credentials, active.map { it.request.key }).collect { key ->
                registry.complete(batch, key, available = true)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            // Keys delivered before the failure stay available; the rest are unavailable.
        } finally {
            registry.completeRemaining(batch, active)
        }
    }
}
