package com.syrok0010.nextgallery.feature.deletion

import android.content.ContentResolver
import android.net.Uri
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import com.syrok0010.nextgallery.core.network.dav.ContentMatch
import com.syrok0010.nextgallery.core.network.dav.FilesDavClient
import com.syrok0010.nextgallery.core.network.dav.compareSha256
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

internal val DeletionTarget.requiresVerification: Boolean
    get() = scope == DeletionScope.PhoneOnly && identity.fileId != null

@Serializable
internal data class SkippedCopies(
    val total: Int = 0,
    val redacted: Int = 0,
    val different: Int = 0,
    val unreadable: Int = 0,
) {
    operator fun plus(other: SkippedCopies) =
        SkippedCopies(
            total + other.total,
            redacted + other.redacted,
            different + other.different,
            unreadable + other.unreadable,
        )
}

internal sealed interface VerificationResult {
    data class Completed(
        val targets: List<DeletionTarget>,
        val skipped: SkippedCopies = SkippedCopies(),
    ) : VerificationResult

    /** Stop the queue. No part of this batch could be confirmed safely. */
    data object Unavailable : VerificationResult
}

internal fun interface PhoneCopyVerification {
    suspend fun verify(targets: List<DeletionTarget>, onProgress: (Int) -> Unit): VerificationResult
}

internal data class PhoneVersion(val size: Long, val modified: Long, val generation: Long)

internal interface PhoneFiles {
    fun version(uri: String): PhoneVersion?
    fun openOriginal(uri: String): InputStream
    fun openRedacted(uri: String): InputStream
}

internal class MediaStoreFiles(private val resolver: ContentResolver) : PhoneFiles {
    override fun version(uri: String): PhoneVersion? {
        val fields =
            arrayOf(MediaColumns.SIZE, MediaColumns.DATE_MODIFIED, MediaColumns.GENERATION_MODIFIED)
        return resolver.query(Uri.parse(uri), fields, null, null, null)?.use {
            if (!it.moveToFirst() || fields.indices.any(it::isNull)) return null
            PhoneVersion(it.getLong(0), it.getLong(1), it.getLong(2))
        }
    }

    override fun openOriginal(uri: String) = read { MediaStore.setRequireOriginal(Uri.parse(uri)) }

    override fun openRedacted(uri: String) =
        read {
            MediaStore.getRedactedUri(resolver, Uri.parse(uri))
        }

    private inline fun read(uri: () -> Uri?): InputStream =
        try {
            uri()?.let(resolver::openInputStream) ?: throw IOException("Missing media stream")
        } catch (error: UnsupportedOperationException) {
            throw IOException("Media representation unavailable", error)
        } catch (error: IllegalArgumentException) {
            throw IOException("Unsupported media URI", error)
        }
}

/** Check the exact fileId retained by the user, never a neighbour with the same name. */
internal class VerifyPhoneCopies(private val dav: FilesDavClient, private val phone: PhoneFiles) :
    PhoneCopyVerification {
    override suspend fun verify(
        targets: List<DeletionTarget>,
        onProgress: (Int) -> Unit,
    ): VerificationResult =
        withContext(Dispatchers.IO) {
            try {
                val backups = targets.filter { it.requiresVerification }
                val before = dav.findFiles(backups.mapNotNull { it.identity.fileId })
                val matches = mutableMapOf<DeletionTarget, PhoneVersion>()
                var redacted = 0
                var different = 0
                var unreadable = 0
                for ((index, target) in backups.withIndex()) {
                    ensureActive()
                    onProgress(index + 1)
                    val file = before[target.identity.fileId] ?: continue
                    val uri = checkNotNull(target.requestUri)
                    val version = localVersion(uri)
                    if (version == null) {
                        unreadable++
                        continue
                    }
                    val result = dav.compareSha256(file, version.size) { phone.openOriginal(uri) }
                    when (result) {
                        ContentMatch.Same -> matches[target] = version

                        ContentMatch.DifferentSize -> different++

                        ContentMatch.LocalReadFailed -> unreadable++

                        ContentMatch.Changed, ContentMatch.Unavailable -> Unit

                        is ContentMatch.DifferentDigest -> {
                            val openRedacted = { phone.openRedacted(uri) }
                            if (!target.isVideo && result.matches(openRedacted)) {
                                redacted++
                            } else {
                                different++
                            }
                        }
                    }
                }

                // If-Match covers the PATCH only. Early matches may change while later files are read.
                val after = dav.findFiles(matches.keys.mapNotNull { it.identity.fileId })
                val accepted = targets.filter { target ->
                    ensureActive()
                    if (!target.requiresVerification) return@filter true
                    val version = matches[target] ?: return@filter false
                    val fileId = target.identity.fileId
                    val uri = checkNotNull(target.requestUri)
                    before[fileId] == after[fileId] && localVersion(uri) == version
                }
                VerificationResult.Completed(
                    accepted,
                    SkippedCopies(targets.size - accepted.size, redacted, different, unreadable),
                )
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                VerificationResult.Unavailable
            }
        }

    private fun localVersion(uri: String): PhoneVersion? =
        try {
            phone.version(uri)
        } catch (_: SecurityException) {
            null
        } catch (_: IOException) {
            null
        }
}
