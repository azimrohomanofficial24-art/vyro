package com.supaspeed.pro.data.download

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** Download states persisted in Room. */
enum class DownloadStatus {
    QUEUED, DOWNLOADING, PAUSED, COMPLETED, FAILED, CANCELLED,
    // MERGING (ROUND 10): video+audio streams are done downloading and
    // are being joined into one file. Kept distinct from DOWNLOADING
    // so the UI can show the render phase as its own step.
    MERGING
}

/**
 * One download task. [chunkJson] stores per-chunk downloaded bytes
 * (JSON array of longs) so a paused / killed download resumes exactly
 * where it stopped instead of starting over.
 *
 * Video downloads whose stream carries no audio (YouTube 720p+ DASH)
 * download a second audio stream and merge it: [audioDirectUrl] is that
 * stream's URL (blank when no merge is needed), [audioTotalBytes] its
 * size, and [audioChunkJson] its per-chunk progress, mirroring
 * [directUrl] / [totalBytes] / [chunkJson] for the video stream.
 */
@Entity(tableName = "download_tasks")
data class DownloadTaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val videoId: String,
    val title: String,
    val thumbnailUrl: String,
    val webpageUrl: String,
    val directUrl: String = "",
    val formatId: String = "",
    val qualityLabel: String = "",
    val fileName: String,
    val filePath: String,
    val totalBytes: Long = -1,
    val downloadedBytes: Long = 0,
    val status: String = DownloadStatus.QUEUED.name,
    val speedBytesPerSec: Long = 0,
    val etaSeconds: Long = -1,
    val error: String? = null,
    val cookies: String? = null,
    val chunkJson: String? = null,
    val audioDirectUrl: String = "",
    val audioFormatId: String = "",
    val audioTotalBytes: Long = -1,
    val audioChunkJson: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null,
) {
    val statusEnum: DownloadStatus
        get() = runCatching { DownloadStatus.valueOf(status) }.getOrDefault(DownloadStatus.QUEUED)
    val progress: Float
        get() = if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
}

@Dao
interface DownloadTaskDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(task: DownloadTaskEntity): Long

    @Update
    suspend fun update(task: DownloadTaskEntity)

    @Query("SELECT * FROM download_tasks WHERE id = :id")
    suspend fun getById(id: Long): DownloadTaskEntity?

    @Query("SELECT * FROM download_tasks ORDER BY createdAt DESC")
    fun getAllFlow(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks WHERE status IN ('QUEUED','DOWNLOADING','PAUSED') ORDER BY createdAt ASC")
    suspend fun getActive(): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE status = 'QUEUED' ORDER BY createdAt ASC LIMIT 1")
    suspend fun getNextQueued(): DownloadTaskEntity?

    @Query("SELECT * FROM download_tasks WHERE status = 'COMPLETED' ORDER BY completedAt DESC")
    fun getCompletedFlow(): Flow<List<DownloadTaskEntity>>

    @Query("UPDATE download_tasks SET downloadedBytes = :downloaded, totalBytes = :total, speedBytesPerSec = :speed, etaSeconds = :eta, status = :status, chunkJson = :chunkJson WHERE id = :id")
    suspend fun updateProgress(
        id: Long,
        downloaded: Long,
        total: Long,
        speed: Long,
        eta: Long,
        status: String,
        chunkJson: String?,
    )

    @Query("UPDATE download_tasks SET status = :status, error = :error WHERE id = :id")
    suspend fun updateStatus(id: Long, status: String, error: String? = null)

    @Query("UPDATE download_tasks SET directUrl = :directUrl, formatId = :formatId, qualityLabel = :qualityLabel, fileName = :fileName, filePath = :filePath, totalBytes = :total, audioDirectUrl = :audioDirectUrl, audioFormatId = :audioFormatId, audioTotalBytes = :audioTotalBytes WHERE id = :id")
    suspend fun updateResolved(
        id: Long,
        directUrl: String,
        formatId: String,
        qualityLabel: String,
        fileName: String,
        filePath: String,
        total: Long,
        audioDirectUrl: String,
        audioFormatId: String,
        audioTotalBytes: Long,
    )

    /** Persists the audio stream's per-chunk progress for a merged download. */
    @Query("UPDATE download_tasks SET audioChunkJson = :audioChunkJson WHERE id = :id")
    suspend fun updateAudioChunks(id: Long, audioChunkJson: String?)

    @Query("UPDATE download_tasks SET status = 'COMPLETED', downloadedBytes = :downloaded, totalBytes = :total, speedBytesPerSec = 0, etaSeconds = 0, completedAt = :completedAt WHERE id = :id")
    suspend fun markCompleted(id: Long, downloaded: Long, total: Long, completedAt: Long)

    @Query("DELETE FROM download_tasks WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM download_tasks WHERE status = 'COMPLETED'")
    suspend fun deleteAllCompleted()
}

@Database(entities = [DownloadTaskEntity::class], version = 2, exportSchema = false)
abstract class DownloadDatabase : RoomDatabase() {
    abstract fun downloadTaskDao(): DownloadTaskDao

    companion object {
        @Volatile
        private var instance: DownloadDatabase? = null

        fun get(context: Context): DownloadDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    DownloadDatabase::class.java,
                    "supaspeed_downloads.db",
                ).fallbackToDestructiveMigration().build().also { instance = it }
            }
    }
}
