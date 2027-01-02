package com.syrok0010.nextgallery.feature.library.local

import androidx.room.withTransaction
import com.syrok0010.nextgallery.core.database.NextGalleryDatabase
import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity

class LocalMediaProjectionRepository(
    private val database: NextGalleryDatabase,
    private val identities: MediaIdentityRegistry,
) : LocalMediaProjectionStore {
    private val dao = database.localMediaDao()

    override suspend fun loadLocalMediaProjection(): List<MediaItem> {
        val entities = dao.projection()
        if (entities.isEmpty()) return emptyList()
        val mediaIds = identities.findMediaIds(
            entities.map { MediaSourceIdentity.Local(it.contentUri) },
        )
        return entities
            .mapNotNull { entity ->
                mediaIds[MediaSourceIdentity.Local(entity.contentUri)]?.let { id ->
                    entity.toMediaItem(id)
                }
            }.sortedWith(
                compareByDescending<MediaItem> { it.takenAtEpochSeconds }
                    .thenByDescending { it.mediaId.value },
            )
    }

    override suspend fun saveLocalMediaBatch(items: List<MediaItem>) {
        if (items.isNotEmpty()) {
            dao.upsert(items.map(MediaItem::toLocalMediaEntity))
        }
    }

    override suspend fun removeLocalCopies(contentUris: Set<String>) {
        database.withTransaction { contentUris.chunked(500).forEach { dao.deleteUris(it) } }
    }

    override suspend fun finishLocalMediaReconciliation(contentUris: Set<String>) {
        identities.retireLocalAliases(contentUris)
        database.withTransaction {
            dao.contentUris().filterNot { it in contentUris }.chunked(500).forEach { stale ->
                dao.deleteUris(stale)
            }
        }
    }
}
