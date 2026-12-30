package com.syrok0010.nextgallery.core.network.dav

import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import okio.HashingSink
import okio.blackholeSink
import okio.buffer
import okio.source

internal enum class ContentMatch { Same, Different, Changed, Unavailable }

/** Compare this version. The caller must revalidate it before acting on the match. */
internal suspend fun FilesDavClient.compareSha256(
    path: DavFilePath,
    remote: DavFileProperties,
    length: Long,
    openLocal: () -> InputStream,
): ContentMatch {
    if (length < 0 || remote.size == null) return ContentMatch.Unavailable
    if (remote.size != length) return ContentMatch.Different
    if (remote.fileId == null || remote.etag == null) return ContentMatch.Unavailable

    val local = localSha256(length, openLocal)
    val digest = when (val result = recalculateSha256(path, remote.etag)) {
        ReadFileResult.Changed -> return ContentMatch.Changed
        is ReadFileResult.Read -> result.value ?: return ContentMatch.Unavailable
    }
    return if (local == digest) ContentMatch.Same else ContentMatch.Different
}

private suspend fun localSha256(length: Long, open: () -> InputStream): String =
    try {
        runInterruptible(Dispatchers.IO) {
            val sink = HashingSink.sha256(blackholeSink())
            val bytes = open().source().buffer().use { it.readAll(sink) }
            if (bytes != length) throw IOException("Local file length changed while reading")
            sink.hash.hex()
        }
    } catch (error: IOException) {
        // Okio reports thread interruption as an IOException. Preserve coroutine cancellation.
        currentCoroutineContext().ensureActive()
        throw LocalReadFailure(error)
    } catch (error: SecurityException) {
        throw LocalReadFailure(error)
    }

internal class LocalReadFailure(cause: Exception) : IOException(cause)
