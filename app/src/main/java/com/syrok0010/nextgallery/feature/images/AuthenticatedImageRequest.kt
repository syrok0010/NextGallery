package com.syrok0010.nextgallery.feature.images

import android.content.Context
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.syrok0010.nextgallery.core.network.NextcloudTransport
import com.syrok0010.nextgallery.core.session.AccountCredentials

private const val REMOTE_MEDIA_CACHE_KEY_PREFIX = "nextgallery-remote-media:"

/**
 * Cache identity and freshness policy for authenticated remote images loaded by URL.
 *
 * When [etag] is present, both memory and disk entries are versioned by `fileId`, `purpose`, and
 * normalized `etag` (never credentials), so an in-place server replacement (`E1 -> E2`) misses
 * stale memory and disk entries after metadata refresh and process restart.
 *
 * When [etag] is missing or blank, caching is disabled so the request always re-fetches fresh
 * bytes instead of serving an unversioned entry indefinitely.
 */
internal data class RemoteMediaCachePolicy(
    val cacheKey: String?,
    val memoryCachePolicy: CachePolicy,
    val diskCachePolicy: CachePolicy,
)

internal fun remoteMediaCachePolicy(
    fileId: Long,
    purpose: MediaImagePurpose,
    etag: String?,
): RemoteMediaCachePolicy {
    val normalizedEtag = etag
        ?.trim()
        ?.removeSurrounding("\"")
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: return RemoteMediaCachePolicy(
            cacheKey = null,
            memoryCachePolicy = CachePolicy.DISABLED,
            diskCachePolicy = CachePolicy.DISABLED,
        )

    val cacheKey = buildString {
        append(REMOTE_MEDIA_CACHE_KEY_PREFIX)
        append(fileId)
        append(':')
        append(purpose.name)
        append(':')
        append(normalizedEtag)
    }
    return RemoteMediaCachePolicy(
        cacheKey = cacheKey,
        memoryCachePolicy = CachePolicy.ENABLED,
        diskCachePolicy = CachePolicy.ENABLED,
    )
}

internal fun authenticatedImageRequest(
    context: Context,
    url: String,
    credentials: AccountCredentials,
    cachePolicy: RemoteMediaCachePolicy,
    configure: ImageRequest.Builder.() -> Unit = {},
): ImageRequest =
    ImageRequest
        .Builder(context)
        .data(url)
        .httpHeaders(authenticatedNetworkHeaders(credentials))
        .memoryCacheKey(cachePolicy.cacheKey)
        .diskCacheKey(cachePolicy.cacheKey)
        .memoryCachePolicy(cachePolicy.memoryCachePolicy)
        .diskCachePolicy(cachePolicy.diskCachePolicy)
        .apply(configure)
        .build()

internal fun authenticatedNetworkHeaders(credentials: AccountCredentials): NetworkHeaders =
    NetworkHeaders
        .Builder()
        .set("Authorization", NextcloudTransport.authorizationHeader(credentials))
        .set("X-Requested-With", "XMLHttpRequest")
        .set("OCS-APIRequest", "true")
        .build()
