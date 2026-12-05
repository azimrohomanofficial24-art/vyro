package com.supaspeed.pro.ui.downloads

import android.net.Uri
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
 *  and a Retry button, instead of silently disappearing.
 *  [failedVersion] is the app version that produced the failure
 *  (FAILURE 1): blank for rows that failed before the stamp existed. */
data class FailedDownload(
    val id: Long,
    val title: String,
    val thumbnailUrl: String,
    val error: String,
    val failedVersion: String = "",
)

/**
 * Minimal queue interface (per task brief). The download-engine agent's
 * `com.supaspeed.pro.data.download.DownloadRepository` is adapted to
 * this interface — it adds byte-range pause/resume. The engine-backed
 * [com.supaspeed.pro.data.download.EngineDownloadQueue] is the only
 * implementation: it enqueues through the chunked engine into
 * /Download/VYRO, honours the user's Wi-Fi/mobile-data and speed
 * settings, and reports real progress. (The old system-DownloadManager
 * implementation was removed: its pause was only stop-and-re-enqueue,
 * and no caller used it anymore.)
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
        // The engine queue is the only implementation: every caller
        // constructs the ViewModel with EngineDownloadQueue.
        val q = queue as? com.supaspeed.pro.data.download.EngineDownloadQueue ?: return
        refreshFromEngine(q)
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
                            failedVersion = task.failedVersion,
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
