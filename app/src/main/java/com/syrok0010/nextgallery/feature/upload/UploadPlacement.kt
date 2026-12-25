package com.syrok0010.nextgallery.feature.upload

import com.syrok0010.nextgallery.core.network.dav.CreateFileResult
import com.syrok0010.nextgallery.core.network.dav.DavFilePath
import com.syrok0010.nextgallery.core.network.dav.DavFileProperties
import com.syrok0010.nextgallery.core.network.dav.FilesDavClient
import com.syrok0010.nextgallery.core.network.dav.ReadFileResult
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.toByteString
import okio.buffer
import okio.source

/** One queue pass. Only a digest returned by our own PATCH can vouch for a stored checksum. */
internal class UploadPlacement {
    private val verified = mutableSetOf<DavFileProperties>()

    /**
     * Puts [selection] at [path] or, while that name holds a different file, at the first free
     * neighbour `name (2).ext`, the way the Nextcloud server names copies. A file already at a name
     * counts as this upload only when its bytes equal the phone file: then its id links both copies
     * (ADR 0002). Returns null when every name up to [MAX_NAMES] holds a different file.
     *
     * Each name is checked before [create] sends the [length] bytes without overwriting: a web server
     * takes the whole body before Nextcloud answers `412`, so probing with `PUT` would send the file
     * once per taken name.
     */
    suspend fun place(
        dav: FilesDavClient,
        path: DavFilePath,
        selection: UploadSelection,
        length: Long,
        create: suspend (DavFilePath) -> CreateFileResult,
        openLocal: () -> InputStream,
    ): UploadedFile? {
        val local = LocalFile(length, openLocal)
        var index = 1
        var changes = 0
        while (index <= MAX_NAMES) {
            val candidate = if (index == 1) {
                path
            } else {
                path.copy(
                    segments = path.segments.dropLast(1) + neighbourName(path.name, index),
                )
            }
            val existing = dav.properties(candidate)
            val outcome = if (existing == null) {
                when (val created = create(candidate)) {
                    is CreateFileResult.Created ->
                        return UploadedFile(selection, candidate, created = true, created.fileId)

                    // Taken between the check and the upload.
                    CreateFileResult.AlreadyExists -> Existing.Changed
                }
            } else {
                compare(dav, candidate, existing, local)
            }
            when (outcome) {
                is Existing.Same ->
                    return UploadedFile(selection, candidate, created = false, outcome.fileId)

                Existing.Different -> index++

                // The name keeps changing under us: give it up rather than loop.
                Existing.Changed -> if (++changes > MAX_CHANGES) index++
            }
        }
        return null
    }

    private suspend fun compare(
        dav: FilesDavClient,
        path: DavFilePath,
        remote: DavFileProperties,
        local: LocalFile,
    ): Existing {
        if (local.length >= 0L && remote.size != null && remote.size != local.length) {
            return Existing.Different
        }
        // Without both we cannot tie the result to the object we would link.
        val id = remote.fileId ?: throw UploadException(UploadProblem.Unexpected)
        val etag = remote.etag ?: throw UploadException(UploadProblem.Unexpected)
        val digest = when {
            local.length < 0L || remote.size == null -> null

            remote in verified -> remote.sha256

            else -> when (val result = dav.recalculateSha256(path, etag)) {
                ReadFileResult.Changed -> return Existing.Changed
                is ReadFileResult.Read -> result.value
            }
        }

        if (digest != null) {
            val same = local.sha256() == digest
            val current = dav.properties(path)
            if (!remote.sameVersion(current)) return Existing.Changed
            if (current?.sha256 == digest) {
                verified += current
                return if (same) Existing.Same(id) else Existing.Different
            }
        }

        val read = dav.readFile(path, etag) { stream ->
            local.open().use { sameBytes(it, stream) }
        }
        val same = when (read) {
            ReadFileResult.Changed -> return Existing.Changed
            is ReadFileResult.Read -> read.value
        }
        if (!remote.sameVersion(dav.properties(path))) return Existing.Changed
        return if (same) Existing.Same(id) else Existing.Different
    }
}

private fun DavFileProperties.sameVersion(other: DavFileProperties?): Boolean =
    other != null && fileId == other.fileId && etag == other.etag && size == other.size

/** Hash at most once per placement, even when several neighbours have the same size. */
private class LocalFile(val length: Long, val open: () -> InputStream) {
    private var digest: String? = null

    suspend fun sha256(): String =
        digest ?: withContext(Dispatchers.IO) {
            val hash = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0L
            open().use { input ->
                while (true) {
                    ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    hash.update(buffer, 0, count)
                    total += count
                }
            }
            if (total != length) throw UploadException(UploadProblem.Source)
            hash.digest().toByteString().hex().also { digest = it }
        }
}

/** `IMG_1.jpg` → `IMG_1 (2).jpg`; a leading dot is part of the name, not an extension. */
internal fun neighbourName(name: String, index: Int): String {
    val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: return "$name ($index)"
    return "${name.substring(0, dot)} ($index)${name.substring(dot)}"
}

private sealed interface Existing {
    data class Same(val fileId: Long) : Existing

    data object Different : Existing

    data object Changed : Existing
}

/** Stops at the first difference; a large identical video is still read to its end. */
internal suspend fun sameBytes(first: InputStream, second: InputStream): Boolean {
    val left = first.source().buffer()
    val right = second.source().buffer()
    while (left.request(1)) {
        currentCoroutineContext().ensureActive()
        val chunk = left.readByteString(left.buffer.size)
        if (!right.rangeEquals(0, chunk)) return false
        right.skip(chunk.size.toLong())
    }
    return right.exhausted()
}

/** The original name plus `(2)`…`(100)`. */
private const val MAX_NAMES = 100
private const val MAX_CHANGES = 3
