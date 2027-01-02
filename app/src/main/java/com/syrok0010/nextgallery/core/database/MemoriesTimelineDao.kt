package com.syrok0010.nextgallery.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface MemoriesTimelineDao {
    @Query("SELECT * FROM memories_cache_metadata WHERE id = :id")
    suspend fun metadata(id: Int = CACHE_METADATA_ID): MemoriesCacheMetadataEntity?

    @Query("SELECT * FROM memories_timeline_days ORDER BY sortOrder ASC")
    suspend fun timelineDays(): List<TimelineDayEntity>

    @Query("SELECT dayId, count FROM memories_timeline_days")
    suspend fun timelineDayCounts(): List<TimelineDayCount>

    @Query("SELECT * FROM memories_media ORDER BY takenAtEpochSeconds DESC, fileId DESC")
    suspend fun mediaItems(): List<MemoriesMediaEntity>

    @Query("SELECT dayId FROM memories_loaded_days")
    suspend fun loadedDayIds(): List<Int>

    @Query("SELECT fileId FROM memories_media")
    suspend fun fileIds(): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMetadata(entity: MemoriesCacheMetadataEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTimelineDays(entities: List<TimelineDayEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMediaItems(entities: List<MemoriesMediaEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLoadedDays(entities: List<LoadedDayEntity>)

    @Query("DELETE FROM memories_timeline_days")
    suspend fun deleteTimelineDays()

    @Query("DELETE FROM memories_media WHERE dayId IN (:dayIds)")
    suspend fun deleteMediaItemsForDays(dayIds: Collection<Int>)

    @Query("DELETE FROM memories_loaded_days WHERE dayId IN (:dayIds)")
    suspend fun deleteLoadedDays(dayIds: Collection<Int>)

    @Query("DELETE FROM memories_media WHERE fileId IN (:fileIds)")
    suspend fun deleteFiles(fileIds: List<Long>)

    @Query("DELETE FROM memories_media")
    suspend fun deleteAllMediaItems()
}
