package com.syrok0010.nextgallery.core.media

import kotlinx.serialization.Serializable

/** Exact copies known for one media object. A local URI is the original MediaStore URI. */
@Serializable
data class MediaIdentity(
    val mediaId: MediaId,
    val localUri: String? = null,
    val fileId: Long? = null,
) {
    init {
        require(localUri != null || fileId != null) { "A media object must have a copy" }
    }

    internal fun canAttach(source: MediaSourceIdentity): Boolean =
        when (source) {
            is MediaSourceIdentity.Local -> localUri == null
            is MediaSourceIdentity.Remote -> fileId == null
        }

    operator fun contains(source: MediaSourceIdentity): Boolean =
        when (source) {
            is MediaSourceIdentity.Local -> localUri == source.uri
            is MediaSourceIdentity.Remote -> fileId == source.fileId
        }

    fun sources(): List<MediaSourceIdentity> =
        listOfNotNull(
            localUri?.let(MediaSourceIdentity::Local),
            fileId?.let(MediaSourceIdentity::Remote),
        )
}
