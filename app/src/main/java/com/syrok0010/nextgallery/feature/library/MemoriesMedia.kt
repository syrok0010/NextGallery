package com.syrok0010.nextgallery.feature.library

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.MediaSourceKind
import com.syrok0010.nextgallery.core.media.mediaIdentityCandidate
import com.syrok0010.nextgallery.core.network.memories.MemoriesPhotoDto
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Resolves persistent [MediaId]s for Memories photos. */
internal suspend fun ingestRemotePhotos(
    photos: List<MemoriesPhotoDto>,
    identities: MediaIdentityRegistry,
): List<MediaItem> {
    if (photos.isEmpty()) return emptyList()
    val candidates = photos.distinctBy { it.fileid }.map { photo ->
        mediaIdentityCandidate(
            source = MediaSourceIdentity(MediaSourceKind.Memories, photo.fileid.toString()),
            auid = photo.auid,
            buid = photo.buid,
        )
    }
    val resolution = identities.resolve(candidates)
    return photos.map { photo ->
        photo.toMemoriesMediaItem(
            resolution.mediaIds.getValue(
                MediaSourceIdentity(MediaSourceKind.Memories, photo.fileid.toString()),
            ),
        )
    }
}

internal fun MemoriesPhotoDto.toMemoriesMediaItem(mediaId: MediaId): MediaItem {
    val isVideoValue = isVideo.asFlexibleBoolean() || mimetype?.startsWith("video/") == true
    return MediaItem(
        mediaId = mediaId,
        dayId = dayid,
        displayName = basename ?: "file-$fileid",
        mimeType = mimetype,
        width = w,
        height = h,
        etag = etag,
        indexedAtEpochSeconds = indexedAt,
        livePhotoId = liveid,
        auid = auid,
        buid = buid,
        sharedBy = sharedBy,
        takenAtEpochSeconds = epoch,
        isVideo = isVideoValue,
        videoDurationSeconds = videoDuration,
        isFavorite = isFavorite.asFlexibleBoolean(),
        isHidden = isHidden.asFlexibleBoolean(),
        assetRef = MediaAssetRef.MemoriesFile(photoFileId = fileid),
    )
}

private fun JsonElement?.asFlexibleBoolean(): Boolean {
    val primitive = this?.jsonPrimitive ?: return false
    return primitive.booleanOrNull
        ?: primitive.intOrNull?.let { it != 0 }
        ?: primitive.content.equals("true", ignoreCase = true) ||
        primitive.content == "1"
}
