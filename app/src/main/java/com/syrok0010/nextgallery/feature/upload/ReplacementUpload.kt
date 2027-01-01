package com.syrok0010.nextgallery.feature.upload

import com.syrok0010.nextgallery.core.network.dav.DavFilePath
import com.syrok0010.nextgallery.core.network.dav.DavUpload
import com.syrok0010.nextgallery.core.network.dav.DavUploader
import com.syrok0010.nextgallery.core.network.dav.FilesDavClient
import com.syrok0010.nextgallery.core.network.dav.UploadMode
import com.syrok0010.nextgallery.core.network.dav.WriteFileResult
import com.syrok0010.nextgallery.core.phone.PhoneFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Only write the exact version the user confirmed. A retry never picks a new ETag or name. */
internal suspend fun replaceUpload(
    dav: FilesDavClient,
    uploader: DavUploader,
    phone: PhoneFiles,
    userId: String,
    job: UploadJob,
    onProgress: (Long, Long) -> Unit,
): UploadedFile =
    withContext(Dispatchers.IO) {
        val selection = job.selection
        val target = checkNotNull(selection.replacement)
        val remote = dav.fileAt(DavFilePath(userId, target.path), target.fileId)
            ?: throw UploadException(UploadProblem.Replacement)
        if (remote.properties.etag != target.expectedETag) {
            // The last MOVE may have succeeded before we lost the connection or the process.
            val same = matchesUpload(dav, phone, selection, remote)
            if (!same) throw UploadException(UploadProblem.Replacement)
            return@withContext UploadedFile(selection, remote.path, created = false, target.fileId)
        }
        val source = PhoneUploadSource(phone, selection)
        source.checkUnchanged()
        val stamp = checkNotNull(selection.stamp)
        if (stamp.size <= 0 || source.length() != stamp.size) throw SourceUnavailable()
        val result = uploader.upload(
            upload = DavUpload(
                id = job.id,
                target = remote.path,
                length = stamp.size,
                modifiedAtEpochSeconds = stamp.modified,
                mode = UploadMode.Replace(target.expectedETag),
            ),
            source = source,
            onProgress = onProgress,
        )
        if (result == WriteFileResult.Conflict) throw UploadException(UploadProblem.Replacement)
        UploadedFile(selection, remote.path, created = true, target.fileId)
    }
