package com.syrok0010.nextgallery.feature.images

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.util.Size
import coil3.disk.DiskCache
import java.io.File
import kotlinx.coroutines.CancellationException
import okio.Path.Companion.toOkioPath

/**
 * Bounded LRU disk cache for local media thumbnails backed by Coil's [DiskCache].
 *
 * Stores one canonical thumbnail ([canonicalSizePx], sized to the device's 3-column grid) per
 * local copy + modified timestamp. All grid tiers up to [canonicalSizePx] (`Days3`, `Days4`,
 * `Months7`, `Months12`) decode from this single compact cached file instead of re-opening
 * multi-megabyte originals or invoking MediaProvider IPC. Larger `Days2` tiles bypass this cache
 * and decode directly into RAM.
 */
internal class LocalThumbnailDiskCache(
    directory: File,
    val canonicalSizePx: Int = LocalThumbnailSizes.Default.canonicalPx,
    maxSizeBytes: Long = DEFAULT_MAX_SIZE_BYTES,
) {
    private val diskCache: DiskCache = DiskCache
        .Builder()
        .directory(directory.toOkioPath())
        .maxSizeBytes(maxSizeBytes)
        .build()

    // Stored alongside (not inside) Coil's DiskCache directory so it never interferes with
    // DiskLruCache's journal yet still gets cleared whenever Android clears cacheDir.
    private val prewarmMarker = File(
        directory.parentFile ?: directory,
        "${directory.name}-prewarm-v1-$canonicalSizePx.done",
    )

    fun isPrewarmCompleted(): Boolean = prewarmMarker.isFile

    fun markPrewarmCompleted() {
        runCatching {
            prewarmMarker.parentFile?.mkdirs()
            prewarmMarker.createNewFile()
        }
    }

    fun supports(target: Size): Boolean =
        target.width <= canonicalSizePx && target.height <= canonicalSizePx

    fun contains(cacheKey: String): Boolean =
        runCatching {
            diskCache.openSnapshot(entryKey(cacheKey))?.use { true } ?: false
        }.getOrDefault(false)

    fun isNearCapacity(): Boolean =
        runCatching {
            diskCache.size >= (diskCache.maxSize * WARMUP_CAPACITY_RATIO).toLong()
        }.getOrDefault(true)

    fun decode(cacheKey: String, target: Size): Bitmap? {
        val key = entryKey(cacheKey)
        val snapshot = runCatching { diskCache.openSnapshot(key) }.getOrNull() ?: return null
        return try {
            snapshot.use { snap ->
                val file = snap.data.toFile()
                if (target.width >= canonicalSizePx && target.height >= canonicalSizePx) {
                    // Cached file is already oriented and cropped to <= canonicalSizePx;
                    // BitmapFactory decodes directly into RGB_565 (or ARGB_8888 when alpha exists).
                    BitmapFactory.decodeFile(
                        file.path,
                        BitmapFactory.Options().apply {
                            inPreferredConfig = Bitmap.Config.RGB_565
                        },
                    )
                } else {
                    decodeThumbnailBitmap(ImageDecoder.createSource(file), target)
                }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            runCatching { diskCache.remove(key) }
            null
        }
    }

    fun put(cacheKey: String, bitmap: Bitmap, forceOpaque: Boolean = false) {
        if (bitmap.isRecycled || bitmap.config == Bitmap.Config.HARDWARE) return
        val editor = runCatching { diskCache.openEditor(entryKey(cacheKey)) }.getOrNull() ?: return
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

    /** Namespaces entries by canonical size so screen resolution switches never serve undersized files. */
    private fun entryKey(cacheKey: String): String = "v1-$canonicalSizePx:$cacheKey"

    companion object {
        const val DIRECTORY_NAME = "local-thumbnail-cache"
        const val DEFAULT_MAX_SIZE_BYTES = 150L * 1024 * 1024
        private const val WARMUP_CAPACITY_RATIO = 0.85
        private const val JPEG_QUALITY = 82
        private const val WEBP_QUALITY = 85
    }
}
