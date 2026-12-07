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
import coil3.size.Dimension
import coil3.size.Scale
import coil3.size.Size
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.session.AccountCredentials
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThumbnailDiskCacheTest {
    @Test
    fun canonicalDiskCacheServesAllZoomTiersWithoutReopeningSource() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val cacheDir = File(context.cacheDir, "local-thumb-test-${System.nanoTime()}")
            val diskCache = ThumbnailDiskCache(cacheDir)
            val uri = insertTestJpeg(4000, 3000, "disk-cache-tiers.jpg")
            try {
                val request = LocalThumbnailRequest(
                    contentUri = uri.toString(),
                    cacheKey = "local-test-tiers-${System.nanoTime()}",
                    isVideo = false,
                )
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

                // Larger Days2 request bypasses the 384px canonical disk cache and decodes directly.
                val large = LocalThumbnailFetcher(
                    data = request,
                    options = Options(context, size = Size(576, 576), scale = Scale.FILL),
                    diskCache = diskCache,
                ).fetch() as ImageFetchResult
                val largeBitmap = (large.image as BitmapImage).bitmap
                try {
                    assertEquals(576, largeBitmap.width)
                    assertEquals(576, largeBitmap.height)
                } finally {
                    largeBitmap.recycle()
                }

                context.contentResolver.delete(uri, null, null)

                for (sizePx in listOf(384, 192, 96)) {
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
            val diskCache = ThumbnailDiskCache(cacheDir)
            val cachedKey = "disk-cached-thumb"
            val seedBitmap = Bitmap.createBitmap(384, 384, Bitmap.Config.RGB_565).apply {
                eraseColor(Color.BLUE)
            }
            diskCache.putBitmap(cachedKey, seedBitmap, forceOpaque = true)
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
    fun videoThumbnailIsCachedInDiskCacheAndServedAfterSourceRemoval() =
        runBlocking {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val context = instrumentation.targetContext
            val resolver = context.contentResolver
            val cacheDir = File(context.cacheDir, "local-thumb-video-${System.nanoTime()}")
            val diskCache = ThumbnailDiskCache(cacheDir)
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

    @Test
    fun prewarmerRunsOnceUntilCompletedAndSkipsSubsequentSessions() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val testRoot = File(context.cacheDir, "local-thumb-prewarm-${System.nanoTime()}")
            val cacheDir = File(testRoot, "cache")
            val diskCache = ThumbnailDiskCache(cacheDir)
            val memoryCache = MemoryCache.Builder().maxSizeBytes(4 * 1024 * 1024).build()
            val loader = ImageLoader
                .Builder(context)
                .components {
                    add(LocalMediaRequestInterceptor(memoryCache, diskCache))
                    add(LocalThumbnailFetcher.Factory(diskCache))
                }.memoryCache { memoryCache }
                .build()
            val requestFactory = MediaImageRequestFactory(
                context = context,
                credentials = AccountCredentials("http://127.0.0.1:9", "u", "p", "u"),
                memoryCache = { loader.memoryCache },
                thumbnailSizes = LocalThumbnailSizes.Default,
            )
            val firstUri = insertTestJpeg(1600, 1200, "prewarm-photo-1.jpg")
            val secondUri = insertTestJpeg(1600, 1200, "prewarm-photo-2.jpg")
            try {
                val firstLocal = MediaAssetRef.LocalContent(
                    contentUri = firstUri.toString(),
                    modifiedAtEpochSeconds = 1_700_000_000L,
                    sizeBytes = 100L,
                )
                val secondLocal = MediaAssetRef.LocalContent(
                    contentUri = secondUri.toString(),
                    modifiedAtEpochSeconds = 1_700_000_001L,
                    sizeBytes = 100L,
                )
                fun itemFor(id: String, local: MediaAssetRef.LocalContent) =
                    MediaItem(
                        mediaId = MediaId(id),
                        dayId = 1,
                        displayName = "$id.jpg",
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
                    diskCache = diskCache,
                    requestFactory = requestFactory,
                    imageLoader = loader,
                )
                assertFalse(diskCache.isPrewarmCompleted())
                assertTrue(prewarmer.warm(listOf(itemFor("local:prewarm-1", firstLocal))))
                assertTrue(diskCache.contains(firstLocal.coilCacheKey()))
                assertTrue(diskCache.isPrewarmCompleted())
                assertEquals(0L, memoryCache.size)

                // A fresh prewarmer (simulating next app launch) sees the marker and does no work.
                val nextLaunchPrewarmer = LocalThumbnailPrewarmer(
                    diskCache = diskCache,
                    requestFactory = requestFactory,
                    imageLoader = loader,
                )
                assertTrue(
                    nextLaunchPrewarmer.warm(listOf(itemFor("local:prewarm-2", secondLocal))),
                )
                assertFalse(diskCache.contains(secondLocal.coilCacheKey()))
            } finally {
                loader.shutdown()
                context.contentResolver.delete(firstUri, null, null)
                context.contentResolver.delete(secondUri, null, null)
                testRoot.deleteRecursively()
            }
        }

    @Test
    fun remoteBytesPersistAcrossReopenAndReindexingInvalidatesKey() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cacheDir = File(context.cacheDir, "remote-thumb-test-${System.nanoTime()}")
        try {
            val oldKey = ThumbnailKey(
                fileId = 42L,
                width = DEFAULT_THUMBNAIL_SIZE,
                height = DEFAULT_THUMBNAIL_SIZE,
                etag = "etag-42",
                indexedAtEpochSeconds = 100L,
            )
            val reindexedKey = oldKey.copy(indexedAtEpochSeconds = 200L)
            val cache = ThumbnailDiskCache(
                directory = cacheDir,
                canonicalSizePx = DEFAULT_THUMBNAIL_SIZE,
                maxSizeBytes = ThumbnailDiskCache.DEFAULT_REMOTE_MAX_SIZE_BYTES,
            )
            assertTrue(cache.putBytes(oldKey.coilMemoryCacheKey(), byteArrayOf(1, 2, 3)))
            assertTrue(cache.contains(oldKey.coilMemoryCacheKey()))

            // A fresh instance models restoring the persisted LRU cache after app restart.
            val reopened = ThumbnailDiskCache(
                directory = cacheDir,
                canonicalSizePx = DEFAULT_THUMBNAIL_SIZE,
                maxSizeBytes = ThumbnailDiskCache.DEFAULT_REMOTE_MAX_SIZE_BYTES,
            )
            assertTrue(reopened.contains(oldKey.coilMemoryCacheKey()))
            assertFalse(reopened.contains(reindexedKey.coilMemoryCacheKey()))

            assertTrue(reopened.putBytes(reindexedKey.coilMemoryCacheKey(), byteArrayOf(4, 5)))
            reopened.openSnapshot(reindexedKey.coilMemoryCacheKey())!!.use { snapshot ->
                assertArrayEquals(byteArrayOf(4, 5), snapshot.data.toFile().readBytes())
            }
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun remoteGridRequestsDecodeToScreenTileSizesWithDistinctMemoryKeys() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val credentials =
                AccountCredentials("https://cloud.example.com", "user", "pass", "user")
            val item = MediaItem(
                mediaId = MediaId("remote-42"),
                dayId = 20_000,
                displayName = "IMG_0042.jpg",
                mimeType = "image/jpeg",
                width = 4000,
                height = 3000,
                etag = "etag-42",
                livePhotoId = null,
                auid = null,
                buid = null,
                sharedBy = null,
                takenAtEpochSeconds = 1_700_000_000L,
                isVideo = false,
                videoDurationSeconds = null,
                isFavorite = false,
                isHidden = false,
                assetRef = MediaAssetRef.MemoriesFile(photoFileId = 42L),
                indexedAtEpochSeconds = 100L,
            )
            val fhdSizes = LocalThumbnailSizes.fromPortraitWidth(1080)
            val qhdSizes = LocalThumbnailSizes.fromPortraitWidth(1440)

            val fhdLarge = mediaImageRequestPlan(
                context = context,
                item = item,
                credentials = credentials,
                purpose = MediaImagePurpose.LargeTimelineThumbnail,
                thumbnailSizes = fhdSizes,
                memoryCache = null,
            ).primary
            val fhdTimeline = mediaImageRequestPlan(
                context = context,
                item = item,
                credentials = credentials,
                purpose = MediaImagePurpose.TimelineThumbnail,
                thumbnailSizes = fhdSizes,
                memoryCache = null,
            ).primary
            val fhdCompact = mediaImageRequestPlan(
                context = context,
                item = item,
                credentials = credentials,
                purpose = MediaImagePurpose.CompactTimelineThumbnail,
                thumbnailSizes = fhdSizes,
                memoryCache = null,
            ).primary
            val fhdDense = mediaImageRequestPlan(
                context = context,
                item = item,
                credentials = credentials,
                purpose = MediaImagePurpose.DenseTimelineThumbnail,
                thumbnailSizes = fhdSizes,
                memoryCache = null,
            ).primary

            assertEquals(Size(Dimension(576), Dimension(576)), fhdLarge.sizeResolver.size())
            assertEquals(Size(Dimension(384), Dimension(384)), fhdTimeline.sizeResolver.size())
            assertEquals(Size(Dimension(192), Dimension(192)), fhdCompact.sizeResolver.size())
            assertEquals(Size(Dimension(96), Dimension(96)), fhdDense.sizeResolver.size())
            assertNotEquals(fhdLarge.memoryCacheKey, fhdTimeline.memoryCacheKey)
            assertEquals(fhdTimeline.memoryCacheKey, fhdLarge.placeholderMemoryCacheKey?.key)

            val qhdLarge = mediaImageRequestPlan(
                context = context,
                item = item,
                credentials = credentials,
                purpose = MediaImagePurpose.LargeTimelineThumbnail,
                thumbnailSizes = qhdSizes,
                memoryCache = null,
            ).primary
            val qhdTimeline = mediaImageRequestPlan(
                context = context,
                item = item,
                credentials = credentials,
                purpose = MediaImagePurpose.TimelineThumbnail,
                thumbnailSizes = qhdSizes,
                memoryCache = null,
            ).primary
            assertEquals(Size(Dimension(768), Dimension(768)), qhdLarge.sizeResolver.size())
            assertEquals(Size(Dimension(512), Dimension(512)), qhdTimeline.sizeResolver.size())
        }

    @Test
    fun remoteViewerPhotoUsesCached1024WithoutDetailPreviewUrl() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val credentials =
                AccountCredentials("https://cloud.example.com", "user", "pass", "user")
            val photoItem = MediaItem(
                mediaId = MediaId("remote-42"),
                dayId = 20_000,
                displayName = "IMG_0042.jpg",
                mimeType = "image/jpeg",
                width = 4000,
                height = 3000,
                etag = "etag-42",
                livePhotoId = null,
                auid = null,
                buid = null,
                sharedBy = null,
                takenAtEpochSeconds = 1_700_000_000L,
                isVideo = false,
                videoDurationSeconds = null,
                isFavorite = false,
                isHidden = false,
                assetRef = MediaAssetRef.MemoriesFile(photoFileId = 42L),
                indexedAtEpochSeconds = 100L,
            )
            val sizes = LocalThumbnailSizes.fromPortraitWidth(1440)

            val photoDetailPlan = mediaImageRequestPlan(
                context = context,
                item = photoItem,
                credentials = credentials,
                purpose = MediaImagePurpose.DetailPreview,
                thumbnailSizes = sizes,
                memoryCache = null,
            )
            val detailData = photoDetailPlan.primary.data as ThumbnailRequest
            assertEquals(DEFAULT_THUMBNAIL_SIZE, detailData.key.width)
            assertEquals(DEFAULT_THUMBNAIL_SIZE, detailData.key.height)
            assertEquals(Size.ORIGINAL, photoDetailPlan.primary.sizeResolver.size())
            assertEquals(null, photoDetailPlan.preview)

            val photoOriginalPlan = mediaImageRequestPlan(
                context = context,
                item = photoItem,
                credentials = credentials,
                purpose = MediaImagePurpose.Original,
                thumbnailSizes = sizes,
                memoryCache = null,
            )
            assertEquals(
                "https://cloud.example.com/apps/memories/api/stream/42",
                photoOriginalPlan.primary.data,
            )
            assertEquals(
                photoDetailPlan.primary.memoryCacheKey,
                photoOriginalPlan.primary.placeholderMemoryCacheKey?.key,
            )

            val videoDetailPlan = mediaImageRequestPlan(
                context = context,
                item = photoItem.copy(
                    mediaId = MediaId("remote-43"),
                    displayName = "VID_0043.mp4",
                    mimeType = "video/mp4",
                    isVideo = true,
                    assetRef = MediaAssetRef.MemoriesFile(photoFileId = 43L),
                ),
                credentials = credentials,
                purpose = MediaImagePurpose.DetailPreview,
                thumbnailSizes = sizes,
                memoryCache = null,
            )
            assertEquals(
                "https://cloud.example.com/apps/memories/api/image/preview/43?x=1600&y=1600&a=1",
                videoDetailPlan.primary.data,
            )
            assertTrue(videoDetailPlan.preview?.data is ThumbnailRequest)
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
            ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) },
            null,
            null,
        )
        return uri
    }
}
