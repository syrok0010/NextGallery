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

internal sealed interface ContentMatch {
    data object Same : ContentMatch
    data object DifferentSize : ContentMatch
    data object Changed : ContentMatch
    data object Unavailable : ContentMatch
    data object LocalReadFailed : ContentMatch

    /** A second local representation may explain the mismatch, but cannot authorize deletion. */
    class DifferentDigest(private val digest: String, private val length: Long) : ContentMatch {
        suspend fun matches(open: () -> InputStream): Boolean = localSha256(length, open) == digest
    }
}

/** Compare this version. The caller must revalidate it before acting on the match. */
internal suspend fun FilesDavClient.compareSha256(
    file: DavFile,
    length: Long,
    openLocal: () -> InputStream,
): ContentMatch {
    val (path, remote) = file
    if (length < 0 || remote.size == null) return ContentMatch.Unavailable
    if (remote.size != length) return ContentMatch.DifferentSize
    if (remote.fileId == null || remote.etag == null) return ContentMatch.Unavailable

    val local = localSha256(length, openLocal) ?: return ContentMatch.LocalReadFailed
    val digest = when (val result = recalculateSha256(path, remote.etag)) {
        ReadFileResult.Changed -> return ContentMatch.Changed
        is ReadFileResult.Read -> result.value ?: return ContentMatch.Unavailable
    }
    return if (local == digest) ContentMatch.Same else ContentMatch.DifferentDigest(digest, length)
}

private suspend fun localSha256(length: Long, open: () -> InputStream): String? =
    try {
        runInterruptible(Dispatchers.IO) {
            val sink = HashingSink.sha256(blackholeSink())
            val bytes = open().source().buffer().use { it.readAll(sink) }
            if (bytes == length) sink.hash.hex() else null
        }
    } catch (_: IOException) {
        // Okio reports thread interruption as an IOException. Preserve coroutine cancellation.
        currentCoroutineContext().ensureActive()
        null
    } catch (_: SecurityException) {
        null
    }
