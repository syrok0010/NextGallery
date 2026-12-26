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

/** Only a fresh conditional PATCH establishes who calculated the digest. */
internal suspend fun FilesDavClient.compareSha256(
    path: DavFilePath,
    remote: DavFileProperties,
    length: Long,
    openLocal: () -> InputStream,
): ContentMatch {
    if (length < 0 || remote.size == null) return ContentMatch.Unavailable
    if (remote.size != length) return ContentMatch.Different
    if (remote.fileId == null || remote.etag == null) return ContentMatch.Unavailable

    val digest = when (val result = recalculateSha256(path, remote.etag)) {
        ReadFileResult.Changed -> return ContentMatch.Changed
        is ReadFileResult.Read -> result.value ?: return ContentMatch.Unavailable
    }
    val local = localSha256(length, openLocal)
    val current = verificationProperties(path) ?: return ContentMatch.Changed
    if (!remote.sameVersionAs(current)) return ContentMatch.Changed
    if (current.sha256 != digest) return ContentMatch.Unavailable
    return if (local == digest) ContentMatch.Same else ContentMatch.Different
}

private suspend fun localSha256(length: Long, open: () -> InputStream): String =
    try {
        runInterruptible(Dispatchers.IO) {
            val sink = HashingSink.sha256(blackholeSink())
            val bytes = open().source().buffer().use { it.readAll(sink) }
            if (bytes != length) throw LocalLengthChanged()
            sink.hash.hex()
        }
    } catch (error: IOException) {
        // Okio reports thread interruption as an IOException. Preserve coroutine cancellation.
        currentCoroutineContext().ensureActive()
        throw error
    }

internal fun DavFileProperties.sameVersionAs(other: DavFileProperties?): Boolean =
    other != null && fileId == other.fileId && etag == other.etag && size == other.size

internal class LocalLengthChanged : IOException("Local file length changed while reading")
