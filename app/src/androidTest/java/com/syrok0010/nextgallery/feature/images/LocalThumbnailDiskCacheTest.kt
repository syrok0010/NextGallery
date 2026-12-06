package com.syrok0010.nextgallery.feature.images

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.size.Scale
import coil3.size.Size
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalThumbnailDiskCacheTest {
    @Test
    fun canonicalDiskCacheServesAllZoomTiersWithoutReopeningSource() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val cacheDir = File(context.cacheDir, "local-thumb-test-${System.nanoTime()}")
            val diskCache = LocalThumbnailDiskCache(cacheDir)
            val uri = insertTestJpeg(4000, 3000, "disk-cache-tiers.jpg")
            try {
                val request = LocalThumbnailRequest(
                    contentUri = uri.toString(),
                    cacheKey = "local-test-tiers-${System.nanoTime()}",
                    isVideo = false,
                    mimeType = "image/jpeg",
                )
                // First fetch: cold miss -> decodes canonical 384x384 and populates disk cache.
                val first = LocalThumbnailFetcher(
                    data = request,
                    options = Options(context, size = Size(384, 384), scale = Scale.FILL),
                    diskCache = diskCache,
                ).fetch() as ImageFetchResult
                val firstBitmap = (first.image as BitmapImage).bitmap
                try {
                    assertEquals(384, firstBitmap.width)
                    assertEquals(384, firstBitmap.height)
                } finally {
                    firstBitmap.recycle()
                }
                assertTrue(diskCache.contains(request.cacheKey))

                // Delete the original MediaStore entry so any subsequent hit MUST come from disk cache.
                context.contentResolver.delete(uri, null, null)

                for (sizePx in listOf(384, 192, 128)) {
                    val cached = LocalThumbnailFetcher(
                        data = request,
                        options = Options(context, size = Size(sizePx, sizePx), scale = Scale.FILL),
                        diskCache = diskCache,
                    ).fetch() as ImageFetchResult
                    val bitmap = (cached.image as BitmapImage).bitmap
                    try {
                        assertEquals(sizePx, bitmap.width)
                        assertEquals(sizePx, bitmap.height)
                    } finally {
                        bitmap.recycle()
                    }
                }
            } finally {
                runCatching { context.contentResolver.delete(uri, null, null) }
                cacheDir.deleteRecursively()
            }
        }

    @Test
    fun diskCacheHitBypassesBlockedColdDecodePermits() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val cacheDir = File(context.cacheDir, "local-thumb-bypass-${System.nanoTime()}")
            val diskCache = LocalThumbnailDiskCache(cacheDir)
            val cachedKey = "disk-cached-thumb"
            val seedBitmap = Bitmap.createBitmap(384, 384, Bitmap.Config.RGB_565).apply {
                eraseColor(Color.BLUE)
            }
            diskCache.put(cachedKey, seedBitmap, forceOpaque = true)
            seedBitmap.recycle()

            val permits = LocalMediaRequestInterceptor.PERMITS
            val entered = CountDownLatch(permits)
            val release = CountDownLatch(1)
            val memoryCache = MemoryCache.Builder().maxSizeBytes(4 * 1024 * 1024).build()
            val loader = ImageLoader
                .Builder(context)
                .components {
                    add(LocalMediaRequestInterceptor(memoryCache, diskCache))
                    add(
                        Fetcher.Factory<LocalThumbnailRequest> { data, options, _ ->
                            Fetcher {
                                if (data.cacheKey != cachedKey) {
                                    entered.countDown()
                                    check(release.await(10, TimeUnit.SECONDS))
                                }
                                val bmp = diskCache.decode(
                                    cacheKey = data.cacheKey,
                                    target = localThumbnailTargetSize(options.size),
                                    scale = options.scale,
                                ) ?: Bitmap.createBitmap(2, 2, Bitmap.Config.RGB_565)
                                ImageFetchResult(
                                    bmp.asImage(),
                                    isSampled = false,
                                    dataSource = DataSource.DISK,
                                )
                            }
                        },
                    )
                }.memoryCache { memoryCache }
                .build()

            val blocking = (1..permits).map { i ->
                async(Dispatchers.Default) {
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data(
                                LocalThumbnailRequest(
                                    "content://media/external/images/media/$i",
                                    "cold-$i",
                                ),
                            ).size(384, 384)
                            .build(),
                    )
                }
            }
            try {
                assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
                val hit = withTimeout(1_000) {
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data(
                                LocalThumbnailRequest(
                                    "content://media/external/images/media/999",
                                    cachedKey,
                                ),
                            ).size(384, 384)
                            .build(),
                    )
                }
                assertTrue(hit.image != null)
            } finally {
                release.countDown()
                blocking.forEach { it.cancel() }
                withTimeout(5_000) { blocking.forEach { it.join() } }
                loader.shutdown()
                cacheDir.deleteRecursively()
            }
        }

    @Test
    fun prewarmerPopulatesDiskCacheForLocalPhotos() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val cacheDir = File(context.cacheDir, "local-thumb-prewarm-${System.nanoTime()}")
            val diskCache = LocalThumbnailDiskCache(cacheDir)
            val uri = insertTestJpeg(1600, 1200, "prewarm-photo.jpg")
            try {
                val local = MediaAssetRef.LocalContent(
                    contentUri = uri.toString(),
                    modifiedAtEpochSeconds = 1_700_000_000L,
                    sizeBytes = 100L,
                )
                val item = MediaItem(
                    mediaId = MediaId("local:prewarm"),
                    dayId = 1,
                    displayName = "prewarm-photo.jpg",
                    mimeType = "image/jpeg",
                    width = 1600,
                    height = 1200,
                    etag = null,
                    livePhotoId = null,
                    auid = null,
                    buid = null,
                    sharedBy = null,
                    takenAtEpochSeconds = 1_700_000_000L,
                    isVideo = false,
                    videoDurationSeconds = null,
                    isFavorite = false,
                    isHidden = false,
                    assetRef = local,
                )
                val prewarmer = LocalThumbnailPrewarmer(
                    contentResolver = context.contentResolver,
                    diskCache = diskCache,
                    concurrency = LocalMediaConcurrency(),
                    initialDelayMillis = 0L,
                )
                prewarmer.warm(listOf(item))
                assertTrue(diskCache.contains(local.coilCacheKey()))
            } finally {
                context.contentResolver.delete(uri, null, null)
                cacheDir.deleteRecursively()
            }
        }

    @Test
    fun videoThumbnailIsCachedInDiskCacheAndServedAfterSourceRemoval() =
        runBlocking {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val context = instrumentation.targetContext
            val resolver = context.contentResolver
            val cacheDir = File(context.cacheDir, "local-thumb-video-${System.nanoTime()}")
            val diskCache = LocalThumbnailDiskCache(cacheDir)
            val uri = checkNotNull(
                resolver.insert(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, "cached-video.mp4")
                        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                        put(
                            MediaStore.Video.Media.RELATIVE_PATH,
                            Environment.DIRECTORY_MOVIES + "/local-thumb-test",
                        )
                        put(MediaStore.Video.Media.IS_PENDING, 1)
                    },
                ),
            )
            try {
                instrumentation.context.assets.open("local-video.mp4").use { input ->
                    resolver.openOutputStream(uri)!!.use { input.copyTo(it) }
                }
                resolver.update(
                    uri,
                    ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) },
                    null,
                    null,
                )
                val request = LocalThumbnailRequest(
                    contentUri = uri.toString(),
                    cacheKey = "local-video-${System.nanoTime()}",
                    isVideo = true,
                    mimeType = "video/mp4",
                )
                val first = LocalThumbnailFetcher(
                    data = request,
                    options = Options(context, size = Size(384, 384), scale = Scale.FILL),
                    diskCache = diskCache,
                ).fetch() as ImageFetchResult
                val firstBitmap = (first.image as BitmapImage).bitmap
                try {
                    assertTrue(firstBitmap.width > 0 && firstBitmap.height > 0)
                } finally {
                    firstBitmap.recycle()
                }
                assertTrue(diskCache.contains(request.cacheKey))

                resolver.delete(uri, null, null)

                val cached = LocalThumbnailFetcher(
                    data = request,
                    options = Options(context, size = Size(384, 384), scale = Scale.FILL),
                    diskCache = diskCache,
                ).fetch() as ImageFetchResult
                val cachedBitmap = (cached.image as BitmapImage).bitmap
                try {
                    assertTrue(cachedBitmap.width > 0 && cachedBitmap.height > 0)
                } finally {
                    cachedBitmap.recycle()
                }
            } finally {
                runCatching { resolver.delete(uri, null, null) }
                cacheDir.deleteRecursively()
            }
        }

    private fun insertTestJpeg(width: Int, height: Int, name: String): Uri {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint()
        for (i in 0 until 8) {
            paint.color = Color.rgb((i * 37) % 255, (i * 83) % 255, (i * 131) % 255)
            canvas.drawRect(
                i * width / 8f,
                0f,
                (i + 1) * width / 8f,
                height.toFloat(),
                paint,
            )
        }
        val uri = checkNotNull(
            resolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(
                        MediaStore.Images.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/local-thumb-test",
                    )
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                },
            ),
        )
        resolver.openOutputStream(uri)!!.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        bitmap.recycle()
        resolver.update(
            uri,
            ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            },
            null,
            null,
        )
        return uri
    }
}
