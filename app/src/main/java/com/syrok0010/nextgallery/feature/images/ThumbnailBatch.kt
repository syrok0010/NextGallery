package com.syrok0010.nextgallery.feature.images

import com.syrok0010.nextgallery.core.session.AccountCredentials

internal data class ThumbnailBatch(
    val identity: ThumbnailBatchIdentity,
    val credentials: AccountCredentials,
    val requests: List<ThumbnailRequestLease>,
)

internal data class ThumbnailBatchIdentity(val width: Int, val height: Int) {
    constructor(key: ThumbnailKey) : this(key.width, key.height)
}
