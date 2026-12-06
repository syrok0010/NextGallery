package com.syrok0010.nextgallery.feature.images

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.session.AccountCredentials

/** One cached preview. The cache holds one account only: logout erases it (ADR 0010). */
data class ThumbnailKey(
    val fileId: Long,
    val width: Int,
    val height: Int,
    val etag: String?,
    val indexedAtEpochSeconds: Long? = null,
) {
    internal fun coilMemoryCacheKey(): String =
        buildString {
            append("nextgallery-thumbnail:")
            append(fileId)
            append(':')
            append(width)
            append('x')
            append(height)
            append(':')
            append(etag.orEmpty())
            append(':')
            append(indexedAtEpochSeconds ?: 0)
        }
}

data class ThumbnailRequest(val key: ThumbnailKey, val credentials: AccountCredentials)

fun thumbnailRequest(
    credentials: AccountCredentials,
    fileId: Long,
    etag: String?,
    width: Int = REMOTE_CANONICAL_MIN_SIDE_PX,
    height: Int = REMOTE_CANONICAL_MIN_SIDE_PX,
    indexedAtEpochSeconds: Long? = null,
): ThumbnailRequest =
    ThumbnailRequest(
        key = ThumbnailKey(
            fileId = fileId,
            width = width,
            height = height,
            etag = etag,
            indexedAtEpochSeconds = indexedAtEpochSeconds,
        ),
        credentials = credentials,
    )

/**
 * Request for the disk-cached remote thumbnail (`msize=256`): asks Nextcloud for the square box
 * that snaps the photo's short side to [REMOTE_CANONICAL_MIN_SIDE_PX].
 */
fun canonicalRemoteThumbnailRequest(
    credentials: AccountCredentials,
    fileId: Long,
    etag: String?,
    sourceWidth: Int?,
    sourceHeight: Int?,
    indexedAtEpochSeconds: Long? = null,
): ThumbnailRequest {
    val boxPx = memoriesMsizePreviewBox(
        minSidePx = REMOTE_CANONICAL_MIN_SIDE_PX,
        sourceWidth = sourceWidth,
        sourceHeight = sourceHeight,
    )
    return thumbnailRequest(
        credentials = credentials,
        fileId = fileId,
        etag = etag,
        width = boxPx,
        height = boxPx,
        indexedAtEpochSeconds = indexedAtEpochSeconds,
    )
}

/**
 * Computes the `(x, y)` request box that makes Nextcloud's `4^n` preview generator snap the short
 * side of a photo to [minSidePx] (matching Memories' `msize` formula). Extreme aspect ratios are
 * capped at [maxBoxPx] so panoramas never pull multi-thousand-pixel strips into the grid cache.
 */
internal fun memoriesMsizePreviewBox(
    minSidePx: Int,
    sourceWidth: Int?,
    sourceHeight: Int?,
    maxBoxPx: Int = REMOTE_LARGE_PREVIEW_SIZE_PX,
): Int {
    if (sourceWidth == null || sourceHeight == null || sourceWidth <= 0 || sourceHeight <= 0) {
        return minSidePx
    }
    val longSide = maxOf(sourceWidth, sourceHeight).toLong()
    val shortSide = minOf(sourceWidth, sourceHeight).toLong()
    val scaled = (minSidePx.toLong() * longSide) / shortSide - 1L
    return scaled
        .coerceIn((minSidePx - 1).toLong().coerceAtLeast(1L), maxBoxPx.toLong())
        .toInt()
}

/** Short-side target (Nextcloud `4^4` bucket) stored in the remote thumbnail disk cache. */
const val REMOTE_CANONICAL_MIN_SIDE_PX = 256

/** Nextcloud `4^5` bucket fetched on demand into RAM for large tiles (`Days2`) without disk caching. */
const val REMOTE_LARGE_PREVIEW_SIZE_PX = 1024

/** Maximum tile dimension (px) served from the disk-cached [REMOTE_CANONICAL_MIN_SIDE_PX] preview. */
internal const val REMOTE_DISK_CACHE_MAX_TILE_PX = 384

internal fun MediaAssetRef.LocalContent.coilCacheKey(): String =
    buildString {
        append("nextgallery-local-media:")
        append(contentUri)
        append(':')
        append(modifiedAtEpochSeconds ?: "unknown")
    }
