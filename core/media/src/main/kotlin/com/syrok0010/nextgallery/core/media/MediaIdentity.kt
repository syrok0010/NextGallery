package com.syrok0010.nextgallery.core.media

/** Exact copies known for one media object. A local URI is the original MediaStore URI. */
data class MediaIdentity(
    val mediaId: MediaId,
    val localUri: String? = null,
    val fileId: Long? = null,
) {
    init {
        require(localUri != null || fileId != null) { "A media object must have a copy" }
    }
}
