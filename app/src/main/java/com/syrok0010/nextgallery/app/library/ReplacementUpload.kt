package com.syrok0010.nextgallery.app.library

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.feature.deletion.CopyIssue
import com.syrok0010.nextgallery.feature.deletion.requiresVerification
import com.syrok0010.nextgallery.feature.upload.ReplacementTarget
import com.syrok0010.nextgallery.feature.upload.UploadSelection

internal fun CopyIssue.replacementUpload(): UploadSelection {
    require(canReplace && target.requiresVerification)
    val (local, cloud) = checkNotNull(version)
    val id = checkNotNull(target.identity.fileId)
    require(cloud.properties.fileId == id)
    return UploadSelection(
        local = MediaAssetRef.LocalContent(
            checkNotNull(target.requestUri),
            local.modified,
            local.size,
        ),
        displayName = cloud.path.name,
        mimeType = null,
        stamp = local,
        mediaId = target.identity.mediaId.value,
        replacement = ReplacementTarget(
            id,
            cloud.path.segments,
            checkNotNull(cloud.properties.etag),
        ),
    )
}
