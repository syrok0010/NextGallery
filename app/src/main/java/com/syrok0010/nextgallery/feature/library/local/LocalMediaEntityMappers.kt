package com.syrok0010.nextgallery.feature.library.local

import com.syrok0010.nextgallery.core.database.IdentifiedLocalMedia
import com.syrok0010.nextgallery.core.database.LocalMediaEntity
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem

fun MediaItem.toLocalMediaEntity(): LocalMediaEntity {
    val localContent = assetRef as? MediaAssetRef.LocalContent
        ?: error("Only local media can be stored in the local projection")
    return LocalMediaEntity(
        contentUri = localContent.contentUri,
        displayName = displayName,
        mimeType = mimeType,
        width = width,
        height = height,
        takenAtEpochSeconds = requireNotNull(takenAtEpochSeconds),
        dayId = dayId,
        modifiedAtEpochSeconds = localContent.modifiedAtEpochSeconds,
        sizeBytes = localContent.sizeBytes,
        isVideo = isVideo,
        videoDurationSeconds = videoDurationSeconds,
        auid = auid,
        buid = buid,
        volumeName = localContent.volumeName,
        relativePath = localContent.relativePath,
    )
}

fun IdentifiedLocalMedia.toMediaItem(): MediaItem =
    LocalMediaProjectionItem(
        mediaId = MediaId(mediaId),
        contentUri = media.contentUri,
        displayName = media.displayName,
        mimeType = media.mimeType,
        width = media.width,
        height = media.height,
        takenAtEpochSeconds = media.takenAtEpochSeconds,
        dayId = media.dayId,
        modifiedAtEpochSeconds = media.modifiedAtEpochSeconds,
        sizeBytes = media.sizeBytes,
        isVideo = media.isVideo,
        videoDurationSeconds = media.videoDurationSeconds,
        auid = media.auid,
        buid = media.buid,
        volumeName = media.volumeName,
        relativePath = media.relativePath,
    ).toMediaItem()
