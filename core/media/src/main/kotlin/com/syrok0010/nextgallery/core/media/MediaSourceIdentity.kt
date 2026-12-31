package com.syrok0010.nextgallery.core.media

/** The exact key of one copy, before or after it has a MediaId. */
sealed interface MediaSourceIdentity {
    data class Local(val uri: String) : MediaSourceIdentity
    data class Remote(val fileId: Long) : MediaSourceIdentity
}
