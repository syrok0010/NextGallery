package com.syrok0010.nextgallery.feature.images

import coil3.BitmapImage
import coil3.ImageLoader
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.localCopy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One-time initial warmup of [ThumbnailDiskCache] in timeline order (newest first) through
 * Coil's [ImageLoader] with memory caching disabled, so viewport traffic keeps cold-decode
 * priority and RAM cache stays untouched. Stops permanently once the library pass finishes or the
 * disk cache reaches capacity, and resumes across app restarts only if interrupted before that.
 */
internal class LocalThumbnailPrewarmer(
    private val diskCache: ThumbnailDiskCache,
    private val requestFactory: MediaImageRequestFactory,
    private val imageLoader: ImageLoader,
) {
    private val warmupDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val verifiedKeys = HashSet<String>()

    @OptIn(FlowPreview::class)
    suspend fun run(items: Flow<List<MediaItem>>, paused: Flow<Boolean> = flowOf(false)) {
        if (withContext(warmupDispatcher) { diskCache.isPrewarmCompleted() }) return
        coroutineScope {
            launch {
                combine(
                    items.distinctUntilChanged { a, b -> a === b },
                    paused.distinctUntilChanged(),
                ) { list, isPaused ->
                    if (isPaused) null else list
                }.debounce { list ->
                    if (list == null) 0L else SETTLE_DELAY_MILLIS
                }.collectLatest { list ->
                    if (list != null && warm(list)) {
                        this@launch.cancel()
                    }
                }
            }
        }
    }

    suspend fun warm(items: List<MediaItem>): Boolean {
        if (items.isEmpty()) return false
        return withContext(warmupDispatcher) {
            if (diskCache.isPrewarmCompleted()) return@withContext true
            var sawLocalItem = false
            for (item in items) {
                coroutineContext.ensureActive()
                val local = item.localCopy ?: continue
                sawLocalItem = true
                val cacheKey = local.coilCacheKey()
                if (cacheKey in verifiedKeys) continue
                if (diskCache.isNearCapacity()) {
                    diskCache.markPrewarmCompleted()
                    return@withContext true
                }
                if (diskCache.contains(cacheKey)) {
                    verifiedKeys += cacheKey
                    continue
                }
                val request = requestFactory.localDiskWarmupRequest(item) ?: continue
                try {
                    val result = imageLoader.execute(request)
                    (result.image as? BitmapImage)?.bitmap?.recycle()
                    if (diskCache.contains(cacheKey)) {
                        verifiedKeys += cacheKey
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    // Skip unreadable or vanished files; keep warming the rest of the library.
                }
            }
            if (sawLocalItem) {
                diskCache.markPrewarmCompleted()
                true
            } else {
                false
            }
        }
    }

    private companion object {
        const val SETTLE_DELAY_MILLIS = 1_500L
    }
}
