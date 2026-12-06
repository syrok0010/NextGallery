package com.syrok0010.nextgallery.feature.images

import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil3.ImageLoader
import coil3.intercept.Interceptor
import coil3.Uri
import coil3.asImage
import coil3.decode.DataSource
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalMediaRequestInterceptorTest {
    @Test
    fun cancelledBlockingOpensKeepTheirPermitsAndQueuedRequestsNeverOpen() =
        checkCancellation(blockInDecoder = false)

    @Test
    fun permitsCoverDecodingAsWellAsOpening() = checkCancellation(blockInDecoder = true)

    @Test
    fun memoryCacheHitBypassesBlockedPermits() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val permits = LocalMediaRequestInterceptor.PERMITS
        val entered = CountDownLatch(permits)
        val release = CountDownLatch(1)
        val memoryCache = MemoryCache.Builder().maxSizeBytes(4 * 1024 * 1024).build()
        val cacheDir = File(context.cacheDir, "interceptor-mem-test-${System.nanoTime()}").apply { mkdirs() }
        val diskCache = LocalThumbnailDiskCache(cacheDir)
        val cachedKey = "cached-local-thumb"
        memoryCache[MemoryCache.Key(cachedKey)] = MemoryCache.Value(
            Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).asImage(),
        )
        val loader = ImageLoader.Builder(context)
            .components {
                add(LocalMediaRequestInterceptor(memoryCache, diskCache))
                add(Fetcher.Factory<LocalThumbnailRequest> { _, options, _ ->
                    Fetcher {
                        entered.countDown()
                        check(release.await(10, TimeUnit.SECONDS)) { "Test did not release IO" }
                        SourceFetchResult(
                            source = ImageSource(Buffer().writeUtf8("x"), options.fileSystem),
                            mimeType = "image/test",
                            dataSource = DataSource.DISK,
                        )
                    }
                })
                add(Decoder.Factory { _, _, _ ->
                    Decoder {
                        DecodeResult(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImage(), false)
                    }
                })
            }
            .memoryCache { memoryCache }
            .build()

        val blocking = (1..permits).map { i ->
            async(Dispatchers.Default) {
                loader.execute(
                    ImageRequest.Builder(context)
                        .data(LocalThumbnailRequest("content://media/external/images/media/$i", "miss-$i"))
                        .memoryCacheKey("miss-$i")
                        .size(1, 1)
                        .build(),
                )
            }
        }
        try {
            assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
            // All permits are occupied by blocked disk opens; a memory-cache hit must not wait.
            val hit = withTimeout(1_000) {
                loader.execute(
                    ImageRequest.Builder(context)
                        .data(LocalThumbnailRequest("content://media/external/images/media/999", cachedKey))
                        .memoryCacheKey(cachedKey)
                        .size(2, 2)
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

    private fun checkCancellation(blockInDecoder: Boolean) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val permits = LocalMediaRequestInterceptor.PERMITS
        val entered = CountDownLatch(permits)
        val release = CountDownLatch(1)
        val opens = AtomicInteger()
        val blocks = AtomicInteger()
        val queuedCount = 30
        // Counts requests that reached the permit gate; the interceptor added first runs first.
        val arrived = CountDownLatch(permits + queuedCount)
        fun block() {
            blocks.incrementAndGet()
            entered.countDown()
            check(release.await(10, TimeUnit.SECONDS)) { "Test did not release blocking IO" }
        }
        val memoryCache = MemoryCache.Builder().maxSizeBytes(1024 * 1024).build()
        val cacheDir = File(context.cacheDir, "interceptor-cancel-test-${System.nanoTime()}").apply { mkdirs() }
        val diskCache = LocalThumbnailDiskCache(cacheDir)
        val loader = ImageLoader.Builder(context)
            .components {
                add(Interceptor { chain -> arrived.countDown(); chain.proceed() })
                add(LocalMediaRequestInterceptor(memoryCache, diskCache))
                add(Fetcher.Factory<Uri> { _, options, _ ->
                    Fetcher {
                        opens.incrementAndGet()
                        if (!blockInDecoder) block()
                        SourceFetchResult(
                            source = ImageSource(Buffer().writeUtf8("fixture"), options.fileSystem),
                            mimeType = "image/test",
                            dataSource = DataSource.DISK,
                        )
                    }
                })
                add(Decoder.Factory { _, _, _ ->
                    Decoder {
                        if (blockInDecoder) block()
                        DecodeResult(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImage(), false)
                    }
                })
            }
            .memoryCache { memoryCache }
            .build()
        fun request(id: Int) = ImageRequest.Builder(context)
            .data("content://media/external/images/media/$id")
            .size(1, 1)
            .build()
        val first = (1..permits).map { async(Dispatchers.Default) { loader.execute(request(it)) } }
        try {
            assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
            first.forEach { it.cancel() }
            val queued = (permits + 1..permits + queuedCount).map {
                async(Dispatchers.Default) { loader.execute(request(it)) }
            }
            try {
                assertTrue(withContext(Dispatchers.IO) { arrived.await(5, TimeUnit.SECONDS) })
                // Every queued request is at the gate now. One let through would open its file within
                // this window; the check can only miss such a bug, never fail a correct gate.
                delay(200)
                assertEquals("Cancelled blocking work must still occupy every permit", permits, opens.get())
                assertEquals(permits, blocks.get())
                queued.forEach { it.cancel() }
            } finally {
                queued.forEach { it.cancel() }
                release.countDown()
                withTimeout(5_000) { queued.forEach { it.join() } }
            }
            withTimeout(5_000) { first.forEach { it.join() } }
            assertEquals("Cancelled queued requests must never open a file", permits, opens.get())
            withTimeout(5_000) { loader.execute(request(permits + queuedCount + 1)) }
            assertEquals("Permits must be reusable after cleanup", permits + 1, opens.get())
        } finally {
            release.countDown()
            first.forEach { it.cancel() }
            loader.shutdown()
            cacheDir.deleteRecursively()
        }
    }
}
