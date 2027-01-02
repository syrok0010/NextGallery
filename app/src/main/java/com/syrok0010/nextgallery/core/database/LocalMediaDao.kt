package com.syrok0010.nextgallery.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface LocalMediaDao {
    @Query("SELECT * FROM local_media_projection ORDER BY takenAtEpochSeconds DESC")
    suspend fun projection(): List<LocalMediaEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entities: List<LocalMediaEntity>)

    @Query("DELETE FROM local_media_projection WHERE contentUri NOT IN (:contentUris)")
    suspend fun deleteNotIn(contentUris: Collection<String>)

    @Query("SELECT contentUri FROM local_media_projection")
    suspend fun contentUris(): List<String>

    @Query("DELETE FROM local_media_projection WHERE contentUri IN (:uris)")
    suspend fun deleteUris(uris: List<String>)
}
