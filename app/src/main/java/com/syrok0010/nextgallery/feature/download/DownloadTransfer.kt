package com.syrok0010.nextgallery.feature.download

import com.syrok0010.nextgallery.core.network.memories.MediaStreamBody
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.Buffer
import okio.Sink

internal class RemoteReadFailure(cause: IOException) : Exception(cause)

internal suspend fun MediaStreamBody.copyToPhone(sink: Sink, onProgress: (Long, Long?) -> Unit) {
    val total = contentLengthBytes
    val context = currentCoroutineContext()
    val buffer = Buffer()
    onProgress(0L, total)
    val copied = generateSequence {
        context.ensureActive()
        try {
            source.read(buffer, 64L * 1024)
        } catch (error: IOException) {
            throw RemoteReadFailure(error)
        }
    }.takeWhile { it != -1L }
        .fold(0L) { acc, count ->
            sink.write(buffer, count)
            (acc + count).also { onProgress(it, total) }
        }
    if (total != null && copied != total) {
        throw RemoteReadFailure(
            IOException("Incomplete response"),
        )
    }
    check(copied > 0) { "Empty media response" }
}
