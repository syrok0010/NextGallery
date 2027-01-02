package com.syrok0010.nextgallery.core.network.dav

import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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

internal sealed interface VerifiedContent {
    data object Same : VerifiedContent
    data object Different : VerifiedContent
    data object Changed : VerifiedContent
    data object LocalReadFailed : VerifiedContent
}

/**
 * Compare this version. The caller must revalidate it before acting on the match.
 * Files at or above [parallelThreshold] hash locally and on the server concurrently after the
 * local stream opens cleanly.
 */
internal suspend fun FilesDavClient.compareSha256(
    file: DavFile,
    length: Long,
    parallelThreshold: Long = PARALLEL_HASH_THRESHOLD,
    openLocal: () -> InputStream,
): ContentMatch {
    val (path, remote) = file
    if (length < 0 || remote.size == null) return ContentMatch.Unavailable
    if (remote.size != length) return ContentMatch.DifferentSize
    if (remote.fileId == null || remote.etag == null) return ContentMatch.Unavailable

    if (length < parallelThreshold) {
        val local = localSha256(length, openLocal) ?: return ContentMatch.LocalReadFailed
        val digest = when (val result = recalculateSha256(path, remote.etag)) {
            ReadFileResult.Changed -> return ContentMatch.Changed
            is ReadFileResult.Read -> result.value ?: return ContentMatch.Unavailable
        }
        return if (local == digest) ContentMatch.Same else ContentMatch.DifferentDigest(digest, length)
    }

    val opened = openLocalStream(openLocal) ?: return ContentMatch.LocalReadFailed
    return opened.use { stream ->
        coroutineScope {
            val localJob = async { hashLocalStream(stream, length) }
            val remoteJob = async { recalculateSha256(path, remote.etag) }
            val local = localJob.await()
            if (local == null) {
                remoteJob.cancel()
                return@coroutineScope ContentMatch.LocalReadFailed
            }
            val digest = when (val result = remoteJob.await()) {
                ReadFileResult.Changed -> return@coroutineScope ContentMatch.Changed
                is ReadFileResult.Read -> result.value ?: return@coroutineScope ContentMatch.Unavailable
            }
            if (local == digest) ContentMatch.Same else ContentMatch.DifferentDigest(digest, length)
        }
    }
}

/**
 * Verifies [file] against [openLocal] by recalculated SHA-256, falling back to a version-pinned
 * byte stream when recalculation is unavailable or times out, then revalidates [file] via PROPFIND.
 */
internal suspend fun FilesDavClient.compareVerified(
    file: DavFile,
    length: Long,
    openLocal: () -> InputStream,
): VerifiedContent {
    val (path, remote) = file
    if (length >= 0L && remote.size != null && remote.size != length) {
        return VerifiedContent.Different
    }
    val etag = remote.etag ?: return VerifiedContent.Changed
    if (remote.fileId == null) return VerifiedContent.Changed
    val match = try {
        compareSha256(file, length, openLocal = openLocal)
    } catch (_: SocketTimeoutException) {
        currentCoroutineContext().ensureActive()
        ContentMatch.Unavailable
    } catch (error: DavHttpException) {
        if (error.code != 501 && error.code != 504) throw error
        ContentMatch.Unavailable
    }
    val same = when (match) {
        ContentMatch.LocalReadFailed -> return VerifiedContent.LocalReadFailed

        ContentMatch.Same -> true

        ContentMatch.DifferentSize, is ContentMatch.DifferentDigest -> false

        ContentMatch.Changed -> return VerifiedContent.Changed

        ContentMatch.Unavailable -> {
            val read = readFile(path, etag) { stream ->
                val local = openLocalStream(openLocal) ?: return@readFile null
                local.use { sameBytes(it, stream) }
            }
            when (read) {
                ReadFileResult.Changed -> return VerifiedContent.Changed
                is ReadFileResult.Read -> read.value ?: return VerifiedContent.LocalReadFailed
            }
        }
    }
    // A replacement may have the same ETag but a different fileId.
    if (properties(path) != remote) return VerifiedContent.Changed
    return if (same) VerifiedContent.Same else VerifiedContent.Different
}

/**
 * Stops at the first difference; a large identical video is still read to its end.
 * Returns null if reading [local] fails so callers can distinguish local source loss from a remote error.
 */
internal suspend fun sameBytes(local: InputStream, remote: InputStream): Boolean? {
    val left = local.source().buffer()
    val right = remote.source().buffer()
    while (true) {
        val hasMore = try {
            left.request(1)
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            return null
        } catch (_: SecurityException) {
            return null
        }
        if (!hasMore) break
        currentCoroutineContext().ensureActive()
        val chunk = left.readByteString(left.buffer.size)
        if (!right.rangeEquals(0, chunk)) return false
        right.skip(chunk.size.toLong())
    }
    return right.exhausted()
}

private suspend fun openLocalStream(open: () -> InputStream): InputStream? =
    try {
        runInterruptible(Dispatchers.IO) { open() }
    } catch (_: IOException) {
        currentCoroutineContext().ensureActive()
        null
    } catch (_: SecurityException) {
        null
    } catch (_: UnsupportedOperationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

private suspend fun localSha256(length: Long, open: () -> InputStream): String? =
    openLocalStream(open)?.use { hashLocalStream(it, length) }

private suspend fun hashLocalStream(stream: InputStream, length: Long): String? =
    try {
        runInterruptible(Dispatchers.IO) {
            val sink = HashingSink.sha256(blackholeSink())
            val bytes = stream.source().buffer().use { it.readAll(sink) }
            if (bytes == length) sink.hash.hex() else null
        }
    } catch (_: IOException) {
        // Okio reports thread interruption as an IOException. Preserve coroutine cancellation.
        currentCoroutineContext().ensureActive()
        null
    } catch (_: SecurityException) {
        null
    }

private const val PARALLEL_HASH_THRESHOLD = 4L * 1024 * 1024
