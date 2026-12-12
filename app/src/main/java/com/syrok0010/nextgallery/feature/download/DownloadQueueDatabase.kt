package com.syrok0010.nextgallery.feature.download

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

internal enum class DownloadJobState {
    Queued,
    Done,
    Failed,
    Cancelled,
}

internal enum class DownloadProblem { Access, Network, Storage, Remote, Link, Other }

@Entity(tableName = "download_jobs")
internal data class DownloadJobEntity(
    @PrimaryKey val id: String,
    val mediaId: String,
    val fileId: Long,
    val displayName: String,
    val takenAtEpochSeconds: Long?,
    val state: DownloadJobState = DownloadJobState.Queued,
    val failures: Int = 0,
    val problem: DownloadProblem? = null,
    val seen: Boolean = false,
) {
    val active: Boolean
        get() = state == DownloadJobState.Queued
}

@Dao
internal interface DownloadJobDao {
    @Query("SELECT * FROM download_jobs ORDER BY rowid")
    suspend fun jobs(): List<DownloadJobEntity>

    @Query("SELECT * FROM download_jobs ORDER BY rowid")
    fun observe(): Flow<List<DownloadJobEntity>>

    @Query("SELECT * FROM download_jobs WHERE id = :id")
    suspend fun job(id: String): DownloadJobEntity?

    @Insert
    suspend fun insert(jobs: List<DownloadJobEntity>)

    @Update
    suspend fun update(job: DownloadJobEntity)

    @Update
    suspend fun update(jobs: List<DownloadJobEntity>)

    @Query("DELETE FROM download_jobs WHERE state IN ('Done', 'Cancelled')")
    suspend fun clearFinished()
}

/** Bump [version] on every schema change: the destructive fallback runs only when it changes. */
@Database(entities = [DownloadJobEntity::class], version = 4, exportSchema = false)
internal abstract class DownloadQueueDatabase : RoomDatabase() {
    abstract fun jobs(): DownloadJobDao

    companion object {
        fun open(context: Context, name: String = "download-journal.db"): DownloadQueueDatabase =
            Room
                .databaseBuilder(context, DownloadQueueDatabase::class.java, name)
                .fallbackToDestructiveMigration(true)
                .build()
    }
}
