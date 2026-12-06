package com.syrok0010.nextgallery.feature.images

import coil3.intercept.Interceptor
import coil3.memory.MemoryCache
import coil3.request.ImageResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal class LocalMediaRequestInterceptor(
    private val memoryCache: MemoryCache,
    private val diskCache: LocalThumbnailDiskCache,
) : Interceptor {
    private val permits = Semaphore(PERMITS)
    private val diskHitPermits = Semaphore(DISK_HIT_PERMITS)

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        if (hasMemoryCacheHit(chain)) {
            return chain.proceed()
        }

        val data = chain.request.data
        if (data is LocalThumbnailRequest) {
            if (hasLocalDiskCacheHit(chain, data)) {
                return diskHitPermits.withPermit { chain.proceed() }
            }
            return permits.withPermit { chain.proceed() }
        }

        val uri = when (data) {
            is String -> data
            is android.net.Uri -> data.toString()
            is coil3.Uri -> data.toString()
            else -> return chain.proceed()
        }
        if (!uri.startsWith("content://media/")) return chain.proceed()

        return permits.withPermit { chain.proceed() }
    }

    private fun hasMemoryCacheHit(chain: Interceptor.Chain): Boolean {
        if (!chain.request.memoryCachePolicy.readEnabled) return false
        val key = chain.request.memoryCacheKey ?: return false
        return memoryCache[MemoryCache.Key(key)] != null
    }

    private suspend fun hasLocalDiskCacheHit(
        chain: Interceptor.Chain,
        request: LocalThumbnailRequest,
    ): Boolean {
        if (!chain.request.diskCachePolicy.readEnabled) return false
        val target = localThumbnailTargetSize(chain.size, diskCache.canonicalSizePx)
        if (!diskCache.supports(target)) return false
        return withContext(Dispatchers.IO) { diskCache.contains(request.cacheKey) }
    }

    companion object {
        /** Local opens and decodes at once; the rest wait without touching the file. */
        const val PERMITS = 8
        private const val DISK_HIT_PERMITS = 16
    }
}
