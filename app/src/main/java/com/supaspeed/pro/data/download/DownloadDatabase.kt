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
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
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
    /**
     * FAILURE 1 (2026-12-05): the app version that produced the
     * failure ([BuildConfig.VERSION_NAME], e.g. "1.3.5"). Stamped in
     * the runDownload catch block / failFinished alongside the FAILED
     * status, so the Failed row can show whether the task failed on
     * an old build. Blank ("") for rows that failed before this
     * column existed — the UI hides the tag then.
     */
    val failedVersion: String = "",
    val cookies: String? = null,
    val chunkJson: String? = null,
    val audioDirectUrl: String = "",
    val audioFormatId: String = "",
    val audioTotalBytes: Long = -1,
    val audioChunkJson: String? = null,
    /**
     * STAGE C (audit 3.8): persisted transient-failure retry counter.
     * Incremented on each back-off retry of a probe/download failure,
     * reset to 0 on success and on a manual retry (resume). A crash-restart
     * also resets it, so a task gets a fresh budget in the new process.
     */
    val retryCount: Int = 0,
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

    // STAGE C (audit 3.8): MERGING is active work — a process killed
    // mid-merge must be reset to QUEUED on restart like DOWNLOADING, not
    // left orphaned forever.
    @Query("SELECT * FROM download_tasks WHERE status IN ('QUEUED','DOWNLOADING','PAUSED','MERGING') ORDER BY createdAt ASC")
    suspend fun getActive(): List<DownloadTaskEntity>

    /**
     * STAGE C (audit 3.19): duplicate-enqueue guard — the active task for
     * the same video + quality label, if one exists. Matched on
     * qualityLabel (not formatId) because the stored formatId is the
     * concrete yt-dlp id assigned at resolve time, while the enqueue spec
     * is "v:<height>" / "a:<id>".
     */
    @Query("SELECT * FROM download_tasks WHERE videoId = :videoId AND qualityLabel = :qualityLabel AND status IN ('QUEUED','DOWNLOADING','PAUSED','MERGING') ORDER BY createdAt DESC LIMIT 1")
    suspend fun findActiveByVideoAndLabel(videoId: String, qualityLabel: String): DownloadTaskEntity?

    /**
     * STAGE C (audit 3.12): file paths whose temp files must survive the
     * startup orphan sweep — any task that can still resume or retry
     * (including FAILED, which a manual retry resumes).
     */
    @Query("SELECT filePath FROM download_tasks WHERE status IN ('QUEUED','DOWNLOADING','PAUSED','MERGING','FAILED')")
    suspend fun getResumeableFilePaths(): List<String>

    /** STAGE C (audit 3.8): persist the transient-failure retry counter. */
    @Query("UPDATE download_tasks SET retryCount = :count WHERE id = :id")
    suspend fun updateRetryCount(id: Long, count: Int)

    /**
     * STAGE C (audit 3.5): throttled progress write that can never
     * resurrect a terminal status — the UPDATE only applies while the row
     * is still DOWNLOADING, so a tick launched just before completion or
     * pause cannot flip a COMPLETED/PAUSED/FAILED row back.
     */
    @Query("UPDATE download_tasks SET downloadedBytes = :downloaded, totalBytes = :total, speedBytesPerSec = :speed, etaSeconds = :eta, chunkJson = :chunkJson WHERE id = :id AND status = 'DOWNLOADING'")
    suspend fun updateProgressIfDownloading(
        id: Long,
        downloaded: Long,
        total: Long,
        speed: Long,
        eta: Long,
        chunkJson: String?,
    )

    /**
     * STAGE C (audit 3.5/3.11): merged-download equivalent of
     * [updateProgressIfDownloading] — video + audio chunk progress are
     * written in ONE query (atomic) instead of two separate queries a
     * crash could split, and only while still DOWNLOADING.
     */
    @Query("UPDATE download_tasks SET downloadedBytes = :downloaded, totalBytes = :total, speedBytesPerSec = :speed, etaSeconds = :eta, chunkJson = :chunkJson, audioChunkJson = :audioChunkJson WHERE id = :id AND status = 'DOWNLOADING'")
    suspend fun updateMergedProgressIfDownloading(
        id: Long,
        downloaded: Long,
        total: Long,
        speed: Long,
        eta: Long,
        chunkJson: String?,
        audioChunkJson: String?,
    )

    /**
     * STAGE C (audit 3.5/3.11): persist resume state without touching the
     * status column, so the final chunk snapshot can be saved when a
     * download ends early (pause/cancel/failure) without ever flipping a
     * terminal status back to DOWNLOADING.
     */
    @Query("UPDATE download_tasks SET chunkJson = :chunkJson WHERE id = :id")
    suspend fun updateChunkProgress(id: Long, chunkJson: String?)

    @Query("SELECT * FROM download_tasks WHERE status = 'QUEUED' ORDER BY createdAt ASC LIMIT 1")
    suspend fun getNextQueued(): DownloadTaskEntity?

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

    /** FAILURE 1 (2026-12-05): stamps the app version that produced a
     *  failure, next to the FAILED status (see updateStatus callers). */
    @Query("UPDATE download_tasks SET failedVersion = :version WHERE id = :id")
    suspend fun updateFailedVersion(id: Long, version: String)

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
}

@Database(entities = [DownloadTaskEntity::class], version = 4, exportSchema = false)
abstract class DownloadDatabase : RoomDatabase() {
    abstract fun downloadTaskDao(): DownloadTaskDao

    companion object {
        /**
         * STAGE C (audit 3.8): v2 -> v3 adds the persisted retry counter.
         * A real migration (not destructive): existing rows keep their
         * tasks and part files, new rows default to 0 retries.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN retryCount INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * FAILURE 1 (2026-12-05): v3 -> v4 adds the failed-version
         * stamp. Same pattern as v2 -> v3: a real migration, existing
         * rows keep everything and get "" (no version known).
         */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN failedVersion TEXT NOT NULL DEFAULT ''")
            }
        }

        @Volatile
        private var instance: DownloadDatabase? = null

        fun get(context: Context): DownloadDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    DownloadDatabase::class.java,
                    "supaspeed_downloads.db",
                ).addMigrations(MIGRATION_2_3, MIGRATION_3_4).fallbackToDestructiveMigration().build().also { instance = it }
            }
    }
}
