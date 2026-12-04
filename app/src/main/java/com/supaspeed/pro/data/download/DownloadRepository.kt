package com.supaspeed.pro.data.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.supaspeed.pro.data.model.VideoFormatInfo
import com.supaspeed.pro.data.model.VideoInfo
import com.supaspeed.pro.data.ytdlp.YtDlpBridge
import com.supaspeed.pro.settings.SettingsRepository
import com.supaspeed.pro.ui.components.VideoItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * The download engine's orchestrator (app-wide singleton).
 *
 * - Enqueues downloads, resolves the real media URL through the yt-dlp
 *   bridge, then hands the URL to [ChunkedDownloader] (parallel chunks,
 *   byte-range pause/resume, no speed cap).
 * - A video stream that carries no audio (YouTube 720p+ DASH) is
 *   downloaded together with the best audio stream in parallel, and the
 *   two are merged on-device by [MediaMerger] (ffmpeg stream copy) so
 *   1080p/4K downloads have audio. Combined (audio+video) streams and
 *   audio-only downloads take the single-stream path as before.
 * - Limits concurrent downloads from Settings: max tasks on Wi-Fi (default
 *   4) / on mobile data (default 2); pauses when mobile data is off and
 *   the phone is not on Wi-Fi.
 * - Persists every task in Room, so pause/resume survives app restarts.
 * - Posts progress through the foreground service and completion / failure
 *   notifications (notifications are ON by default).
 * - Deleted downloads go to a trash folder instead of disappearing, so
 *   the Trash screen can restore them.
 */
