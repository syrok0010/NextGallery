package com.syrok0010.nextgallery.feature.images

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.util.Size
import coil3.disk.DiskCache
import coil3.size.Scale
import java.io.File
import kotlinx.coroutines.CancellationException
import okio.Path.Companion.toOkioPath

/**
 * Bounded LRU disk cache for local media thumbnails backed by Coil's [DiskCache].
 *
 * Stores one canonical thumbnail ([CANONICAL_LOCAL_THUMBNAIL_SIZE]) per local copy + modified
 * timestamp, serving all grid zoom tiers (384 / 192 / 128) from a single tiny cached file instead
 * of re-opening multi-megabyte originals or invoking MediaProvider IPC.
 */
internal class LocalThumbnailDiskCache(
    directory: File,
    maxSizeBytes: Long = DEFAULT_MAX_SIZE_BYTES,
) {
    private val diskCache: DiskCache = DiskCache
        .Builder()
        .directory(directory.toOkioPath())
        .maxSizeBytes(maxSizeBytes)
        .build()

    fun contains(cacheKey: String): Boolean =
        runCatching {
            diskCache.openSnapshot(cacheKey)?.use { true } ?: false
        }.getOrDefault(false)

    fun isNearCapacity(): Boolean =
        runCatching {
            diskCache.size >= (diskCache.maxSize * WARMUP_CAPACITY_RATIO).toLong()
        }.getOrDefault(true)

    fun decode(cacheKey: String, target: Size, scale: Scale): Bitmap? {
        val snapshot = runCatching { diskCache.openSnapshot(cacheKey) }.getOrNull() ?: return null
        return try {
            snapshot.use { snap ->
                val file = snap.data.toFile()
                if (target.width >= CANONICAL_LOCAL_THUMBNAIL_SIZE &&
                    target.height >= CANONICAL_LOCAL_THUMBNAIL_SIZE
                ) {
                    // Cached file is already oriented and cropped to <= 384x384; BitmapFactory
                    // decodes directly into RGB_565 (falling back to ARGB_8888 if alpha is present).
                    BitmapFactory.decodeFile(
                        file.path,
                        BitmapFactory.Options().apply {
                            inPreferredConfig = Bitmap.Config.RGB_565
                        },
                    )
                } else {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                        decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        if (info.size.width > target.width || info.size.height > target.height) {
                            if (scale == Scale.FILL) {
                                decoder.configureThumbnailCrop(info.size, target)
                            } else {
                                decoder.configureThumbnailFit(info.size, target)
                            }
                        }
                    }
                }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            runCatching { diskCache.remove(cacheKey) }
            null
        }
    }

    fun put(cacheKey: String, bitmap: Bitmap, forceOpaque: Boolean = false) {
        if (bitmap.isRecycled || bitmap.config == Bitmap.Config.HARDWARE) return
        val editor = runCatching { diskCache.openEditor(cacheKey) }.getOrNull() ?: return
        var committed = false
        try {
            val useAlpha = !forceOpaque && bitmap.hasAlpha()
            val format = if (useAlpha) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                Bitmap.CompressFormat.JPEG
            }
            val quality = if (useAlpha) WEBP_QUALITY else JPEG_QUALITY
            val encoded = editor.data.toFile().outputStream().buffered().use { output ->
                bitmap.compress(format, quality, output)
            }
            if (encoded) {
                editor.commit()
                committed = true
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            // Disk cache is best-effort; decode result is still valid in memory.
        } finally {
            if (!committed) {
                runCatching { editor.abort() }
            }
        }
    }

    companion object {
        const val DIRECTORY_NAME = "local-thumbnail-cache"
        const val CANONICAL_LOCAL_THUMBNAIL_SIZE = 384
        const val DEFAULT_MAX_SIZE_BYTES = 150L * 1024 * 1024
        private const val WARMUP_CAPACITY_RATIO = 0.85
        private const val JPEG_QUALITY = 82
        private const val WEBP_QUALITY = 85
    }
}
