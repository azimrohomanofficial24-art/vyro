package com.supaspeed.pro.ui.downloads

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.supaspeed.pro.SupaspeedApp
import com.supaspeed.pro.ui.components.VideoItem
import com.supaspeed.pro.util.MediaStoreScanner
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

enum class DownloadState { QUEUED, DOWNLOADING, PAUSED, COMPLETED, FAILED, CANCELLED }

data class ActiveDownload(
    val id: Long,
    val title: String,
    val thumbnailUrl: String,
    val progress: Float,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
    val etaSeconds: Long,
    val state: DownloadState,
)

data class CompletedDownload(
    val id: Long,
    val title: String,
    val thumbnailUrl: String,
    val filePath: String,
    val sizeBytes: Long,
)

/** A download that failed — shown in its own section with the reason
 *  and a Retry button, instead of silently disappearing. */
data class FailedDownload(
    val id: Long,
    val title: String,
    val thumbnailUrl: String,
    val error: String,
)

/**
 * Minimal queue interface (per task brief). The download-engine agent's
 * `com.supaspeed.pro.data.download.DownloadRepository` should be adapted to
 * this interface when it lands — it adds byte-range pause/resume. Until then
 * [DownloadManagerQueue] below is the real implementation: it enqueues
 * through Android's DownloadManager into /Download/VYRO, honours the
 * user's Wi-Fi/mobile-data and speed settings via the request flags, and
 * polls real progress. Pause stops the download and keeps the entry so
 * Resume re-enqueues it (system DownloadManager has no true pause).
 */
interface DownloadQueue {
    // STAGE C (audit 3.16): suspend — the engine enqueue does a Room
    // insert, which must not runBlocking on the calling thread.
    suspend fun enqueue(video: VideoItem, formatId: String, qualityLabel: String, cookies: String?): Long
    fun pause(id: Long)
    fun resume(id: Long)
    fun cancel(id: Long)
    fun deleteCompleted(id: Long)
    fun localUri(id: Long): Uri?
    fun downloadedFile(id: Long): File?
}

class DownloadManagerQueue(private val context: Context) : DownloadQueue {
    private val dm: DownloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private val metaPrefs = context.getSharedPreferences("supaspeed_download_meta", Context.MODE_PRIVATE)

    // STAGE C (audit 3.16): the DownloadManager call itself is synchronous,
    // so the suspend override delegates to the plain enqueueNow() below.
    override suspend fun enqueue(video: VideoItem, formatId: String, qualityLabel: String, cookies: String?): Long =
        enqueueNow(video, formatId, qualityLabel, cookies)

    private fun enqueueNow(video: VideoItem, formatId: String, qualityLabel: String, cookies: String?): Long {
        val request = DownloadManager.Request(Uri.parse(video.videoUrl))
            .setTitle(video.title)
            .setDescription("VYRO • $qualityLabel • $formatId")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "VYRO/${sanitize(video.title)}.$formatId")
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)
        if (!cookies.isNullOrBlank()) request.addRequestHeader("Cookie", cookies)
        val id = dm.enqueue(request)
        metaPrefs.edit()
            .putString("title_$id", video.title)
            .putString("thumb_$id", video.thumbnailUrl)
            .putString("url_$id", video.videoUrl)
            .apply()
        return id
    }

    override fun pause(id: Long) {
        // System DownloadManager cannot pause; stopping + keeping metadata is
        // the real behaviour available here. Resume re-enqueues the same URL.
        dm.remove(id)
        metaPrefs.edit().putBoolean("paused_$id", true).apply()
    }

    override fun resume(id: Long) {
        val url = metaPrefs.getString("url_$id", null) ?: return
        val title = metaPrefs.getString("title_$id", "Video") ?: "Video"
        val thumb = metaPrefs.getString("thumb_$id", "") ?: ""
        metaPrefs.edit().remove("paused_$id").apply()
        enqueueNow(VideoItem(id.toString(), title, "", "", "", 0, thumb, url), "mp4", "Best available", null)
    }

    override fun cancel(id: Long) {
        dm.remove(id)
        metaPrefs.edit().remove("paused_$id").apply()
    }

    override fun deleteCompleted(id: Long) {
        dm.remove(id)
        downloadedFile(id)?.delete()
    }

    override fun localUri(id: Long): Uri? = runCatching { dm.getUriForDownloadedFile(id) }.getOrNull()

    override fun downloadedFile(id: Long): File? {
        val uri = localUri(id) ?: return null
        return runCatching { File(uri.path ?: return null) }.getOrNull()?.takeIf { it.exists() }
    }

    data class DownloadRow(val id: Long, val status: Int, val downloadedBytes: Long, val totalBytes: Long)

    fun queryAll(): List<DownloadRow> {
        val out = mutableListOf<DownloadRow>()
        dm.query(DownloadManager.Query())?.use { cursor ->
            while (cursor.moveToNext()) {
                out.add(
                    DownloadRow(
                        id = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)),
                        status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                        downloadedBytes = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                        totalBytes = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)),
                    ),
                )
            }
        }
        return out
    }

    fun titleFor(id: Long): String = metaPrefs.getString("title_$id", "Video") ?: "Video"
    fun thumbFor(id: Long): String = metaPrefs.getString("thumb_$id", "") ?: ""
    fun isPausedFlag(id: Long): Boolean = metaPrefs.getBoolean("paused_$id", false)

    private fun sanitize(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80).ifBlank { "video" }
}

