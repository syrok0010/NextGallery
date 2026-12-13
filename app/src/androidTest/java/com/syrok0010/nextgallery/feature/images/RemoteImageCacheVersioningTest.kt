package com.syrok0010.nextgallery.feature.images

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.SuccessResult
import coil3.request.allowHardware
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.network.loopbackServer
import com.syrok0010.nextgallery.core.network.origin
import com.syrok0010.nextgallery.core.session.AccountCredentials
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RemoteImageCacheVersioningTest {
    @Test
    fun etagChangeRefreshesOriginalAcrossMemoryAndRestartedDiskCache() =
        runBlocking {
            verifyEtagRefresh(
                purpose = MediaImagePurpose.Original,
                isVideo = false,
            )
        }

    @Test
    fun etagChangeRefreshesVideoDetailPreviewAcrossMemoryAndRestartedDiskCache() =
        runBlocking {
            verifyEtagRefresh(
                purpose = MediaImagePurpose.DetailPreview,
                isVideo = true,
            )
        }

    @Test
    fun missingEtagBypassesMemoryAndDiskCacheForFreshBytes() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val diskDir = File(context.cacheDir, "remote-no-etag-${System.nanoTime()}")
            val currentBody = AtomicReference(solidPng(Color.RED))
            val networkHits = AtomicInteger(0)

            loopbackServer {
                networkHits.incrementAndGet()
                MockResponse
                    .Builder()
                    .code(200)
                    .addHeader("Content-Type", "image/png")
                    .body(Buffer().write(currentBody.get()))
                    .build()
            }.use { server ->
                val credentials = credentialsFor(server)
                val item = remoteMediaItem(fileId = 42, etag = null, isVideo = false)

                try {
                    newImageLoader(context, diskDir).let { loader ->
                        try {
                            val first =
                                executeRemote(
                                    loader,
                                    context,
                                    item,
                                    credentials,
                                    MediaImagePurpose.Original,
                                )
                            assertEquals(DataSource.NETWORK, first.dataSource)
                            assertEquals(Color.RED, first.topLeftPixel())
                            assertEquals(1, networkHits.get())

                            currentBody.set(solidPng(Color.BLUE))
                            val second =
                                executeRemote(
                                    loader,
                                    context,
                                    item,
                                    credentials,
                                    MediaImagePurpose.Original,
                                )
                            assertEquals(DataSource.NETWORK, second.dataSource)
                            assertEquals(Color.BLUE, second.topLeftPixel())
                            assertEquals(2, networkHits.get())
                        } finally {
                            loader.shutdown()
                        }
                    }

                    // Simulated process restart: fresh MemoryCache on the same DiskCache directory.
                    currentBody.set(solidPng(Color.GREEN))
                    newImageLoader(context, diskDir).let { restartedLoader ->
                        try {
                            val third = executeRemote(
                                restartedLoader,
                                context,
                                item,
                                credentials,
                                MediaImagePurpose.Original,
                            )
                            assertEquals(DataSource.NETWORK, third.dataSource)
                            assertEquals(Color.GREEN, third.topLeftPixel())
                            assertEquals(3, networkHits.get())
                        } finally {
                            restartedLoader.shutdown()
                        }
                    }
                } finally {
                    diskDir.deleteRecursively()
                }
            }
        }

    @Test
    fun localFirstFallbackAppliesRemoteEtagCachePolicy() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val credentials = AccountCredentials(
            serverUrl = "https://cloud.example.com/",
            loginName = "alice",
            appPassword = "super-secret-password",
            userId = "alice",
        )
        val local = MediaAssetRef.LocalContent(
            contentUri = "content://media/external/images/media/42",
            modifiedAtEpochSeconds = 1_700_000_000,
            sizeBytes = 1024,
        )
        val sizes = LocalThumbnailSizes.forContext(context)

        val itemE1 = mediaItem(
            assetRef = MediaAssetRef.LocalFirst(local, MediaAssetRef.MemoriesFile(42)),
            etag = "e1",
            isVideo = false,
        )
        val itemE2 = itemE1.copy(etag = "e2")
        val itemNoEtag = itemE1.copy(etag = null)

        val planE1 = mediaImageRequestPlan(
            context = context,
            item = itemE1,
            credentials = credentials,
            purpose = MediaImagePurpose.Original,
            thumbnailSizes = sizes,
            memoryCache = null,
        )
        val planE2 = mediaImageRequestPlan(
            context = context,
            item = itemE2,
            credentials = credentials,
            purpose = MediaImagePurpose.Original,
            thumbnailSizes = sizes,
            memoryCache = null,
        )
        val planNoEtag = mediaImageRequestPlan(
            context = context,
            item = itemNoEtag,
            credentials = credentials,
            purpose = MediaImagePurpose.Original,
            thumbnailSizes = sizes,
            memoryCache = null,
        )

        val fallbackE1 = requireNotNull(planE1.fallback)
        val fallbackE2 = requireNotNull(planE2.fallback)
        val fallbackNoEtag = requireNotNull(planNoEtag.fallback)

        assertEquals(fallbackE1.memoryCacheKey, fallbackE1.diskCacheKey)
        assertNotEquals(fallbackE1.memoryCacheKey, fallbackE2.memoryCacheKey)
        assertNotEquals(fallbackE1.diskCacheKey, fallbackE2.diskCacheKey)
        assertEquals(CachePolicy.ENABLED, fallbackE1.memoryCachePolicy)
        assertEquals(CachePolicy.ENABLED, fallbackE1.diskCachePolicy)
        assertFalse(requireNotNull(fallbackE1.memoryCacheKey).contains(credentials.appPassword))
        assertFalse(requireNotNull(fallbackE1.memoryCacheKey).contains(credentials.loginName))

        assertNull(fallbackNoEtag.memoryCacheKey)
        assertNull(fallbackNoEtag.diskCacheKey)
        assertEquals(CachePolicy.DISABLED, fallbackNoEtag.memoryCachePolicy)
        assertEquals(CachePolicy.DISABLED, fallbackNoEtag.diskCachePolicy)
    }

    private suspend fun verifyEtagRefresh(purpose: MediaImagePurpose, isVideo: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val diskDir = File(context.cacheDir, "remote-etag-${purpose.name}-${System.nanoTime()}")
        val currentBody = AtomicReference(solidPng(Color.RED))
        val networkHits = AtomicInteger(0)

        loopbackServer {
            networkHits.incrementAndGet()
            MockResponse
                .Builder()
                .code(200)
                .addHeader("Content-Type", "image/png")
                .body(Buffer().write(currentBody.get()))
                .build()
        }.use { server ->
            val credentials = credentialsFor(server)
            val itemE1 = remoteMediaItem(fileId = 42, etag = "e1", isVideo = isVideo)
            val itemE2 = itemE1.copy(etag = "e2")

            try {
                newImageLoader(context, diskDir).let { loader ->
                    try {
                        val firstE1 = executeRemote(loader, context, itemE1, credentials, purpose)
                        assertEquals(DataSource.NETWORK, firstE1.dataSource)
                        assertEquals(Color.RED, firstE1.topLeftPixel())
                        assertEquals(1, networkHits.get())

                        val memoryHitE1 =
                            executeRemote(loader, context, itemE1, credentials, purpose)
                        assertEquals(DataSource.MEMORY_CACHE, memoryHitE1.dataSource)
                        assertEquals(Color.RED, memoryHitE1.topLeftPixel())
                        assertEquals(1, networkHits.get())
                    } finally {
                        loader.shutdown()
                    }
                }

                // Simulated process restart with E1 still current: disk cache hit without network.
                newImageLoader(context, diskDir).let { restartedLoader ->
                    try {
                        val diskHitE1 =
                            executeRemote(restartedLoader, context, itemE1, credentials, purpose)
                        assertEquals(DataSource.DISK, diskHitE1.dataSource)
                        assertEquals(Color.RED, diskHitE1.topLeftPixel())
                        assertEquals(1, networkHits.get())

                        // Server file is replaced in-place with the same fileId and new etag E2.
                        currentBody.set(solidPng(Color.BLUE))
                        val refreshedE2 =
                            executeRemote(restartedLoader, context, itemE2, credentials, purpose)
                        assertEquals(DataSource.NETWORK, refreshedE2.dataSource)
                        assertEquals(Color.BLUE, refreshedE2.topLeftPixel())
                        assertEquals(2, networkHits.get())
                    } finally {
                        restartedLoader.shutdown()
                    }
                }

                // Simulated second process restart: E2 is served from disk cache, not stale E1.
                newImageLoader(context, diskDir).let { restartedAfterRefresh ->
                    try {
                        val diskHitE2 = executeRemote(
                            restartedAfterRefresh,
                            context,
                            itemE2,
                            credentials,
                            purpose,
                        )
                        assertEquals(DataSource.DISK, diskHitE2.dataSource)
                        assertEquals(Color.BLUE, diskHitE2.topLeftPixel())
                        assertEquals(2, networkHits.get())
                    } finally {
                        restartedAfterRefresh.shutdown()
                    }
                }
            } finally {
                diskDir.deleteRecursively()
            }
        }
    }

    private suspend fun executeRemote(
        imageLoader: ImageLoader,
        context: android.content.Context,
        item: MediaItem,
        credentials: AccountCredentials,
        purpose: MediaImagePurpose,
    ): SuccessResult {
        val plan = mediaImageRequestPlan(
            context = context,
            item = item,
            credentials = credentials,
            purpose = purpose,
            thumbnailSizes = LocalThumbnailSizes.forContext(context),
            memoryCache = imageLoader.memoryCache,
        )
        return when (val result = imageLoader.execute(plan.primary)) {
            is SuccessResult -> result

            is ErrorResult -> throw AssertionError(
                "Expected image load success for ${plan.primary.data}",
                result.throwable,
            )
        }
    }

    private fun newImageLoader(context: android.content.Context, diskDir: File): ImageLoader =
        ImageLoader
            .Builder(context)
            .allowHardware(false)
            .memoryCache { MemoryCache.Builder().maxSizeBytes(4 * 1024 * 1024).build() }
            .diskCache {
                DiskCache
                    .Builder()
                    .directory(diskDir.toOkioPath())
                    .maxSizeBytes(4 * 1024 * 1024)
                    .build()
            }.build()

    private fun SuccessResult.topLeftPixel(): Int = (image as BitmapImage).bitmap.getPixel(0, 0)

    private fun solidPng(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        return ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            bitmap.recycle()
            output.toByteArray()
        }
    }

    private fun credentialsFor(server: MockWebServer): AccountCredentials =
        AccountCredentials(
            serverUrl = server.origin,
            loginName = "user",
            appPassword = "secret",
            userId = "user",
        )

    private fun remoteMediaItem(fileId: Long, etag: String?, isVideo: Boolean): MediaItem =
        mediaItem(
            assetRef = MediaAssetRef.MemoriesFile(fileId),
            etag = etag,
            isVideo = isVideo,
        )

    private fun mediaItem(assetRef: MediaAssetRef, etag: String?, isVideo: Boolean): MediaItem =
        MediaItem(
            mediaId = MediaId("remote:42"),
            dayId = 1,
            displayName = if (isVideo) "clip.mp4" else "photo.png",
            mimeType = if (isVideo) "video/mp4" else "image/png",
            width = 4,
            height = 4,
            etag = etag,
            livePhotoId = null,
            auid = null,
            buid = null,
            sharedBy = null,
            takenAtEpochSeconds = null,
            isVideo = isVideo,
            videoDurationSeconds = if (isVideo) 10 else null,
            isFavorite = false,
            isHidden = false,
            assetRef = assetRef,
        )
}
