package com.syrok0010.nextgallery.core.network.dav

import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.toByteString

internal enum class ContentMatch { Same, Different, Changed, Unavailable }

/**
 * One verification pass against one server. A checksum stored by another uploader is only
 * a hint. Reuse it only after our own conditional PATCH and a second lookup of that version.
 * The caller decides whether an unavailable checksum permits a download or blocks the action.
 */
internal class DavSha256Verifier {
    private val verified = mutableSetOf<DavFileProperties>()

    suspend fun compare(
        dav: FilesDavClient,
        path: DavFilePath,
        remote: DavFileProperties,
        local: LocalFileContent,
    ): ContentMatch {
        if (local.length < 0 || remote.size == null) return ContentMatch.Unavailable
        if (remote.size != local.length) return ContentMatch.Different
        val etag = remote.etag ?: return ContentMatch.Unavailable
        if (remote.fileId == null) return ContentMatch.Unavailable

        val digest = if (remote in verified) {
            remote.sha256
        } else {
            when (val result = dav.recalculateSha256(path, etag)) {
                ReadFileResult.Changed -> return ContentMatch.Changed
                is ReadFileResult.Read -> result.value
            }
        } ?: return ContentMatch.Unavailable

        val same = local.sha256() == digest
        val current = dav.verificationProperties(path) ?: return ContentMatch.Changed
        if (!remote.sameVersionAs(current)) return ContentMatch.Changed
        if (current.sha256 != digest) return ContentMatch.Unavailable
        verified += current
        return if (same) ContentMatch.Same else ContentMatch.Different
    }
}

internal fun DavFileProperties.sameVersionAs(other: DavFileProperties?): Boolean =
    other != null && fileId == other.fileId && etag == other.etag && size == other.size

internal class LocalLengthChanged : IOException("Local file length changed while reading")

/** Bind to one local snapshot. Several candidate names can share its digest. */
internal class LocalFileContent(val length: Long, val open: () -> InputStream) {
    private var digest: String? = null

    suspend fun sha256(): String =
        digest ?: withContext(Dispatchers.IO) {
            val hash = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            open().use { input ->
                while (true) {
                    ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > length) throw LocalLengthChanged()
                    hash.update(buffer, 0, count)
                }
            }
            if (total != length) throw LocalLengthChanged()
            hash.digest().toByteString().hex().also { digest = it }
        }
}