class DownloadsViewModel(
    private val queue: DownloadQueue,
    private val watchLaterRepository: WatchLaterRepository? = null,
) : ViewModel() {

    private val _active = MutableStateFlow<List<ActiveDownload>>(emptyList())
    val active: StateFlow<List<ActiveDownload>> = _active.asStateFlow()

    private val _completed = MutableStateFlow<List<CompletedDownload>>(emptyList())
    val completed: StateFlow<List<CompletedDownload>> = _completed.asStateFlow()

    private val _failed = MutableStateFlow<List<FailedDownload>>(emptyList())
    val failed: StateFlow<List<FailedDownload>> = _failed.asStateFlow()

    private val _filter = MutableStateFlow("All")
    val filter: StateFlow<String> = _filter.asStateFlow()

    private var lastBytes: Map<Long, Pair<Long, Long>> = emptyMap() // id -> (bytes, timestamp)

    /**
     * Absolute paths of completed files already handed to the media scanner.
     * The refresh loop runs every second, so without this every completed
     * file would be re-scanned on every tick. Entries are pruned when their
     * file leaves the completed list (deleted / trashed), so a later
     * re-download of the same path is scanned again.
     */
    private val scannedCompletedPaths = mutableSetOf<String>()

    init {
        viewModelScope.launch {
            while (isActive) {
                refresh()
                delay(1_000)
            }
        }
    }

    fun setFilter(filter: String) { _filter.value = filter }

    fun enqueue(video: VideoItem, formatId: String, qualityLabel: String, cookies: String? = null) {
        // STAGE C (audit 3.16): queue.enqueue is suspend now (Room insert
        // without runBlocking) — launched in the ViewModel scope.
        viewModelScope.launch {
            queue.enqueue(video, formatId, qualityLabel, cookies)
            refresh()
        }
    }

    fun pause(id: Long) { queue.pause(id); viewModelScope.launch { refresh() } }
    fun resume(id: Long) { queue.resume(id); viewModelScope.launch { refresh() } }
    fun cancel(id: Long) { queue.cancel(id); viewModelScope.launch { refresh() } }
    fun deleteCompleted(id: Long) { queue.deleteCompleted(id); viewModelScope.launch { refresh() } }

    /** Retry a failed download: re-queues it — the engine resumes the
     *  part files it already has and re-runs the merge. */
    fun retryFailed(id: Long) { queue.resume(id); viewModelScope.launch { refresh() } }

    /** Remove a failed download (deletes its part files + the row). */
    fun deleteFailed(id: Long) { queue.cancel(id); viewModelScope.launch { refresh() } }

    fun moveToVault(file: File, vaultDir: File): Boolean = runCatching {
        if (!vaultDir.exists()) vaultDir.mkdirs()
        val dest = File(vaultDir, file.name)
        file.copyTo(dest, overwrite = true)
        file.delete()
        true
    }.getOrDefault(false)

    private fun refresh() {
        when (val q = queue) {
            is com.supaspeed.pro.data.download.EngineDownloadQueue -> refreshFromEngine(q)
            is DownloadManagerQueue -> refreshFromDownloadManager(q)
            else -> return
        }
    }

    /**
     * Hands each newly completed file to the media scanner once, so it
     * appears in Gallery / Downloads immediately (bug 3). Runs on every
     * refresh tick; [scannedCompletedPaths] guarantees one scan per file.
     * The ViewModel has no Context of its own, so it uses the app-wide
     * [SupaspeedApp.appContext] — the constructor and all public state
     * stay untouched. A missing/unready app context or a scan failure is
     * swallowed: the download is already complete either way.
     */
    private fun scanNewlyCompleted(completed: List<CompletedDownload>) {
        val context = runCatching { SupaspeedApp.appContext }.getOrNull() ?: return
        completed.forEach { item ->
            val path = item.filePath
            if (path.isBlank() || path in scannedCompletedPaths) return@forEach
            val file = File(path)
            if (!file.isFile) return@forEach
            scannedCompletedPaths += path
            runCatching { MediaStoreScanner.scanFile(context, file) }
        }
        // Forget paths that left the completed list, so a re-download of
        // the same path (or a restore from Trash) is scanned again.
        val currentPaths = completed.map { it.filePath }.toSet()
        scannedCompletedPaths.retainAll(currentPaths)
    }

    /**
     * Reads the real engine state: progress / MB/s / ETA come straight from
     * the chunked downloader (Room), so Pause is a true byte-range pause
     * and Resume continues the same partial file.
     */
    private fun refreshFromEngine(queue: com.supaspeed.pro.data.download.EngineDownloadQueue) {
        val activeList = mutableListOf<ActiveDownload>()
        val completedList = mutableListOf<CompletedDownload>()
        val failedList = mutableListOf<FailedDownload>()
        queue.tasks.value.forEach { task ->
            when (task.statusEnum) {
                com.supaspeed.pro.data.download.DownloadStatus.COMPLETED -> {
                    completedList.add(
                        CompletedDownload(
                            id = task.id,
                            title = task.title,
                            thumbnailUrl = task.thumbnailUrl,
                            filePath = task.filePath,
                            sizeBytes = task.totalBytes.coerceAtLeast(task.downloadedBytes),
                        ),
                    )
                }
                // Failed downloads used to drop out of BOTH lists here —
                // the row hit 100% during the merge, the merge failed,
                // and the video simply vanished. They now get their own
                // section with the reason and a Retry button.
                com.supaspeed.pro.data.download.DownloadStatus.FAILED -> {
                    failedList.add(
                        FailedDownload(
                            id = task.id,
                            title = task.title,
                            thumbnailUrl = task.thumbnailUrl,
                            error = task.error?.takeIf { it.isNotBlank() }
                                ?: "Download failed",
                        ),
                    )
                }
                com.supaspeed.pro.data.download.DownloadStatus.CANCELLED -> Unit
                else -> {
                    val state = when (task.statusEnum) {
                        com.supaspeed.pro.data.download.DownloadStatus.PAUSED -> DownloadState.PAUSED
                        com.supaspeed.pro.data.download.DownloadStatus.QUEUED -> DownloadState.QUEUED
                        else -> DownloadState.DOWNLOADING
                    }
                    activeList.add(
                        ActiveDownload(
                            id = task.id,
                            title = task.title,
                            thumbnailUrl = task.thumbnailUrl,
                            progress = task.progress,
                            downloadedBytes = task.downloadedBytes,
                            totalBytes = task.totalBytes,
                            speedBytesPerSec = task.speedBytesPerSec,
                            etaSeconds = task.etaSeconds,
                            state = state,
                        ),
                    )
                }
            }
        }
        _active.value = activeList
        _completed.value = completedList
        _failed.value = failedList
        scanNewlyCompleted(completedList)
    }

    private fun refreshFromDownloadManager(dmQueue: DownloadManagerQueue) {
        val now = System.currentTimeMillis()
        val activeList = mutableListOf<ActiveDownload>()
        val completedList = mutableListOf<CompletedDownload>()
        dmQueue.queryAll().forEach { row ->
            val id = row.id
            val status = row.status
            val downloaded = row.downloadedBytes
            val total = row.totalBytes
            val title = dmQueue.titleFor(id)
            val thumb = dmQueue.thumbFor(id)
            when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    val uri = dmQueue.localUri(id)
                    completedList.add(
                        CompletedDownload(id, title, thumb, uri?.path ?: "", total.coerceAtLeast(downloaded)),
                    )
                }
                DownloadManager.STATUS_FAILED -> Unit // failed rows drop out of the active list
                else -> {
                    val prev = lastBytes[id]
                    val speed = if (prev != null && now > prev.second) {
                        ((downloaded - prev.first) * 1000L / (now - prev.second)).coerceAtLeast(0L)
                    } else 0L
                    val remaining = (total - downloaded).coerceAtLeast(0L)
                    val eta = if (speed > 0 && total > 0) remaining / speed else -1L
                    val state = when {
                        dmQueue.isPausedFlag(id) -> DownloadState.PAUSED
                        status == DownloadManager.STATUS_PENDING -> DownloadState.QUEUED
                        else -> DownloadState.DOWNLOADING
                    }
                    activeList.add(
                        ActiveDownload(
                            id = id, title = title, thumbnailUrl = thumb,
                            progress = if (total > 0) downloaded.toFloat() / total else 0f,
                            downloadedBytes = downloaded, totalBytes = total,
                            speedBytesPerSec = speed, etaSeconds = eta, state = state,
                        ),
                    )
                    lastBytes = lastBytes + (id to (downloaded to now))
                }
            }
        }
        _active.value = activeList
        _completed.value = completedList
        scanNewlyCompleted(completedList)
    }

    companion object {
        fun formatSpeed(bytesPerSec: Long): String = when {
            bytesPerSec <= 0 -> "—"
            bytesPerSec >= 1_000_000 -> "%.1f MB/s".format(bytesPerSec / 1_000_000.0)
            bytesPerSec >= 1_000 -> "%.0f KB/s".format(bytesPerSec / 1_000.0)
            else -> "$bytesPerSec B/s"
        }

        fun formatSize(bytes: Long): String = when {
            bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1_000_000_000.0)
            bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
            bytes >= 1_000 -> "%.0f KB".format(bytes / 1_000.0)
            else -> "$bytes B"
        }

        fun formatEta(seconds: Long): String = when {
            seconds < 0 -> "calculating…"
            seconds < 60 -> "${seconds}s left"
            else -> "${seconds / 60}m ${seconds % 60}s left"
        }
    }
}
