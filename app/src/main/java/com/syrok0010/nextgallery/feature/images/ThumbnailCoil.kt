package com.syrok0010.nextgallery.feature.images

import android.content.Context
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.memory.MemoryCache
import coil3.request.Options
import coil3.request.allowRgb565
import coil3.video.VideoFrameDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun createNextGalleryImageLoader(
    context: Context,
    ensureAvailable: suspend (ThumbnailRequest) -> Boolean,
    remoteDiskCache: ThumbnailDiskCache,
    localDiskCache: ThumbnailDiskCache,
): ImageLoader {
    val memoryCache = MemoryCache
        .Builder()
        .maxSizePercent(context, THUMBNAIL_MEMORY_CACHE_PERCENT)
        .build()
    return ImageLoader
        .Builder(context)
        .allowRgb565(true)
        .components {
            add(LocalMediaRequestInterceptor(memoryCache, localDiskCache))
            add(LocalThumbnailFetcher.Factory(localDiskCache))
            add(ThumbnailRequestKeyer)
            add(ThumbnailFetcher.Factory(ensureAvailable, remoteDiskCache))
            add(VideoFrameDecoder.Factory())
        }.memoryCache { memoryCache }
        .build()
}

internal object ThumbnailRequestKeyer : Keyer<ThumbnailRequest> {
    override fun key(data: ThumbnailRequest, options: Options): String =
        data.key.coilMemoryCacheKey()
}

private class ThumbnailFetcher(
    private val data: ThumbnailRequest,
    private val options: Options,
    private val ensureAvailable: suspend (ThumbnailRequest) -> Boolean,
    private val remoteDiskCache: ThumbnailDiskCache,
) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        val snapshot = resolveCachedThumbnail(
            request = data,
            readCached = { key ->
                withContext(Dispatchers.IO) {
                    remoteDiskCache.openSnapshot(key.coilMemoryCacheKey())
                }
            },
            ensureAvailable = { request ->
                options.diskCachePolicy.writeEnabled && ensureAvailable(request)
            },
        ) ?: return null

        return SourceFetchResult(
            source = ImageSource(
                file = snapshot.data,
                fileSystem = options.fileSystem,
                diskCacheKey = data.key.coilMemoryCacheKey(),
                closeable = snapshot,
            ),
            mimeType = null,
            dataSource = DataSource.DISK,
        )
    }

    class Factory(
        private val ensureAvailable: suspend (ThumbnailRequest) -> Boolean,
        private val remoteDiskCache: ThumbnailDiskCache,
    ) : Fetcher.Factory<ThumbnailRequest> {
        override fun create(
            data: ThumbnailRequest,
            options: Options,
            imageLoader: ImageLoader,
        ): Fetcher =
            ThumbnailFetcher(
                data = data,
                options = options,
                ensureAvailable = ensureAvailable,
                remoteDiskCache = remoteDiskCache,
            )
    }
}

internal suspend fun <T> resolveCachedThumbnail(
    request: ThumbnailRequest,
    readCached: suspend (ThumbnailKey) -> T?,
    ensureAvailable: suspend (ThumbnailRequest) -> Boolean,
): T? {
    readCached(request.key)?.let { return it }
    if (!ensureAvailable(request)) {
        return null
    }
    return readCached(request.key)
}

private const val THUMBNAIL_MEMORY_CACHE_PERCENT = 0.25
