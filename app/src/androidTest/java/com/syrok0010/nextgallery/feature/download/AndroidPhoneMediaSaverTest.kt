package com.syrok0010.nextgallery.feature.download

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import androidx.core.os.bundleOf
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Buffer
import okio.Sink
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidPhoneMediaSaverTest {
    private val resolver = InstrumentationRegistry
        .getInstrumentation()
        .targetContext.contentResolver
    private val saver = AndroidPhoneMediaSaver(resolver)
    private val name = "download-${UUID.randomUUID()}.png"
    private val request = DownloadMediaRequest(
        DownloadDisplayName.sanitize(name),
        "image/png",
        DownloadMediaKind.Image,
        null,
    )
    private val bytes = ByteArrayOutputStream()
        .apply {
            Bitmap
                .createBitmap(
                    4,
                    4,
                    Bitmap.Config.ARGB_8888,
                ).compress(Bitmap.CompressFormat.PNG, 100, this)
        }.toByteArray()

    private fun writeImage(sink: Sink) = sink.write(Buffer().write(bytes), bytes.size.toLong())

    @Test fun publishesReadableCanonicalUri() =
        runBlocking {
            var saved: Uri? = null
            try {
                saver.save(request, { saved = Uri.parse(it) }, ::writeImage)
                val uri = checkNotNull(saved)
                assertTrue(
                    uri.toString().startsWith("${MediaStore.Images.Media.EXTERNAL_CONTENT_URI}/"),
                )
                assertArrayEquals(bytes, resolver.openInputStream(uri)!!.use { it.readBytes() })
                assertEquals(listOf(0), pendingFlags())
            } finally {
                saved?.let { resolver.delete(it, null, null) }
            }
        }

    @Test fun rejectedLinkRemovesPublishedCopy() =
        runBlocking {
            val rejected = IllegalStateException("Conflict")
            val result = runCatching { saver.save(request, { throw rejected }, ::writeImage) }
            assertEquals(rejected, result.exceptionOrNull())
            assertTrue(pendingFlags().isEmpty())
        }

    @Test fun cancellationRemovesPendingRow() =
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val download = async {
                saver.save(request, { error("Unexpected publication") }) {
                    writeImage(it)
                    started.complete(Unit)
                    awaitCancellation()
                }
            }
            withTimeout(5000) { started.await() }
            assertEquals(listOf(1), pendingFlags())
            download.cancelAndJoin()
            assertTrue(pendingFlags().isEmpty())
        }

    private fun pendingFlags(): List<Int> {
        val args = bundleOf(
            MediaStore.QUERY_ARG_MATCH_PENDING to MediaStore.MATCH_INCLUDE,
            ContentResolver.QUERY_ARG_SQL_SELECTION to "_display_name = ?",
            ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS to arrayOf(name),
        )
        return checkNotNull(
            resolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns.IS_PENDING),
                args,
                null,
            ),
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getInt(0)) }
        }
    }
}
