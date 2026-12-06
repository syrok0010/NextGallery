package com.syrok0010.nextgallery.feature.images

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.CancellationSignal
import android.util.Size
import androidx.core.net.toUri
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.Options
import coil3.size.Dimension
import coil3.size.Scale
import coil3.size.Size as CoilSize
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** The local thumbnail path is deliberately separate from the original content URI path. */
internal data class LocalThumbnailRequest(
    val contentUri: String,
    val cacheKey: String,
    val isVideo: Boolean? = null,
    val mimeType: String? = null,
)

internal class LocalThumbnailFetcher(
    private val data: LocalThumbnailRequest,
    private val options: Options,
    private val diskCache: LocalThumbnailDiskCache? = null,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val target = localThumbnailTargetSize(options.size)
        val canUseDiskCache = diskCache != null &&
            target.width <= LocalThumbnailDiskCache.CANONICAL_LOCAL_THUMBNAIL_SIZE &&
            target.height <= LocalThumbnailDiskCache.CANONICAL_LOCAL_THUMBNAIL_SIZE

        val bitmap = withContext(Dispatchers.IO) {
            if (canUseDiskCache && options.diskCachePolicy.readEnabled) {
                diskCache
                    .decode(
                        cacheKey = data.cacheKey,
                        target = target,
                        scale = options.scale,
                    )?.let { cached ->
                        return@withContext cached
                    }
            }

            coroutineContext.ensureActive()
            val willWriteDiskCache = canUseDiskCache && options.diskCachePolicy.writeEnabled
            val decodeTarget = if (willWriteDiskCache) {
                Size(
                    LocalThumbnailDiskCache.CANONICAL_LOCAL_THUMBNAIL_SIZE,
                    LocalThumbnailDiskCache.CANONICAL_LOCAL_THUMBNAIL_SIZE,
                )
            } else {
                target
            }

            val resolver = options.context.contentResolver
            val isVideo = isVideoAsset(resolver, data.contentUri.toUri(), data)
            val canonical = decodeLocalThumbnail(
                resolver = resolver,
                request = data,
                target = decodeTarget,
                scale = options.scale,
                cancellationJob = coroutineContext[Job],
                knownIsVideo = isVideo,
            )

            if (willWriteDiskCache) {
                diskCache.put(data.cacheKey, canonical, forceOpaque = isVideo)
            }

            if (target.width < canonical.width || target.height < canonical.height) {
                downscaleToTarget(canonical, target)
            } else {
                canonical
            }
        }

        return ImageFetchResult(
            image = bitmap.asImage(),
            // Each thumbnail purpose has its own memoryCacheKey; mark as unsampled so Coil
            // serves aspect-fit video thumbnails (e.g. 216x384) synchronously from memory cache
            // instead of rejecting them against Scale.FILL 384x384 and re-decoding from disk.
            isSampled = false,
            dataSource = DataSource.DISK,
        )
    }

    internal class Factory(private val diskCache: LocalThumbnailDiskCache? = null) :
        Fetcher.Factory<LocalThumbnailRequest> {
        override fun create(
            data: LocalThumbnailRequest,
            options: Options,
            imageLoader: coil3.ImageLoader,
        ): Fetcher = LocalThumbnailFetcher(data, options, diskCache)
    }
}

internal fun decodeLocalThumbnail(
    resolver: ContentResolver,
    request: LocalThumbnailRequest,
    target: Size,
    scale: Scale,
    cancellationJob: Job?,
    knownIsVideo: Boolean? = null,
): Bitmap {
    val uri = request.contentUri.toUri()
    val cancellationSignal = CancellationSignal()
    val cancellationHandle = cancellationJob?.invokeOnCompletion { cancellationSignal.cancel() }
    return try {
        val isVideo = knownIsVideo ?: isVideoAsset(resolver, uri, request)
        if (isVideo) {
            resolver.loadThumbnail(uri, target, cancellationSignal)
        } else {
            decodeStillImageThumbnail(
                resolver = resolver,
                uri = uri,
                target = target,
                scale = scale,
                cancellationSignal = cancellationSignal,
            )
        }
    } finally {
        cancellationHandle?.dispose()
        cancellationSignal.cancel()
    }
}

private fun decodeStillImageThumbnail(
    resolver: ContentResolver,
    uri: Uri,
    target: Size,
    scale: Scale,
    cancellationSignal: CancellationSignal,
): Bitmap =
    try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            if (scale == Scale.FILL) {
                decoder.configureThumbnailCrop(info.size, target)
            } else {
                decoder.configureThumbnailFit(info.size, target)
            }
        }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        // Fallback for unusual image formats (e.g. some RAW/DNG) handled by MediaProvider.
        resolver.loadThumbnail(uri, target, cancellationSignal)
    }

private fun isVideoAsset(
    resolver: ContentResolver,
    uri: Uri,
    request: LocalThumbnailRequest,
): Boolean {
    request.isVideo?.let { return it }
    request.mimeType?.let { mime ->
        if (mime.startsWith("video/")) return true
        if (mime.startsWith("image/")) return false
    }
    val uriText = request.contentUri
    if (uriText.startsWith("content://media/")) {
        if (uriText.contains("/images/")) return false
        if (uriText.contains("/video/")) return true
    }
    return resolver.getType(uri)?.startsWith("image/") != true
}

internal fun ImageDecoder.configureThumbnailCrop(source: Size, target: Size) {
    val scale = maxOf(
        target.width.toDouble() / source.width,
        target.height.toDouble() / source.height,
    ).coerceAtMost(1.0)
    val width = ceil(source.width * scale).toInt().coerceAtLeast(1)
    val height = ceil(source.height * scale).toInt().coerceAtLeast(1)
    val cropWidth = target.width.coerceAtMost(width)
    val cropHeight = target.height.coerceAtMost(height)
    val left = (width - cropWidth) / 2
    val top = (height - cropHeight) / 2
    setTargetSize(width, height)
    crop = Rect(left, top, left + cropWidth, top + cropHeight)
}

internal fun ImageDecoder.configureThumbnailFit(source: Size, target: Size) {
    val scale = min(
        target.width.toDouble() / source.width,
        target.height.toDouble() / source.height,
    ).coerceAtMost(1.0)
    val width = (source.width * scale).roundToInt().coerceAtLeast(1)
    val height = (source.height * scale).roundToInt().coerceAtLeast(1)
    setTargetSize(width, height)
}

private fun downscaleToTarget(source: Bitmap, target: Size): Bitmap {
    if (source.config == Bitmap.Config.HARDWARE) return source
    val outW = target.width.coerceAtMost(source.width)
    val outH = target.height.coerceAtMost(source.height)
    return ThumbnailUtils.extractThumbnail(
        source,
        outW,
        outH,
        ThumbnailUtils.OPTIONS_RECYCLE_INPUT,
    ) ?: source
}

internal fun localThumbnailTargetSize(size: CoilSize): Size =
    Size(
        size.width.pixelsOrDefault(LocalThumbnailDiskCache.CANONICAL_LOCAL_THUMBNAIL_SIZE),
        size.height.pixelsOrDefault(LocalThumbnailDiskCache.CANONICAL_LOCAL_THUMBNAIL_SIZE),
    )

private fun Dimension.pixelsOrDefault(default: Int): Int =
    (this as? Dimension.Pixels)?.px?.coerceAtLeast(1) ?: default
