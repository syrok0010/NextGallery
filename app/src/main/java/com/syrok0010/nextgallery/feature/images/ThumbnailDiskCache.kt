package com.syrok0010.nextgallery.feature.images

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.util.Size
import coil3.disk.DiskCache
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import okio.Path.Companion.toOkioPath

/**
 * Bounded LRU disk cache for media thumbnails backed by Coil's [DiskCache].
 *
 * Instantiated separately for local and remote thumbnails so both share one storage and eviction
 * implementation while keeping independent LRU budgets (local scroll/prewarm cannot evict
 * network-fetched remote previews).
 */
internal class ThumbnailDiskCache(
    directory: File,
    val canonicalSizePx: Int = LocalThumbnailSizes.Default.canonicalPx,
    maxSizeBytes: Long = DEFAULT_LOCAL_MAX_SIZE_BYTES,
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

    fun openSnapshot(cacheKey: String): DiskCache.Snapshot? =
        runCatching { diskCache.openSnapshot(entryKey(cacheKey)) }.getOrNull()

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

    fun putBytes(cacheKey: String, bytes: ByteArray): Boolean =
        writeEntry(cacheKey) { output ->
            output.write(bytes)
            true
        }

    fun putBitmap(cacheKey: String, bitmap: Bitmap, forceOpaque: Boolean = false) {
        if (bitmap.isRecycled || bitmap.config == Bitmap.Config.HARDWARE) return
        val useAlpha = !forceOpaque && bitmap.hasAlpha()
        val format = if (useAlpha) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            Bitmap.CompressFormat.JPEG
        }
        val quality = if (useAlpha) WEBP_QUALITY else JPEG_QUALITY
        writeEntry(cacheKey) { output -> bitmap.compress(format, quality, output) }
    }

    private inline fun writeEntry(cacheKey: String, write: (OutputStream) -> Boolean): Boolean {
        val editor = runCatching { diskCache.openEditor(entryKey(cacheKey)) }.getOrNull()
            ?: return false
        var committed = false
        try {
            val written = editor.data.toFile().outputStream().buffered().use(write)
            if (written) {
                editor.commit()
                committed = true
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            // Disk cache is best-effort; callers can still use decoded bitmaps or retry later.
        } finally {
            if (!committed) {
                runCatching { editor.abort() }
            }
        }
        return committed
    }

    /** Namespaces entries by canonical size so screen resolution switches never serve undersized files. */
    private fun entryKey(cacheKey: String): String = "v1-$canonicalSizePx:$cacheKey"

    companion object {
        const val LOCAL_DIRECTORY_NAME = "local-thumbnail-cache"
        const val REMOTE_DIRECTORY_NAME = "remote-thumbnail-cache"
        const val DEFAULT_LOCAL_MAX_SIZE_BYTES = 150L * 1024 * 1024
        const val DEFAULT_REMOTE_MAX_SIZE_BYTES = 200L * 1024 * 1024
        private const val WARMUP_CAPACITY_RATIO = 0.85
        private const val JPEG_QUALITY = 82
        private const val WEBP_QUALITY = 85
    }
}
