package com.syrok0010.nextgallery.feature.upload

import com.syrok0010.nextgallery.core.network.dav.DavFile
import com.syrok0010.nextgallery.core.network.dav.FilesDavClient
import com.syrok0010.nextgallery.core.network.dav.VerifiedContent
import com.syrok0010.nextgallery.core.network.dav.compareVerified
import com.syrok0010.nextgallery.core.phone.PhoneFiles
import com.syrok0010.nextgallery.core.phone.PhoneVersion
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Verifies that a newly written server file matches the original phone copy before acceptance. */
internal fun interface UploadVerification {
    suspend fun verify(job: UploadJob, file: UploadedFile): Boolean
}

/** Retrying verification can only read the two copies and recalculate the server checksum. */
internal class VerifyUpload(private val dav: FilesDavClient, private val phone: PhoneFiles) :
    UploadVerification {
    override suspend fun verify(job: UploadJob, file: UploadedFile): Boolean =
        withContext(Dispatchers.IO) {
            val id = file.fileId ?: return@withContext false
            val remote = dav.fileAt(file.path, id) ?: return@withContext false
            matchesUpload(dav, phone, file.selection, remote)
        }
}

internal suspend fun matchesUpload(
    dav: FilesDavClient,
    phone: PhoneFiles,
    selection: UploadSelection,
    remote: DavFile,
): Boolean {
    val stamp = selection.stamp ?: return false
    val uri = selection.contentUri
    if (phone.safeVersion(uri) != stamp) return false
    // Prefer the descriptor length uploaded by UploadTransfer; MediaColumns.SIZE can be absent or stale.
    val length = phone.safeOriginalLength(uri)?.takeIf { it >= 0L } ?: stamp.size
    val match = dav.compareVerified(remote, length) { phone.openOriginal(uri) }
    return match == VerifiedContent.Same && phone.safeVersion(uri) == stamp
}

private fun PhoneFiles.safeVersion(uri: String): PhoneVersion? =
    try {
        version(uri)
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: UnsupportedOperationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

private fun PhoneFiles.safeOriginalLength(uri: String): Long? =
    try {
        originalLength(uri)
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: UnsupportedOperationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
