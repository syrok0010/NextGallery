package com.syrok0010.nextgallery.feature.images

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.CancellationSignal
import android.util.Size
import androidx.core.net.toUri
import coil3.ImageLoader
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Bounded dispatchers for local thumbnail decoding so fast scroll bursts do not spawn dozens of
 * concurrent 12MP [ImageDecoder] / hardware `MediaCodec` pipelines and starve visible tiles.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class LocalThumbnailDispatchers(
    val diskRead: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(MAX_DISK_READS),
    val imageDecode: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(MAX_IMAGE_DECODES),
    val videoDecode: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(MAX_VIDEO_DECODES),
) {
    private companion object {
        const val MAX_DISK_READS = 6
        const val MAX_IMAGE_DECODES = 4
        const val MAX_VIDEO_DECODES = 2
    }
}

/** The local thumbnail path is deliberately separate from the original content URI path. */
internal data class LocalThumbnailRequest(
    val contentUri: String,
    val cacheKey: String,
    val isVideo: Boolean? = null,
)

internal class LocalThumbnailFetcher(
    private val data: LocalThumbnailRequest,
    private val options: Options,
    private val diskCache: ThumbnailDiskCache,
    private val dispatchers: LocalThumbnailDispatchers = LocalThumbnailDispatchers(),
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val canonicalSizePx = diskCache.canonicalSizePx
        val target = localThumbnailTargetSize(options.size, canonicalSizePx)
        val canUseDiskCache = diskCache.supports(target)

        if (canUseDiskCache && options.diskCachePolicy.readEnabled) {
            val cached = withContext(dispatchers.diskRead) {
                coroutineContext.ensureActive()
                diskCache.decode(
                    cacheKey = data.cacheKey,
                    target = target,
                )
            }
            if (cached != null) {
                return ImageFetchResult(
                    image = cached.asImage(),
                    isSampled = false,
                    dataSource = DataSource.DISK,
                )
            }
        }

        val resolver = options.context.contentResolver
        val uri = data.contentUri.toUri()
        val isVideo = isVideoAsset(resolver, uri, data)
        val decodeDispatcher = if (isVideo) dispatchers.videoDecode else dispatchers.imageDecode

        val bitmap = withContext(decodeDispatcher) {
            coroutineContext.ensureActive()
            val willWriteDiskCache = canUseDiskCache && options.diskCachePolicy.writeEnabled
            val decodeTarget = if (willWriteDiskCache) {
                Size(canonicalSizePx, canonicalSizePx)
            } else {
                target
            }

            val cancellationSignal = CancellationSignal()
            val cancellationHandle = coroutineContext[Job]
                ?.invokeOnCompletion { cancellationSignal.cancel() }
            val canonical = try {
                if (options.scale != Scale.FILL || isVideo) {
                    resolver.loadThumbnail(uri, decodeTarget, cancellationSignal)
                } else {
                    decodeStillImageThumbnail(resolver, uri, decodeTarget, cancellationSignal)
                }
            } finally {
                cancellationHandle?.dispose()
                cancellationSignal.cancel()
            }

            if (willWriteDiskCache) {
                diskCache.putBitmap(data.cacheKey, canonical, forceOpaque = isVideo)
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
            // serves aspect-fit video thumbnails synchronously from memory cache instead of
            // rejecting them against Scale.FILL and re-decoding from disk.
            isSampled = false,
            dataSource = DataSource.DISK,
        )
    }

    internal class Factory(
        private val diskCache: ThumbnailDiskCache,
        private val dispatchers: LocalThumbnailDispatchers = LocalThumbnailDispatchers(),
    ) : Fetcher.Factory<LocalThumbnailRequest> {
        override fun create(
            data: LocalThumbnailRequest,
            options: Options,
            imageLoader: ImageLoader,
        ): Fetcher = LocalThumbnailFetcher(data, options, diskCache, dispatchers)
    }
}

private fun decodeStillImageThumbnail(
    resolver: ContentResolver,
    uri: Uri,
    target: Size,
    cancellationSignal: CancellationSignal,
): Bitmap =
    try {
        decodeThumbnailBitmap(ImageDecoder.createSource(resolver, uri), target)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        // Fallback for unusual image formats (e.g. some RAW/DNG) handled by MediaProvider.
        resolver.loadThumbnail(uri, target, cancellationSignal)
    }

internal fun decodeThumbnailBitmap(source: ImageDecoder.Source, target: Size): Bitmap =
    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.configureThumbnailCrop(info.size, target)
    }

private fun isVideoAsset(
    resolver: ContentResolver,
    uri: Uri,
    request: LocalThumbnailRequest,
): Boolean {
    request.isVideo?.let { return it }
    val uriText = request.contentUri
    if (uriText.startsWith("content://media/")) {
        if (uriText.contains("/images/")) return false
        if (uriText.contains("/video/")) return true
    }
    return resolver.getType(uri)?.startsWith("image/") != true
}

private fun ImageDecoder.configureThumbnailCrop(source: Size, target: Size) {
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

private fun downscaleToTarget(source: Bitmap, target: Size): Bitmap {
    if (source.config == Bitmap.Config.HARDWARE) return source
    val outW = target.width.coerceAtMost(source.width)
    val outH = target.height.coerceAtMost(source.height)
    val scaled = ThumbnailUtils.extractThumbnail(source, outW, outH)
    if (scaled != null && scaled !== source) {
        source.recycle()
        return scaled
    }
    return source
}

internal fun localThumbnailTargetSize(
    size: CoilSize,
    defaultSizePx: Int = LocalThumbnailSizes.Default.canonicalPx,
): Size =
    Size(
        size.width.pixelsOrDefault(defaultSizePx),
        size.height.pixelsOrDefault(defaultSizePx),
    )

private fun Dimension.pixelsOrDefault(default: Int): Int =
    (this as? Dimension.Pixels)?.px?.coerceAtLeast(1) ?: default

/**
 * Screen-derived local thumbnail pixel tiers computed once from the device's portrait width so
 * every grid zoom level stays >= 1:1 native sharpness across FHD+ and QHD+ displays without
 * invalidating caches on rotation.
 */
internal data class LocalThumbnailSizes(
    val largePx: Int,
    val canonicalPx: Int,
    val compactPx: Int,
    val densePx: Int,
) {
    companion object {
        fun fromPortraitWidth(portraitWidthPx: Int): LocalThumbnailSizes {
            val safeWidth = portraitWidthPx.coerceAtLeast(1)
            return LocalThumbnailSizes(
                largePx = ceilToStep(safeWidth / 2, 64).coerceIn(384, 768),
                canonicalPx = ceilToStep(safeWidth / 3, 64).coerceIn(320, 512),
                compactPx = ceilToStep(safeWidth / 7, 64).coerceIn(128, 256),
                densePx = ceilToStep(safeWidth / 12, 32).coerceIn(96, 160),
            )
        }

        fun forContext(context: Context): LocalThumbnailSizes {
            val metrics = context.resources.displayMetrics
            return fromPortraitWidth(minOf(metrics.widthPixels, metrics.heightPixels))
        }

        val Default: LocalThumbnailSizes = fromPortraitWidth(1080)

        private fun ceilToStep(px: Int, step: Int): Int = ((px + step - 1) / step) * step
    }
}
