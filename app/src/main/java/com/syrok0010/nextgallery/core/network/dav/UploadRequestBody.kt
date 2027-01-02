package com.syrok0010.nextgallery.core.network.dav

import java.io.InputStream
import okhttp3.MediaType
import okhttp3.RequestBody
import okio.BufferedSink
import okio.buffer
import okio.source

/**
 * Streams [length] bytes of a file from [offset]: the whole file or one part of it; a negative
 * [length] streams to the end. [onSent] gets the bytes of this body written so far, from zero on
 * every write.
 */
internal class UploadRequestBody(
    private val length: Long,
    private val mediaType: MediaType?,
    private val openStream: () -> InputStream,
    private val offset: Long = 0L,
    private val onSent: (Long) -> Unit,
) : RequestBody() {
    override fun contentType() = mediaType

    override fun contentLength() = length

    override fun writeTo(sink: BufferedSink) {
        // OkHttp writes the body again after authentication/retry.
        var written = 0L
        onSent(written)
        openStream().use { stream ->
            // A file stream seeks; fall back to Okio's buffered skip only for bytes skip() left behind.
            val remaining = if (offset > 0L) offset - stream.skip(offset).coerceAtLeast(0L) else 0L
            val input = if (remaining > 0L) {
                stream.source().buffer().apply { skip(remaining) }
            } else {
                stream.source()
            }
            val end = if (length < 0L) Long.MAX_VALUE else length
            while (written < end) {
                val count = input.read(sink.buffer, minOf(SEGMENT, end - written))
                if (count < 0L) break
                sink.emitCompleteSegments()
                written += count
                onSent(written)
            }
        }
    }
}

private const val SEGMENT = 64L * 1024
