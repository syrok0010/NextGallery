package com.syrok0010.nextgallery.feature.deletion

import android.content.ContentResolver
import android.net.Uri
import android.provider.MediaStore.MediaColumns
import com.syrok0010.nextgallery.core.network.dav.ContentMatch
import com.syrok0010.nextgallery.core.network.dav.DavFilePath
import com.syrok0010.nextgallery.core.network.dav.DavFileProperties
import com.syrok0010.nextgallery.core.network.dav.DavSha256Verifier
import com.syrok0010.nextgallery.core.network.dav.FilesDavClient
import com.syrok0010.nextgallery.core.network.dav.LocalFileContent
import com.syrok0010.nextgallery.core.network.dav.LocalLengthChanged
import com.syrok0010.nextgallery.core.network.dav.sameVersionAs
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal enum class VerificationFailure { Different, Changed, Unavailable }

internal data class BlockedDeletion(val index: Int, val reason: VerificationFailure)

internal fun interface PhoneCopyVerification {
    /** Null only once all required copies in this MediaStore request have matched. */
    suspend fun check(backups: Map<String, Long>, progress: (Int) -> Unit): BlockedDeletion?
}

internal data class PhoneVersion(val size: Long, val modified: Long, val generation: Long)

internal interface PhoneFiles {
    fun version(uri: String): PhoneVersion
    fun open(uri: String): InputStream
}

internal class MediaStoreFiles(private val resolver: ContentResolver) : PhoneFiles {
    override fun version(uri: String): PhoneVersion {
        val fields = arrayOf(MediaColumns.SIZE, MediaColumns.DATE_MODIFIED, MediaColumns.GENERATION_MODIFIED)
        return checkNotNull(resolver.query(Uri.parse(uri), fields, null, null, null)).use {
            check(it.moveToFirst() && !it.isNull(0) && !it.isNull(1) && !it.isNull(2))
            PhoneVersion(it.getLong(0), it.getLong(1), it.getLong(2))
        }
    }

    override fun open(uri: String): InputStream =
        checkNotNull(resolver.openInputStream(Uri.parse(uri)))
}

/** Check the exact fileId retained by the user, never a neighbour with the same name. */
internal class VerifyPhoneCopies(
    private val dav: FilesDavClient,
    private val phone: PhoneFiles,
) : PhoneCopyVerification {
    private data class Checked(
        val uri: String,
        val version: PhoneVersion,
        val path: DavFilePath,
        val remote: DavFileProperties,
    )

    override suspend fun check(
        backups: Map<String, Long>,
        progress: (Int) -> Unit,
    ): BlockedDeletion? = withContext(Dispatchers.IO) {
        val verifier = DavSha256Verifier()
        val checked = mutableListOf<Checked>()
        var index = 0
        try {
            for ((uri, fileId) in backups) {
                ensureActive()
                index++
                progress(index)
                val version = phone.version(uri)
                val path = dav.findFile(fileId)
                    ?: return@withContext BlockedDeletion(index, VerificationFailure.Unavailable)
                val remote = dav.verificationProperties(path)
                if (remote == null || remote.fileId != fileId) {
                    return@withContext BlockedDeletion(index, VerificationFailure.Changed)
                }
                val local = LocalFileContent(version.size) { phone.open(uri) }
                val failure = when (verifier.compare(dav, path, remote, local)) {
                    ContentMatch.Same -> null
                    ContentMatch.Changed -> VerificationFailure.Changed
                    ContentMatch.Different -> VerificationFailure.Different
                    ContentMatch.Unavailable -> VerificationFailure.Unavailable
                }
                if (failure != null) return@withContext BlockedDeletion(index, failure)
                checked += Checked(uri, version, path, remote)
            }

            // The final comparison already re-read its remote version. Earlier files may have
            // changed while we hashed the rest of the batch. Recheck local generations last.
            for (i in 0 until checked.lastIndex) {
                index = i + 1
                val copy = checked[i]
                if (!copy.remote.sameVersionAs(dav.verificationProperties(copy.path))) {
                    return@withContext BlockedDeletion(index, VerificationFailure.Changed)
                }
            }
            for ((i, copy) in checked.withIndex()) {
                ensureActive()
                index = i + 1
                if (phone.version(copy.uri) != copy.version) {
                    return@withContext BlockedDeletion(index, VerificationFailure.Changed)
                }
            }
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: LocalLengthChanged) {
            BlockedDeletion(index, VerificationFailure.Changed)
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            BlockedDeletion(index, VerificationFailure.Unavailable)
        }
    }
}
