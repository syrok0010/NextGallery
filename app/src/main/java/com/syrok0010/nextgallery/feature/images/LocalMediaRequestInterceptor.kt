package com.syrok0010.nextgallery.feature.images

import coil3.Extras
import coil3.getExtra
import coil3.intercept.Interceptor
import coil3.memory.MemoryCache
import coil3.request.ImageResult
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal enum class LocalRequestPriority {
    Visible,
    Prefetch,
}

internal val LocalRequestPriorityKey = Extras.Key(default = LocalRequestPriority.Visible)

/**
 * Concurrency limits for local media opens and decodes using standard coroutine [Semaphore]s:
 * - Memory-cache hits run immediately with zero waits.
 * - Local disk-cache hits bypass the cold MediaStore decode semaphore so cached tiles stay fast
 *   even while uncached originals/videos are decoding.
 * - Prefetch requests are capped separately so visible on-screen tiles always keep headroom.
 */
internal class LocalMediaConcurrency(
    val maxPermits: Int = LocalMediaRequestInterceptor.PERMITS,
    prefetchPermits: Int = (maxPermits / 2).coerceAtLeast(1),
) {
    private val coldPermits = Semaphore(maxPermits)
    private val prefetchPermits = Semaphore(prefetchPermits)

    val availableColdPermits: Int
        get() = coldPermits.availablePermits

    suspend fun <T> withColdPermit(
        priority: LocalRequestPriority = LocalRequestPriority.Visible,
        block: suspend () -> T,
    ): T =
        when (priority) {
            LocalRequestPriority.Visible -> coldPermits.withPermit { block() }

            LocalRequestPriority.Prefetch -> prefetchPermits.withPermit {
                coldPermits.withPermit { block() }
            }
        }
}

internal class LocalMediaRequestInterceptor(
    private val memoryCache: MemoryCache,
    private val diskCache: LocalThumbnailDiskCache? = null,
    private val concurrency: LocalMediaConcurrency = LocalMediaConcurrency(maxPermits = PERMITS),
) : Interceptor {
    private val diskHitPermits = Semaphore(DISK_HIT_PERMITS)

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        if (hasMemoryCacheHit(chain)) {
            return chain.proceed()
        }

        val data = chain.request.data
        val priority = chain.request.getExtra(LocalRequestPriorityKey)
        if (data is LocalThumbnailRequest) {
            if (hasLocalDiskCacheHit(chain, data)) {
                return diskHitPermits.withPermit { chain.proceed() }
            }
            return concurrency.withColdPermit(priority) { chain.proceed() }
        }

        val uri = when (data) {
            is String -> data
            is android.net.Uri -> data.toString()
            is coil3.Uri -> data.toString()
            else -> return chain.proceed()
        }
        if (!uri.startsWith("content://media/")) return chain.proceed()

        return concurrency.withColdPermit(priority) { chain.proceed() }
    }

    private fun hasMemoryCacheHit(chain: Interceptor.Chain): Boolean {
        if (!chain.request.memoryCachePolicy.readEnabled) return false
        val key = chain.request.memoryCacheKey ?: return false
        return memoryCache[MemoryCache.Key(key)] != null
    }

    private fun hasLocalDiskCacheHit(
        chain: Interceptor.Chain,
        request: LocalThumbnailRequest,
    ): Boolean {
        val cache = diskCache ?: return false
        if (!chain.request.diskCachePolicy.readEnabled) return false
        val target = localThumbnailTargetSize(chain.size)
        if (target.width > LocalThumbnailDiskCache.CANONICAL_LOCAL_THUMBNAIL_SIZE ||
            target.height > LocalThumbnailDiskCache.CANONICAL_LOCAL_THUMBNAIL_SIZE
        ) {
            return false
        }
        return cache.contains(request.cacheKey)
    }

    companion object {
        /** Local opens and decodes at once; the rest wait without touching the file. */
        const val PERMITS = 8
        private const val DISK_HIT_PERMITS = 16
    }
}
