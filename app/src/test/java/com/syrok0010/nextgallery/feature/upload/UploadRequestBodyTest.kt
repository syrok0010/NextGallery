package com.syrok0010.nextgallery.feature.upload

import com.syrok0010.nextgallery.core.media.TransferProgress
import com.syrok0010.nextgallery.core.network.dav.UploadRequestBody
import java.io.IOException
import java.io.InputStream
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class UploadRequestBodyTest {
    @Test fun `large upload publishes progress within the first percent`() {
        val total = 4L * 1024 * 1024 * 1024
        val visible = kotlinx.coroutines.flow.MutableStateFlow<TransferProgress?>(null)
        UploadRequestBody(total, null, { ByteArray(1024 * 1024).inputStream() }) {
            visible.value = TransferProgress("large", it, total)
        }.writeTo(Buffer())
        assertTrue(
            "One MiB must be visible before the first 40 MiB percent",
            checkNotNull(visible.value).sentBytes == 1024L * 1024,
        )
    }

    @Test fun `streams identical bytes and counts them from zero on another write`() {
        val bytes = ByteArray(1024 * 1024) { it.toByte() }
        val sent = mutableListOf<Long>()
        val body =
            UploadRequestBody(
                bytes.size.toLong(),
                null,
                { bytes.inputStream() },
                onSent = sent::add,
            )
        repeat(2) {
            sent.clear()
            val output = Buffer()
            body.writeTo(output)
            assertArrayEquals(bytes, output.readByteArray())
            assertEquals(0L, sent.first())
            assertEquals(bytes.size.toLong(), sent.last())
            assertEquals(sent.sorted(), sent)
        }
    }

    @Test fun `a part streams its own range`() {
        val sent = mutableListOf<Long>()
        val output = Buffer()
        UploadRequestBody(
            4L,
            null,
            { "0123456789".byteInputStream() },
            offset = 4L,
            onSent = sent::add,
        ).writeTo(output)
        assertEquals("4567", output.readUtf8())
        assertEquals(listOf(0L, 4L), sent)
    }

    @Test fun `unknown length streams to the end`() {
        val output = Buffer()
        UploadRequestBody(-1L, null, { byteArrayOf(1, 2, 3).inputStream() }) {}.writeTo(output)
        assertArrayEquals(byteArrayOf(1, 2, 3), output.readByteArray())
    }

    @Test fun `a part handles streams whose skip advances partially or returns zero`() {
        for (maxSkip in listOf(2L, 0L)) {
            val output = Buffer()
            UploadRequestBody(
                4L,
                null,
                {
                    object : java.io.ByteArrayInputStream("0123456789".toByteArray()) {
                        override fun skip(n: Long): Long = super.skip(minOf(n, maxSkip))
                    }
                },
                offset = 4L,
            ) {}.writeTo(output)
            assertEquals("maxSkip=$maxSkip", "4567", output.readUtf8())
        }
    }

    @Test fun `a file shorter than the offset fails`() {
        assertThrows(IOException::class.java) {
            UploadRequestBody(
                4L,
                null,
                { "012".byteInputStream() },
                offset = 4L,
            ) {}.writeTo(Buffer())
        }
    }

    @Test fun `read failure closes input`() {
        var closed = false
        val input = object : InputStream() {
            override fun read(): Int = throw IOException("lost source")
            override fun close() {
                closed = true
            }
        }
        assertThrows(IOException::class.java) {
            UploadRequestBody(100L, null, { input }) {}.writeTo(Buffer())
        }
        assertTrue(closed)
    }

    @Test fun `percent reaches 100 once every byte is sent and needs a known size`() {
        assertEquals(0, TransferProgress("test", 0L, 10L).percent)
        assertEquals(40, TransferProgress("test", 4L, 10L).percent)
        assertEquals(100, TransferProgress("test", 10L, 10L).percent)
        assertEquals(99, TransferProgress("test", 9_999L, 10_000L).percent)
        assertEquals(0, TransferProgress("test", 0L, 0L).percent)
        assertNull(TransferProgress("test", 5L, -1L).percent)
        assertEquals(
            50,
            TransferProgress("test", Long.MAX_VALUE / 2, Long.MAX_VALUE).percent,
        )
    }
}
