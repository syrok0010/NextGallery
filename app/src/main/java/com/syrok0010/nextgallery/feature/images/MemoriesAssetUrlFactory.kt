package com.syrok0010.nextgallery.feature.images

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.network.NextcloudTransport

private const val PREVIEW_AUTH_QUERY = "a=1"

data class MemoriesImageUrlSet(
    val thumbnailUrl: String,
    val largeThumbnailUrl: String,
    val detailPreviewUrl: String,
    val originalUrl: String,
)

object MemoriesAssetUrlFactory {
    fun urlsFor(assetRef: MediaAssetRef.MemoriesFile, serverUrl: String): MemoriesImageUrlSet {
        val normalizedServerUrl = NextcloudTransport.normalizeServerOrigin(serverUrl)
        val fileId = assetRef.photoFileId
        return MemoriesImageUrlSet(
            thumbnailUrl = buildPreviewUrl(
                normalizedServerUrl,
                fileId,
                REMOTE_CANONICAL_MIN_SIDE_PX,
            ),
            largeThumbnailUrl = buildPreviewUrl(
                normalizedServerUrl,
                fileId,
                REMOTE_LARGE_PREVIEW_SIZE_PX,
            ),
            detailPreviewUrl = buildPreviewUrl(normalizedServerUrl, fileId, 1600),
            originalUrl = "$normalizedServerUrl/apps/memories/api/stream/$fileId",
        )
    }

    private fun buildPreviewUrl(normalizedServerUrl: String, fileId: Long, size: Int): String =
        "$normalizedServerUrl/apps/memories/api/image/preview/$fileId?x=$size&y=$size&$PREVIEW_AUTH_QUERY"
}
