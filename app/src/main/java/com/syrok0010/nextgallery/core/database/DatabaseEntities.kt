package com.syrok0010.nextgallery.core.database

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentity

@Entity(tableName = "memories_cache_metadata")
data class MemoriesCacheMetadataEntity(
    @PrimaryKey val id: Int = CACHE_METADATA_ID,
    val serverUrl: String,
    val memoriesVersion: String,
    val timelinePath: String?,
    val albumsEnabled: Boolean,
    val recognizeEnabled: Boolean,
    val faceRecognitionEnabled: Boolean,
    val previewGeneratorEnabled: Boolean,
    val stackRawFiles: Boolean,
    val dedupIdentical: Boolean,
    val cachedAtEpochMillis: Long,
)

@Entity(tableName = "memories_timeline_days")
data class TimelineDayEntity(@PrimaryKey val dayId: Int, val count: Int, val sortOrder: Int)

@Entity(
    tableName = "memories_media",
    indices = [Index(value = ["dayId"])],
)
data class MemoriesMediaEntity(
    @PrimaryKey val fileId: Long,
    val dayId: Int,
    val displayName: String,
    val mimeType: String?,
    val width: Int?,
    val height: Int?,
    val etag: String?,
    val livePhotoId: String?,
    val auid: String?,
    val buid: String?,
    val sharedBy: String?,
    val takenAtEpochSeconds: Long?,
    val isVideo: Boolean,
    val videoDurationSeconds: Long?,
    val isFavorite: Boolean,
    val isHidden: Boolean,
    val indexedAtEpochSeconds: Long? = null,
)

/** One media object, with at most one copy from each source. Aliases belong to each side. */
@Entity(
    tableName = "media_identities",
    primaryKeys = ["mediaId"],
    indices = [
        Index(value = ["localUri"], unique = true),
        Index(value = ["fileId"], unique = true),
        Index(value = ["localAuid"]),
        Index(value = ["localBuid"]),
        Index(value = ["remoteAuid"]),
        Index(value = ["remoteBuid"]),
    ],
)
data class MediaIdentityEntity(
    val mediaId: String,
    val localUri: String? = null,
    val fileId: Long? = null,
    val localAuid: String? = null,
    val localBuid: String? = null,
    val remoteAuid: String? = null,
    val remoteBuid: String? = null,
) {
    fun toIdentity(): MediaIdentity = MediaIdentity(MediaId(mediaId), localUri, fileId)
}

@Entity(
    tableName = "local_media_projection",
    indices = [Index(value = ["takenAtEpochSeconds"])],
)
data class LocalMediaEntity(
    @PrimaryKey val contentUri: String,
    val displayName: String,
    val mimeType: String?,
    val width: Int?,
    val height: Int?,
    val takenAtEpochSeconds: Long,
    val modifiedAtEpochSeconds: Long?,
    val sizeBytes: Long,
    val isVideo: Boolean,
    val videoDurationSeconds: Long?,
    val auid: String?,
    val buid: String?,
    val dayId: Int,
    val volumeName: String? = null,
    val relativePath: String? = null,
)

@Entity(tableName = "memories_loaded_days")
data class LoadedDayEntity(@PrimaryKey val dayId: Int, val loadedAtEpochMillis: Long)

data class TimelineDayCount(val dayId: Int, val count: Int)

const val CACHE_METADATA_ID = 1