class DownloadRepository private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val dao = DownloadDatabase.get(appContext).downloadTaskDao()
    private val settingsRepo = SettingsRepository(appContext)
    private val bridge = YtDlpBridge()
    private val downloader = ChunkedDownloader()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** All tasks, newest first — the Downloads screen observes this. */
    val tasks: StateFlow<List<DownloadTaskEntity>> =
        dao.getAllFlow().stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val jobs = mutableMapOf<Long, kotlinx.coroutines.Job>()
    private val userPausedIds = mutableSetOf<Long>()
    private val queueMutex = Mutex()

    // Settings snapshot (refreshed from the Settings flow).
    @Volatile private var maxTasksWifi = 4
    @Volatile private var maxTasksMobile = 2
    @Volatile private var speedUnlimited = true
    @Volatile private var mobileDataAllowed = true
    @Volatile var notificationsEnabled = true
        private set

    @Volatile private var onWifi = true

    init {
        scope.launch { resetInterruptedTasks() }
        scope.launch {
            settingsRepo.settings.collect { s ->
                maxTasksWifi = s.maxTasksWifi
                maxTasksMobile = s.maxTasksMobile
                speedUnlimited = s.speedLimitUnlimited
                mobileDataAllowed = s.downloadViaMobileData
                notificationsEnabled = s.notificationsEnabled
            }
        }
        registerNetworkCallback()
    }

    private suspend fun resetInterruptedTasks() {
        // A download that was DOWNLOADING when the process died goes back to
        // QUEUED — its partial file is still on disk, so it resumes.
        dao.getActive().forEach { task ->
            if (task.statusEnum == DownloadStatus.DOWNLOADING) {
                dao.updateStatus(task.id, DownloadStatus.QUEUED.name)
            }
        }
        kickQueue()
    }

    // ------------------------------------------------------------------
    // Enqueue
    // ------------------------------------------------------------------

    /**
     * Enqueues a download. [formatId] is "a:<audio-id>" (e.g. "a:m4a-128",
     * "a:mp3-320") or "v:<height>" (e.g. "v:720", "v:0" = best available).
     * Returns the task id immediately; resolving + downloading run in the
     * background. [qualityLabel] is shown in the UI.
     */
    fun enqueue(
        video: VideoItem,
        formatId: String,
        qualityLabel: String,
        cookies: String? = null,
    ): Long {
        val dir = DownloadPaths.downloadDir(appContext).apply { mkdirs() }
        val placeholder = DownloadTaskEntity(
            videoId = video.id,
            title = video.title,
            thumbnailUrl = video.thumbnailUrl,
            webpageUrl = video.videoUrl,
            formatId = formatId,
            qualityLabel = qualityLabel,
            fileName = DownloadPaths.sanitizeFileName(video.title, "mp4"),
            filePath = File(dir, DownloadPaths.sanitizeFileName(video.title, "mp4")).path,
            cookies = cookies,
        )
        return enqueuePlaceholder(placeholder)
    }

    private fun enqueuePlaceholder(task: DownloadTaskEntity): Long {
        // Insert synchronously so the caller gets the real task id back.
        // Room insert is a single fast write; it runs on Dispatchers.IO.
        val id = runCatching {
            kotlinx.coroutines.runBlocking(Dispatchers.IO) { dao.insert(task) }
        }.getOrElse { -1L }
        if (id > 0) kickQueue()
        return id
    }

    // ------------------------------------------------------------------
    // Queue control
    // ------------------------------------------------------------------

    fun kickQueue() {
        scope.launch {
            queueMutex.withLock {
                val max = if (onWifi) maxTasksWifi else maxTasksMobile
                if (!onWifi && !mobileDataAllowed) return@launch
                var running = jobs.values.count { it.isActive }
                while (running < max) {
                    val next = dao.getNextQueued() ?: break
                    startJobLocked(next.id)
                    running++
                }
                if (jobs.values.any { it.isActive }) {
                    runCatching { DownloadService.start(appContext) }
                }
            }
        }
    }

    private fun startJobLocked(taskId: Long) {
        if (jobs[taskId]?.isActive == true) return
        jobs[taskId] = scope.launch { runDownload(taskId) }
    }

    fun pause(id: Long) {
        userPausedIds.add(id)
        jobs[id]?.cancel()
        scope.launch { dao.updateStatus(id, DownloadStatus.PAUSED.name) }
    }

    fun resume(id: Long) {
        userPausedIds.remove(id)
        scope.launch {
            dao.updateStatus(id, DownloadStatus.QUEUED.name)
            kickQueue()
        }
    }

    fun cancel(id: Long) {
        jobs[id]?.cancel()
        jobs.remove(id)
        scope.launch {
            val task = dao.getById(id)
            task?.let {
                deleteTempFiles(it)
                File(it.filePath).delete()
            }
            dao.deleteById(id)
        }
    }

    /** Deletes every temp file a download may have left behind (single
     *  .part file, the two part files of a merged download, a half-merged
     *  temp output). Called on cancel; pause keeps the part files so the
     *  download can resume. */
    private fun deleteTempFiles(task: DownloadTaskEntity) {
        File(task.filePath + PART_SUFFIX).delete()
        File(task.filePath + VIDEO_PART_SUFFIX).delete()
        File(task.filePath + AUDIO_PART_SUFFIX).delete()
        File(task.filePath + MERGED_TMP_SUFFIX).delete()
    }

    /** Moves a finished download to Trash (restorable from Settings). */
    fun deleteCompleted(id: Long) {
        scope.launch {
            val task = dao.getById(id) ?: return@launch
            val file = File(task.filePath)
            if (file.exists()) {
                val trash = DownloadPaths.trashDir(appContext).apply { mkdirs() }
                val dest = DownloadPaths.uniqueFile(trash, file.name)
                runCatching { file.renameTo(dest) }.onFailure {
                    runCatching { file.copyTo(dest, overwrite = true); file.delete() }
                }
            }
            dao.deleteById(id)
        }
    }

    fun localFile(id: Long): File? {
        val task = tasks.value.firstOrNull { it.id == id } ?: return null
        return File(task.filePath).takeIf { it.exists() }
    }

    // ------------------------------------------------------------------
    // Trash
    // ------------------------------------------------------------------

    fun listTrashFiles(): List<File> =
        DownloadPaths.trashDir(appContext).listFiles()
            ?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun restoreTrash(fileName: String): Boolean {
        val trash = File(DownloadPaths.trashDir(appContext), fileName)
        if (!trash.exists()) return false
        val dir = DownloadPaths.downloadDir(appContext).apply { mkdirs() }
        val dest = DownloadPaths.uniqueFile(dir, fileName)
        val moved = runCatching {
            trash.renameTo(dest) || run {
                trash.copyTo(dest, overwrite = true); trash.delete(); true
            }
        }.getOrDefault(false)
        if (!moved) return false
        scope.launch {
            dao.insert(
                DownloadTaskEntity(
                    videoId = dest.name,
                    title = dest.nameWithoutExtension,
                    thumbnailUrl = "",
                    webpageUrl = "",
                    fileName = dest.name,
                    filePath = dest.path,
                    totalBytes = dest.length(),
                    downloadedBytes = dest.length(),
                    status = DownloadStatus.COMPLETED.name,
                    completedAt = System.currentTimeMillis(),
                ),
            )
        }
        return true
    }

    fun deleteTrashForever(fileName: String): Boolean =
        File(DownloadPaths.trashDir(appContext), fileName).delete()

    fun emptyTrash() {
        listTrashFiles().forEach { it.delete() }
    }

    // ------------------------------------------------------------------
    // The actual download
    // ------------------------------------------------------------------

    private suspend fun runDownload(taskId: Long) {
        var task = dao.getById(taskId) ?: return
        try {
            // ---- 1. Resolve the real media URLs (only once per task). ----
            var audioUrl = task.audioDirectUrl
            if (task.directUrl.isBlank()) {
                dao.updateStatus(taskId, DownloadStatus.DOWNLOADING.name)
                val info = bridge.extractFormats(task.webpageUrl, task.cookies)
                val plan = resolvePlan(info, task.formatId)
                    ?: throw IllegalStateException("No downloadable format found for this video")
                val dir = DownloadPaths.downloadDir(appContext).apply { mkdirs() }
                val primary = when (plan) {
                    is DownloadPlan.AudioOnly -> plan.audio
                    is DownloadPlan.Video -> plan.video
                }
                val mergeAudio = (plan as? DownloadPlan.Video)?.audio
                // Container rule: MP4 cannot hold Opus/WebM audio and WebM
                // cannot hold AAC — ffmpeg's "-c copy" merge refuses those
                // pairs, so the merge failed at 100% and the download
                // vanished (FAILED rows were dropped from the UI). MKV
                // holds every codec pair, so any Opus/WebM stream forces
                // a .mkv output. Audio-only downloads keep their native
                // extension (no merge happens for them).
                val outExt = when {
                    mergeAudio != null &&
                        (mergeAudio.ext.equals("webm", ignoreCase = true) ||
                            mergeAudio.ext.equals("opus", ignoreCase = true)) -> "mkv"
                    plan is DownloadPlan.Video && primary.ext.equals("webm", ignoreCase = true) -> "mkv"
                    else -> primary.ext
                }
                val finalFile = DownloadPaths.uniqueFile(
                    dir, DownloadPaths.sanitizeFileName(info.title, outExt),
                )
                task = task.copy(
                    title = info.title,
                    thumbnailUrl = info.thumbnailUrl,
                    directUrl = primary.url,
                    formatId = primary.formatId,
                    qualityLabel = task.qualityLabel.ifBlank { primary.label },
                    fileName = finalFile.name,
                    filePath = finalFile.path,
                    audioDirectUrl = mergeAudio?.url ?: "",
                    audioFormatId = mergeAudio?.formatId ?: "",
                )
                dao.update(task)
                audioUrl = task.audioDirectUrl
            } else if (
                task.status == DownloadStatus.FAILED.name ||
                task.status == DownloadStatus.PAUSED.name
            ) {
                // ROUND 10 — the "download hoina" root cause: a failed or
                // paused task retried hours later reuses the stored direct
                // stream URLs, but YouTube's direct URLs expire after a
                // few hours — so the retry could NEVER succeed (probe
                // fails: "Could not read the file size from the server").
                // Re-resolve fresh URLs for the same format, keeping the
                // file path so finished part files resume instead of
                // re-downloading from zero.
                dao.updateStatus(taskId, DownloadStatus.DOWNLOADING.name)
                val info = bridge.extractFormats(task.webpageUrl, task.cookies)
                val plan = resolvePlan(info, task.formatId)
                    ?: throw IllegalStateException("No downloadable format found for this video")
                val primary = when (plan) {
                    is DownloadPlan.AudioOnly -> plan.audio
                    is DownloadPlan.Video -> plan.video
                }
                val mergeAudio = (plan as? DownloadPlan.Video)?.audio
                task = task.copy(
                    directUrl = primary.url,
                    formatId = primary.formatId,
                    audioDirectUrl = mergeAudio?.url ?: "",
                    audioFormatId = mergeAudio?.formatId ?: "",
                )
                dao.update(task)
                audioUrl = task.audioDirectUrl
            }
            val needsMerge = audioUrl.isNotBlank()
            var finalFile = File(task.filePath)

            // ---- 2. Probe size + Range support (video, and audio when merging). ----
            val videoProbe = downloader.probe(task.directUrl, task.cookies)
            if (videoProbe.totalBytes <= 0) {
                throw IllegalStateException("Could not read the file size from the server")
            }
            val audioProbe = if (needsMerge) downloader.probe(audioUrl, task.cookies) else null
            if (needsMerge && (audioProbe == null || audioProbe.totalBytes <= 0)) {
                throw IllegalStateException("Could not read the audio size from the server")
            }
            val totalBytes = videoProbe.totalBytes + (audioProbe?.totalBytes ?: 0L)
            dao.updateResolved(
                task.id, task.directUrl, task.formatId, task.qualityLabel,
                task.fileName, task.filePath, totalBytes,
                task.audioDirectUrl, task.audioFormatId, audioProbe?.totalBytes ?: -1L,
            )
            task = task.copy(totalBytes = totalBytes, audioTotalBytes = audioProbe?.totalBytes ?: -1L)

            // Already finished on a previous attempt (app died right at the
            // end). The merged file only ever appears via a successful
            // merge+rename, so an existing final file for a merge task is
            // complete by definition — its size is slightly below the
            // combined stream total (container overhead), so no >= check.
            if (needsMerge) {
                if (finalFile.exists() && finalFile.length() > 0) {
                    finishTask(task, totalBytes)
                    return
                }
            } else if (finalFile.exists() && finalFile.length() >= videoProbe.totalBytes) {
                finishTask(task, totalBytes)
                return
            }

            // ---- 3. Download (video + audio in parallel when merging). ----
            val cap = if (speedUnlimited) 0L else SPEED_CAP_LIMITED_BYTES_PER_SEC
            val chunkLists: Pair<List<Long>, List<Long>>?
            if (needsMerge) {
                chunkLists = downloadMerged(task, audioUrl, videoProbe, audioProbe!!, cap)
            } else {
                downloadSingle(task, videoProbe, cap)
                chunkLists = null
            }

            // ---- 4. Verify + finalize. ----
            if (needsMerge) {
                val videoPart = File(task.filePath + VIDEO_PART_SUFFIX)
                val audioPart = File(task.filePath + AUDIO_PART_SUFFIX)
                val audioTotal = audioProbe!!.totalBytes
                if (videoPart.length() < videoProbe.totalBytes ||
                    audioPart.length() < audioTotal
                ) {
                    throw IllegalStateException(
                        "Incomplete file (${videoPart.length() + audioPart.length()}/$totalBytes bytes)",
                    )
                }
                // Both streams are done: hold the bar at 99% while
                // merging (a stream copy, usually a few seconds). It
                // must not read 100% before the finished file exists —
                // that was the "red line finishes, video vanishes"
                // moment when the merge then failed.
                // ROUND 10: the merge runs under its own MERGING status
                // (not DOWNLOADING) so the UI can show it as the second
                // step — the same red line sweeps again under
                // "Rendering…" — instead of looking stuck at 99%.
                val (videoChunks, audioChunks) = chunkLists!!
                val mergingBytes = (totalBytes * 99 / 100).coerceAtLeast(0L)
                dao.updateProgress(
                    task.id, mergingBytes, totalBytes, 0, 0,
                    DownloadStatus.MERGING.name, chunkJson(videoChunks),
                )
                dao.updateAudioChunks(task.id, chunkJson(audioChunks))
                val mergedTmp = File(task.filePath + MERGED_TMP_SUFFIX)
                if (mergedTmp.exists()) mergedTmp.delete()
                var merged = MediaMerger.mergeVideoAudio(
                    videoPart, audioPart, mergedTmp, finalFile.extension,
                )
                var outFile = finalFile
                var outTmp = mergedTmp
                if (merged is MediaMerger.Result.Failure &&
                    task.filePath.endsWith(".mp4", ignoreCase = true)
                ) {
                    // Container mismatch (usually Opus/WebM audio, which
                    // MP4 cannot hold): retry the merge into .mkv, which
                    // accepts any codec pair. This also heals older tasks
                    // whose filePath still ends .mp4.
                    mergedTmp.delete()
                    outFile = File(task.filePath.substringBeforeLast('.') + ".mkv")
                    outTmp = File(outFile.path + MERGED_TMP_SUFFIX)
                    if (outTmp.exists()) outTmp.delete()
                    merged = MediaMerger.mergeVideoAudio(
                        videoPart, audioPart, outTmp, "mkv",
                    )
                }
                when (merged) {
                    is MediaMerger.Result.Success -> {
                        if (outFile.exists()) outFile.delete()
                        if (!outTmp.renameTo(outFile)) {
                            outTmp.copyTo(outFile, overwrite = true)
                            outTmp.delete()
                        }
                        videoPart.delete()
                        audioPart.delete()
                        if (outFile != finalFile) {
                            // Persist the new output path so Completed,
                            // the player and the notification all use it.
                            dao.updateResolved(
                                task.id, task.directUrl, task.formatId, task.qualityLabel,
                                outFile.name, outFile.path, totalBytes,
                                task.audioDirectUrl, task.audioFormatId, task.audioTotalBytes,
                            )
                            task = task.copy(fileName = outFile.name, filePath = outFile.path)
                            finalFile = outFile
                        }
                    }
                    is MediaMerger.Result.Failure -> {
                        // Short message only, but WITH the real reason:
                        // the old generic line hid every cause (a missing
                        // ffmpeg library, a bad stream pair, a real ffmpeg
                        // error all looked identical), so a failed merge
                        // could never be diagnosed from the phone. The
                        // detail is one short line, never a raw stderr dump.
                        val reason = merged.message
                            .lineSequence().firstOrNull().orEmpty()
                            .take(90).trim()
                        throw IllegalStateException(
                            "Could not combine video and audio" +
                                (if (reason.isNotBlank()) " ($reason)" else "") +
                                ". Try again, or pick a lower quality.",
                        )
                    }
                }
            } else {
                val partFile = File(task.filePath + PART_SUFFIX)
                val downloaded = partFile.length()
                if (downloaded < videoProbe.totalBytes) {
                    throw IllegalStateException("Incomplete file ($downloaded/${videoProbe.totalBytes} bytes)")
                }
                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
            }
            finishTask(task.copy(totalBytes = totalBytes), totalBytes)
        } catch (e: CancellationException) {
            // Pause (user or network) — partial files stay for resume; a
            // half-merged temp file is deleted, the two part files are kept
            // so the next run resumes the streams and merges again.
            File(task.filePath + MERGED_TMP_SUFFIX).delete()
            dao.updateStatus(taskId, DownloadStatus.PAUSED.name)
            throw e
        } catch (e: Exception) {
            val message = e.message ?: "Download failed"
            dao.updateStatus(taskId, DownloadStatus.FAILED.name, message)
            if (notificationsEnabled) {
                DownloadNotifier.showFailed(appContext, task, message)
            }
        } finally {
            jobs.remove(taskId)
            kickQueue()
        }
    }

    /**
     * Single-stream download (combined video, or audio-only) into the
     * .part file, with the same 500 ms progress persistence as before.
     * Returns the final per-chunk progress for resume.
     */
    private suspend fun downloadSingle(
        task: DownloadTaskEntity,
        probe: ChunkedDownloader.ProbeResult,
        speedCapBytesPerSec: Long,
    ): List<Long> {
        val partFile = File(task.filePath + PART_SUFFIX)
        var lastPersisted = 0L
        return downloader.download(
            url = task.directUrl,
            cookies = task.cookies,
            destFile = partFile,
            totalBytes = probe.totalBytes,
            supportsRange = probe.supportsRange,
            initialChunkProgress = parseChunkJson(task.chunkJson),
            speedLimitBytesPerSec = speedCapBytesPerSec,
        ) { progress ->
            val now = System.currentTimeMillis()
            if (now - lastPersisted >= 500L) {
                lastPersisted = now
                scope.launch {
                    dao.updateProgress(
                        task.id, progress.downloadedBytes, progress.totalBytes,
                        progress.speedBytesPerSec, progress.etaSeconds,
                        DownloadStatus.DOWNLOADING.name,
                        chunkJson(progress.chunkProgress),
                    )
                }
            }
        }
    }

    /**
     * Downloads the video-only and audio-only streams concurrently into
     * two part files, reporting combined progress (bytes / speed / ETA)
     * so the notification and Downloads screen still show one task.
     * Returns the final per-stream chunk progress (video, audio) for
     * resume. Pause/resume works per stream: each part file and each
     * chunk list is persisted separately.
     */
    private suspend fun downloadMerged(
        task: DownloadTaskEntity,
        audioUrl: String,
        videoProbe: ChunkedDownloader.ProbeResult,
        audioProbe: ChunkedDownloader.ProbeResult,
        speedCapBytesPerSec: Long,
    ): Pair<List<Long>, List<Long>> = coroutineScope {
        val videoPart = File(task.filePath + VIDEO_PART_SUFFIX)
        val audioPart = File(task.filePath + AUDIO_PART_SUFFIX)
        val totalBytes = videoProbe.totalBytes + audioProbe.totalBytes
        // The cap is per download; split it across the two streams so the
        // combined rate still honours the user's limit.
        val capPerStream = if (speedCapBytesPerSec > 0) speedCapBytesPerSec / 2 else 0L
        val lastPersisted = AtomicLong(0L)
        val videoProgress = AtomicReference<ChunkedDownloader.Progress?>(null)
        val audioProgress = AtomicReference<ChunkedDownloader.Progress?>(null)

        fun reportCombined() {
            val v = videoProgress.get() ?: return
            val a = audioProgress.get() ?: return
            val now = System.currentTimeMillis()
            if (now - lastPersisted.get() < 500L) return
            lastPersisted.set(now)
            val downloaded = v.downloadedBytes + a.downloadedBytes
            val speed = v.speedBytesPerSec + a.speedBytesPerSec
            val remaining = (totalBytes - downloaded).coerceAtLeast(0L)
            val eta = if (speed > 0) remaining / speed else -1L
            scope.launch {
                dao.updateProgress(
                    task.id, downloaded, totalBytes, speed, eta,
                    DownloadStatus.DOWNLOADING.name, chunkJson(v.chunkProgress),
                )
                dao.updateAudioChunks(task.id, chunkJson(a.chunkProgress))
            }
        }

        val videoChunks = async {
            downloader.download(
                url = task.directUrl,
                cookies = task.cookies,
                destFile = videoPart,
                totalBytes = videoProbe.totalBytes,
                supportsRange = videoProbe.supportsRange,
                initialChunkProgress = parseChunkJson(task.chunkJson),
                speedLimitBytesPerSec = capPerStream,
            ) { progress ->
                videoProgress.set(progress)
                reportCombined()
            }
        }
        val audioChunks = async {
            downloader.download(
                url = audioUrl,
                cookies = task.cookies,
                destFile = audioPart,
                totalBytes = audioProbe.totalBytes,
                supportsRange = audioProbe.supportsRange,
                initialChunkProgress = parseChunkJson(task.audioChunkJson),
                speedLimitBytesPerSec = capPerStream,
            ) { progress ->
                audioProgress.set(progress)
                reportCombined()
            }
        }
        videoChunks.await() to audioChunks.await()
    }

    private suspend fun finishTask(task: DownloadTaskEntity, total: Long) {
        val file = File(task.filePath)
        // Never mark a download completed unless the finished file is
        // really on disk with content. The old code used
        // file.length().coerceAtLeast(total), which stamped COMPLETED
        // (with a faked-up size) even when the file was missing — the
        // download then "vanished" from every list.
        if (!file.exists() || file.length() <= 0) {
            dao.updateStatus(task.id, DownloadStatus.FAILED.name, "Finished file is missing")
            if (notificationsEnabled) {
                DownloadNotifier.showFailed(appContext, task, "Finished file is missing")
            }
            return
        }
        dao.markCompleted(task.id, file.length(), total, System.currentTimeMillis())
        if (notificationsEnabled) {
            DownloadNotifier.showCompleted(appContext, task)
        }
    }

    /**
     * What a download actually fetches. A video download is either a
     * single combined stream, or a video-only stream paired with the audio
     * stream that [MediaMerger] will combine it with afterwards.
     */
    private sealed interface DownloadPlan {
        data class AudioOnly(val audio: VideoFormatInfo) : DownloadPlan
        data class Video(val video: VideoFormatInfo, val audio: VideoFormatInfo?) : DownloadPlan
    }

    /** Resolves an "a:<id>" / "v:<height>" spec to the streams to fetch. */
    private fun resolvePlan(info: VideoInfo, formatSpec: String): DownloadPlan? {
        return when {
            formatSpec.startsWith("a:") -> {
                val wanted = formatSpec.removePrefix("a:")
                val ext = when {
                    wanted.startsWith("m4a") -> "m4a"
                    wanted.startsWith("opus") -> "opus"
                    wanted.startsWith("mp3") -> null // best audio, real ext kept
                    else -> null
                }
                info.bestAudioFormat(ext)?.let { DownloadPlan.AudioOnly(it) }
            }
            formatSpec.startsWith("v:") -> {
                val height = formatSpec.removePrefix("v:").toIntOrNull() ?: 0
                info.pickVideoDownload(height, "mp4")?.let {
                    DownloadPlan.Video(it.video, it.audio)
                }
            }
            else -> info.pickVideoDownload(0, "mp4")?.let {
                DownloadPlan.Video(it.video, it.audio)
            } ?: info.bestAudioFormat()?.let { DownloadPlan.AudioOnly(it) }
        }
    }

    // ------------------------------------------------------------------
    // Network awareness (Wi-Fi 4 / Mobile 2, mobile-data switch)
    // ------------------------------------------------------------------

    private fun registerNetworkCallback() {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        onWifi = isWifiNow(cm)
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching {
            cm.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val wifi = isWifiNow(cm)
                    if (wifi != onWifi) {
                        onWifi = wifi
                        if (!wifi && !mobileDataAllowed) {
                            // Moved to mobile with mobile data off: pause.
                            tasks.value.forEach { task ->
                                if (task.statusEnum == DownloadStatus.DOWNLOADING) pause(task.id)
                            }
                        } else {
                            kickQueue()
                        }
                    }
                }

                override fun onLost(network: Network) {
                    onWifi = isWifiNow(cm)
                }
            })
        }
    }

    private fun isWifiNow(cm: ConnectivityManager): Boolean {
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return true
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun parseChunkJson(json: String?): List<Long> =
        json?.split(",")?.mapNotNull { it.toLongOrNull() } ?: emptyList()

    private fun chunkJson(chunks: List<Long>): String = chunks.joinToString(",")

    companion object {
        const val PART_SUFFIX = ".part"
        /** Part file for the video stream of a merged (video+audio) download. */
        const val VIDEO_PART_SUFFIX = ".video.part"
        /** Part file for the audio stream of a merged (video+audio) download. */
        const val AUDIO_PART_SUFFIX = ".audio.part"
        /** Temp output of the ffmpeg merge, renamed to the final file on success. */
        const val MERGED_TMP_SUFFIX = ".merged.tmp"
        /** 1 MB/s cap when the user turns "Unlimited" off. */
        const val SPEED_CAP_LIMITED_BYTES_PER_SEC = 1_048_576L

        @Volatile
        private var instance: DownloadRepository? = null

        fun get(context: Context): DownloadRepository =
            instance ?: synchronized(this) {
                instance ?: DownloadRepository(context.applicationContext).also { instance = it }
            }
    }
}
