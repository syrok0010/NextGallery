package com.syrok0010.nextgallery.feature.upload

import com.syrok0010.nextgallery.core.network.dav.ContentMatch
import com.syrok0010.nextgallery.core.network.dav.DavFile
import com.syrok0010.nextgallery.core.network.dav.FilesDavClient
import com.syrok0010.nextgallery.core.network.dav.compareSha256
import com.syrok0010.nextgallery.core.phone.PhoneFiles
import com.syrok0010.nextgallery.core.session.AccountCredentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Retrying this step can only read the two copies and recalculate the server checksum. */
internal class VerifyUpload(private val dav: FilesDavClient, private val phone: PhoneFiles) :
    UploadFollowUp {
    override suspend fun run(
        account: AccountCredentials,
        job: UploadJob,
        file: UploadedFile,
        recovered: Boolean,
    ): Boolean =
        withContext(Dispatchers.IO) {
            val id = file.fileId ?: return@withContext false
            val remote = dav.findFiles(listOf(id))[id] ?: return@withContext false
            remote.path == file.path && matchesUpload(dav, phone, file.selection, remote)
        }
}

internal suspend fun matchesUpload(
    dav: FilesDavClient,
    phone: PhoneFiles,
    selection: UploadSelection,
    remote: DavFile,
): Boolean {
    val id = remote.properties.fileId ?: return false
    val stamp = selection.stamp ?: return false
    val uri = selection.contentUri
    if (phone.version(uri) != stamp) return false
    val match = dav.compareSha256(remote, stamp.size) { phone.openOriginal(uri) }
    return match == ContentMatch.Same &&
        dav.findFiles(listOf(id))[id] == remote &&
        phone.version(uri) == stamp
}
