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
    Downloading,
    Done,
    Failed,
}

@Entity(tableName = "download_jobs")
internal data class DownloadJobEntity(
    @PrimaryKey val id: String,
    val mediaId: String,
    val fileId: Long,
    val displayName: String,
    val mimeType: String?,
    val kind: DownloadMediaKind,
    val takenAtEpochSeconds: Long?,
    val state: DownloadJobState = DownloadJobState.Queued,
    val claim: String? = null,
    val seen: Boolean = false,
) {
    val active: Boolean
        get() = state == DownloadJobState.Queued || state == DownloadJobState.Downloading
}

@Dao
internal interface DownloadJobDao {
    @Query("SELECT * FROM download_jobs ORDER BY rowid")
    suspend fun jobs(): List<DownloadJobEntity>

    @Query("SELECT * FROM download_jobs ORDER BY rowid")
    fun observe(): Flow<List<DownloadJobEntity>>

    @Insert
    suspend fun insert(jobs: List<DownloadJobEntity>)

    @Update
    suspend fun update(job: DownloadJobEntity)

    @Update
    suspend fun update(jobs: List<DownloadJobEntity>)

    @Query("DELETE FROM download_jobs WHERE seen = 1 AND state IN ('Done', 'Failed')")
    suspend fun deleteSeenFinished()
}

/** Bump [version] on every schema change: the destructive fallback runs only when it changes. */
@Database(entities = [DownloadJobEntity::class], version = 1, exportSchema = false)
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

internal interface DownloadStore {
    suspend fun jobs(): List<DownloadJobEntity>

    fun observe(): Flow<List<DownloadJobEntity>>

    suspend fun insert(jobs: List<DownloadJobEntity>)

    suspend fun update(job: DownloadJobEntity)

    suspend fun update(jobs: List<DownloadJobEntity>)

    suspend fun deleteSeenFinished()
}

internal class RoomDownloadStore(private val dao: DownloadJobDao) : DownloadStore {
    override suspend fun jobs(): List<DownloadJobEntity> = dao.jobs()

    override fun observe(): Flow<List<DownloadJobEntity>> = dao.observe()

    override suspend fun insert(jobs: List<DownloadJobEntity>) = dao.insert(jobs)

    override suspend fun update(job: DownloadJobEntity) = dao.update(job)

    override suspend fun update(jobs: List<DownloadJobEntity>) = dao.update(jobs)

    override suspend fun deleteSeenFinished() = dao.deleteSeenFinished()
}
