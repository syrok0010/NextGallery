package com.syrok0010.nextgallery.feature.download

import com.syrok0010.nextgallery.core.network.memories.MediaStreamBody
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.Buffer
import okio.Sink

internal class RemoteReadFailure(cause: IOException) : Exception(cause)

private const val MIN_PROGRESS_STEP = 0.02f

internal suspend fun MediaStreamBody.copyToPhone(
    sink: Sink,
    onProgress: (DownloadItemProgress, Long) -> Unit,
) {
    val total = contentLengthBytes
    var copied = 0L
    var lastFraction = 0f
    val buffer = Buffer()
    val initial = if (total == null) {
        DownloadItemProgress.Indeterminate
    } else {
        DownloadItemProgress
            .Fraction(
                0f,
            )
    }
    onProgress(initial, 0L)
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = try {
            source.read(buffer, 64L * 1024)
        } catch (error: IOException) {
            throw RemoteReadFailure(error)
        }
        if (count == -1L) break
        sink.write(buffer, count)
        copied += count
        if (total == null) {
            onProgress(DownloadItemProgress.Indeterminate, copied)
        } else {
            val fraction = (copied.toFloat() / total).coerceIn(0f, 1f)
            if (fraction >= 1f || fraction - lastFraction >= MIN_PROGRESS_STEP) {
                onProgress(DownloadItemProgress.Fraction(fraction), copied)
                lastFraction = fraction
            }
        }
    }
    if (total != null && copied != total) {
        throw RemoteReadFailure(
            IOException("Incomplete response"),
        )
    }
    check(copied > 0) { "Empty media response" }
}
