package com.syrok0010.nextgallery.feature.images

import android.content.ContentResolver
import android.util.Size
import coil3.size.Scale
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.localCopy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Gently pre-generates canonical local thumbnails into [LocalThumbnailDiskCache] in timeline
 * order (newest first), yielding whenever visible UI decodes are busy.
 */
internal class LocalThumbnailPrewarmer(
    private val contentResolver: ContentResolver,
    private val diskCache: LocalThumbnailDiskCache,
    private val concurrency: LocalMediaConcurrency,
    private val initialDelayMillis: Long = DEFAULT_INITIAL_DELAY_MILLIS,
) {
    private val warmupDispatcher = Dispatchers.IO.limitedParallelism(1)

    suspend fun warm(items: List<MediaItem>) {
        if (items.isEmpty()) return
        if (initialDelayMillis > 0L) {
            delay(initialDelayMillis)
        }
        val target = Size(
            LocalThumbnailDiskCache.CANONICAL_LOCAL_THUMBNAIL_SIZE,
            LocalThumbnailDiskCache.CANONICAL_LOCAL_THUMBNAIL_SIZE,
        )
        withContext(warmupDispatcher) {
            for (item in items) {
                coroutineContext.ensureActive()
                val local = item.localCopy ?: continue
                if (diskCache.isNearCapacity()) return@withContext
                val cacheKey = local.coilCacheKey()
                if (diskCache.contains(cacheKey)) continue

                // Yield while visible UI decodes are actively using permits.
                while (concurrency.availableColdPermits < concurrency.maxPermits) {
                    delay(YIELD_DELAY_MILLIS)
                }

                concurrency.withColdPermit(LocalRequestPriority.Prefetch) {
                    coroutineContext.ensureActive()
                    if (diskCache.contains(cacheKey) || diskCache.isNearCapacity()) {
                        return@withColdPermit
                    }
                    try {
                        val bitmap = decodeLocalThumbnail(
                            resolver = contentResolver,
                            request = LocalThumbnailRequest(
                                contentUri = local.contentUri,
                                cacheKey = cacheKey,
                                isVideo = item.isVideo,
                                mimeType = item.mimeType,
                            ),
                            target = target,
                            scale = Scale.FILL,
                            cancellationJob = coroutineContext[Job],
                            knownIsVideo = item.isVideo,
                        )
                        try {
                            diskCache.put(cacheKey, bitmap, forceOpaque = item.isVideo)
                        } finally {
                            bitmap.recycle()
                        }
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Exception) {
                        // Skip unreadable or vanished files; keep warming the rest of the library.
                    }
                }
            }
        }
    }

    private companion object {
        const val DEFAULT_INITIAL_DELAY_MILLIS = 1_500L
        const val YIELD_DELAY_MILLIS = 150L
    }
}
