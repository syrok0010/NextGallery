package com.syrok0010.nextgallery.feature.timeline.persistence

import androidx.room.withTransaction
import com.syrok0010.nextgallery.core.database.LoadedDayEntity
import com.syrok0010.nextgallery.core.database.NextGalleryDatabase
import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.network.NextcloudTransport
import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.feature.timeline.TimelineSnapshot
import com.syrok0010.nextgallery.feature.timeline.TimelineSnapshotAssembler

class TimelineCacheRepository(
    private val database: NextGalleryDatabase,
    private val identityRegistry: MediaIdentityRegistry,
) {
    private val timelineDao = database.memoriesTimelineDao()

    suspend fun loadTimelineSnapshot(credentials: AccountCredentials): TimelineSnapshot? {
        val (metadata, loadedDayIds, cachedEntities) = database.withTransaction {
            val metadata = timelineDao.metadata() ?: return@withTransaction null
            if (metadata.serverUrl != credentials.normalizedServerUrl()) {
                return@withTransaction null
            }
            val loadedDayIds = timelineDao.loadedDayIds().toSet()
            val entities = timelineDao.mediaItems().filter { it.dayId in loadedDayIds }
            Triple(metadata, loadedDayIds, entities)
        } ?: return null

        val mediaIds = identityRegistry.findMediaIds(
            cachedEntities.map { MediaSourceIdentity.Remote(it.fileId) },
        )
        val mediaItems = cachedEntities.mapNotNull { entity ->
            mediaIds[
                MediaSourceIdentity.Remote(
                    entity.fileId,
                ),
            ]?.let { id -> entity.toMediaItem(id) }
        }
        return TimelineSnapshotAssembler.assembleMaterialized(
            config = metadata.toMemoriesConfig(),
            mediaItems = mediaItems,
            loadedDayIds = loadedDayIds,
        )
    }

    suspend fun saveTimelineSnapshot(credentials: AccountCredentials, snapshot: TimelineSnapshot) {
        val normalizedServerUrl = credentials.normalizedServerUrl()
        val newCounts = snapshot.days.associate { it.dayId to it.count }
        val now = System.currentTimeMillis()
        var staleFileIds: List<Long> = emptyList()

        database.withTransaction {
            val oldCounts = timelineDao.timelineDayCounts().associate { it.dayId to it.count }
            val invalidatedDayIds = oldCounts
                .filter { (dayId, oldCount) -> newCounts[dayId] != oldCount }
                .keys
            timelineDao.upsertMetadata(
                requireNotNull(snapshot.config) { "Only a Memories timeline can be cached" }
                    .toCacheMetadataEntity(normalizedServerUrl, now),
            )
            timelineDao.deleteTimelineDays()
            timelineDao.upsertTimelineDays(
                snapshot.days.mapIndexed { index, day -> day.toEntity(index) },
            )

            if (invalidatedDayIds.isNotEmpty()) {
                invalidatedDayIds.chunked(500).forEach { dayIds ->
                    timelineDao.deleteLoadedDays(dayIds)
                }
            }

            val itemsByDay = snapshot.items.groupBy { it.dayId }
            val completeTimeline = snapshot.days.all { day ->
                val fileCount = itemsByDay[day.dayId]
                    .orEmpty()
                    .mapNotNull { it.remoteFileId }
                    .toSet()
                    .size
                day.dayId in snapshot.loadedDayIds && fileCount == day.count
            }
            if (completeTimeline) {
                val currentFileIds = snapshot.items.mapNotNullTo(mutableSetOf()) { it.remoteFileId }
                // A day alone cannot prove disappearance: the same fileId may have moved to an unloaded day.
                staleFileIds = timelineDao.fileIds().filterNot { it in currentFileIds }
                timelineDao.deleteAllMediaItems()
            } else {
                deleteCompletedDaysInTransaction(snapshot.loadedDayIds)
            }
            saveSnapshotDetailsInTransaction(snapshot, now)
        }

        if (staleFileIds.isNotEmpty()) {
            identityRegistry.retireRemoteAliases(staleFileIds)
        }
    }

    suspend fun saveDayDetails(items: List<MediaItem>, loadedDayIds: Set<Int>) {
        val now = System.currentTimeMillis()
        database.withTransaction {
            deleteCompletedDaysInTransaction(loadedDayIds)
            if (items.isNotEmpty()) {
                timelineDao.upsertMediaItems(items.map { it.toMemoriesMediaEntity() })
            }
            if (loadedDayIds.isNotEmpty()) {
                timelineDao.upsertLoadedDays(
                    loadedDayIds.map { LoadedDayEntity(dayId = it, loadedAtEpochMillis = now) },
                )
            }
        }
    }

    suspend fun deleteFiles(fileIds: Collection<Long>) {
        if (fileIds.isEmpty()) return
        database.withTransaction {
            fileIds.distinct().chunked(500).forEach { timelineDao.deleteFiles(it) }
        }
    }

    private suspend fun deleteCompletedDaysInTransaction(completedDayIds: Set<Int>) {
        completedDayIds.toList().chunked(500).forEach { dayIds ->
            timelineDao.deleteMediaItemsForDays(dayIds)
        }
    }

    private suspend fun saveSnapshotDetailsInTransaction(snapshot: TimelineSnapshot, now: Long) {
        val items = snapshot.items
        if (items.isNotEmpty()) {
            timelineDao.upsertMediaItems(items.map { it.toMemoriesMediaEntity() })
        }
        if (snapshot.loadedDayIds.isNotEmpty()) {
            timelineDao.upsertLoadedDays(
                snapshot.loadedDayIds.map {
                    LoadedDayEntity(
                        dayId = it,
                        loadedAtEpochMillis = now,
                    )
                },
            )
        }
    }

    private fun AccountCredentials.normalizedServerUrl(): String =
        NextcloudTransport.normalizeServerOrigin(serverUrl)
}
