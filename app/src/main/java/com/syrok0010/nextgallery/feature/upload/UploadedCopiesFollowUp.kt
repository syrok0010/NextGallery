package com.syrok0010.nextgallery.feature.upload

import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.MediaSourceKind
import com.syrok0010.nextgallery.core.session.AccountCredentials

/**
 * Links a phone file and its uploaded or already existing server copy as one media object.
 * The explicit link does not depend on matching AUID/BUID; upload knows both source identities.
 */
internal class UploadedCopiesFollowUp(
    private val identities: MediaIdentityRegistry,
    private val recordUpload: suspend (String, Long) -> Unit,
) : UploadFollowUp {
    /** Without a server file id there is nothing exact to link. Linking again is harmless. */
    override suspend fun run(
        account: AccountCredentials,
        job: UploadJob,
        file: UploadedFile,
        recovered: Boolean,
    ): Boolean = file.fileId?.let { link(job.selection.identityUri, it) } == true

    internal suspend fun link(contentUri: String, fileId: Long): Boolean {
        val uri = uploadedLocalIdentityUri(contentUri)
        val linked = identities.link(
            existing = MediaSourceIdentity(
                MediaSourceKind.Local,
                uri,
            ),
            linked = MediaSourceIdentity(MediaSourceKind.Memories, fileId.toString()),
        )
        if (linked) recordUpload(uri, fileId)
        return linked
    }
}
