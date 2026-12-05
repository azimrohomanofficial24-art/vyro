package com.supaspeed.pro.data.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.supaspeed.pro.BuildConfig
import com.supaspeed.pro.data.cookies.CookieStore
import com.supaspeed.pro.data.model.VideoFormatInfo
import com.supaspeed.pro.data.model.VideoInfo
import com.supaspeed.pro.data.ytdlp.YtDlpBridge
import com.supaspeed.pro.settings.SettingsRepository
import com.supaspeed.pro.ui.components.VideoItem
import com.supaspeed.pro.util.VyroLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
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
    // STAGE F (audit §2.5 P0, item 11): per-host cookie store — the
    // browser session survives restarts without one host's cookies ever
    // being sent to another host.
    private val cookieStore = CookieStore(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** All tasks, newest first — the Downloads screen observes this. */
    val tasks: StateFlow<List<DownloadTaskEntity>> =
        dao.getAllFlow().stateIn(scope, SharingStarted.Eagerly, emptyList())

    // STAGE C (audit 3.6): jobs is a ConcurrentHashMap — pause(), cancel()
    // and the runDownload finally block mutate it from other Dispatchers.IO
    // coroutines while kickQueue() reads it under queueMutex. A plain
    // HashMap risked ConcurrentModificationException and lost jobs.
    private val jobs = ConcurrentHashMap<Long, Job>()
    // STAGE C (audit 3.6): userPausedIds was written and NEVER read (dead
    // state) — removed. What replaces it: networkPausedIds below, which IS
    // read — the ids the network callback paused on loss, so onAvailable
    // can auto-resume exactly those tasks.
    private val networkPausedIds = ConcurrentHashMap.newKeySet<Long>()
    private val queueMutex = Mutex()
    // STAGE C (audit 3.5): serialises the fire-and-forget progress writes
    // (kotlinx Mutex is FIFO-fair, so ticks persist in launch order and a
    // stale tick can never regress a newer one).
    private val progressMutex = Mutex()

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
        // STAGE C (audit 3.8): a task killed mid-MERGE goes back to QUEUED
        // too (its part files are intact, so the merge just re-runs) —
        // MERGING rows were previously orphaned forever. FAILED tasks stay
        // FAILED: no silent auto-retry; a manual retry (resume) still works.
        dao.getActive().forEach { task ->
            if (task.statusEnum == DownloadStatus.DOWNLOADING ||
                task.statusEnum == DownloadStatus.MERGING
            ) {
                dao.updateStatus(task.id, DownloadStatus.QUEUED.name)
                // Fresh retry budget in the new process (audit 3.8).
                dao.updateRetryCount(task.id, 0)
            }
        }
        // STAGE C (audit 3.12): sweep orphan temp files before the queue
        // starts — no job is running yet, so nothing live can be deleted.
        sweepOrphanTempFiles()
        kickQueue()
    }

    /**
     * STAGE C (audit 3.12): deletes stale temp files (*.part,
     * *.video.part, *.audio.part, *.merged.tmp — including the
     * ".mkv.merged.tmp" variant the .mp4->.mkv merge retry writes) that
     * belong to no task that can still resume or retry. Runs once at
     * startup, before any job starts.
     */
    private suspend fun sweepOrphanTempFiles() {
        val keepOwners = dao.getResumeableFilePaths().toSet()
        // Longest suffixes first: ".part" also matches ".video.part".
        val tempSuffixes = listOf(
            VIDEO_PART_SUFFIX, AUDIO_PART_SUFFIX, MERGED_TMP_SUFFIX, PART_SUFFIX,
        )
        for (dir in DownloadPaths.allDownloadDirs(appContext)) {
            val files = runCatching { dir.listFiles() }.getOrNull() ?: continue
            for (f in files) {
                if (!f.isFile) continue
                val suffix = tempSuffixes.firstOrNull { f.name.endsWith(it) } ?: continue
                val owner = File(dir, f.name.removeSuffix(suffix)).path
                if (owner !in keepOwners) {
                    f.delete()
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Enqueue
    // ------------------------------------------------------------------

    /**
     * Enqueues a download. [formatId] is "a:<audio-id>" (e.g. "a:m4a-128",
     * "a:mp3-320") or "v:<height>" (e.g. "v:720", "v:0" = best available).
     * Returns the task id; resolving + downloading run in the background.
     * [qualityLabel] is shown in the UI.
     *
     * STAGE C (audit 3.16): a suspend fun now — the old runBlocking Room
     * insert blocked the calling (UI) thread. Callers launch it from
     * their own scope (MainActivity doEnqueue, DownloadsViewModel).
     * STAGE C (audit 3.19): enqueuing the same video + quality while an
     * active task exists returns the existing task id instead of a
     * duplicate row.
     */
    suspend fun enqueue(
        video: VideoItem,
        formatId: String,
        qualityLabel: String,
        cookies: String? = null,
    ): Long {
        val existing = dao.findActiveByVideoAndLabel(video.id, qualityLabel)
        if (existing != null) return existing.id
        // STAGE C (audit 3.14): the download directory is pinned per task
        // at enqueue time — the placeholder filePath below already lives
        // in it, and runDownload reuses that path's parent instead of
        // re-deriving the directory from the current permission state.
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
        // STAGE F: persist the browser session cookies under the video
        // URL's host, so a signed-in session survives restart. The Room
        // row keeps its own copy (task.cookies) as the fallback for
        // already-enqueued tasks.
        if (!cookies.isNullOrBlank()) {
            cookieStore.save(CookieStore.hostOf(video.videoUrl), cookies)
        }
        return enqueuePlaceholder(placeholder)
    }

    private suspend fun enqueuePlaceholder(task: DownloadTaskEntity): Long {
        // Insert on the caller's coroutine (suspend DAO) — no runBlocking.
        val id = runCatching { dao.insert(task) }.getOrElse { -1L }
        if (id > 0) {
            VyroLog.event(
                "repository", "enqueue", "id" to id,
                "label" to task.qualityLabel, "title" to task.title.take(60),
            )
            kickQueue()
        }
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

    /**
     * STAGE C (audit 3.7): status guard — pause only applies to a task
     * that is actually running or waiting (DOWNLOADING / MERGING /
     * QUEUED). Pausing a COMPLETED or FAILED row is ignored (it used to
     * mark finished downloads PAUSED).
     */
    fun pause(id: Long) {
        // A manual pause wins over a network pause: the task must NOT be
        // auto-resumed when the network returns.
        networkPausedIds.remove(id)
        jobs[id]?.cancel()
        scope.launch {
            // STAGE C (audit 3.6/3.7): serialised with kickQueue() so a
            // pause cannot lose to a job starting in the same instant
            // (kickQueue only starts QUEUED rows — a row paused first is
            // never started; a row started first gets its job cancelled
            // above and its handler marks it PAUSED).
            queueMutex.withLock {
                val task = dao.getById(id) ?: return@withLock
                if (task.statusEnum == DownloadStatus.DOWNLOADING ||
                    task.statusEnum == DownloadStatus.MERGING ||
                    task.statusEnum == DownloadStatus.QUEUED
                ) {
                    dao.updateStatus(id, DownloadStatus.PAUSED.name)
                    VyroLog.event("repository", "pause", "id" to id)
                }
            }
        }
    }

    /** Pause caused by the network (loss, or mobile data disallowed):
     *  like [pause], but the id is remembered so [registerNetworkCallback]'s
     *  onAvailable can auto-resume exactly these tasks. */
    private fun pauseForNetwork(id: Long) {
        pause(id)
        // pause() removes the id (manual-pause semantics) — re-add it:
        // this pause came from the network.
        networkPausedIds.add(id)
    }

    /**
     * STAGE C (audit 3.7/3.8): status guard + fresh retry budget. Resume
     * only applies to PAUSED or FAILED rows — resuming a running or
     * finished task is ignored. FAILED is resumable by design: it is the
     * manual retry path (retryFailed in the ViewModel), and it resets the
     * persisted retry counter so the retry gets 3 fresh attempts.
     */
    fun resume(id: Long) {
        networkPausedIds.remove(id)
        scope.launch {
            // STAGE C (audit 3.6/3.7): serialised with kickQueue() like
            // pause() above, so the re-queue cannot interleave with a
            // concurrent pause.
            queueMutex.withLock {
                val task = dao.getById(id) ?: return@withLock
                if (task.statusEnum != DownloadStatus.PAUSED &&
                    task.statusEnum != DownloadStatus.FAILED
                ) {
                    return@withLock
                }
                dao.updateRetryCount(id, 0)
                dao.updateStatus(id, DownloadStatus.QUEUED.name)
                VyroLog.event("repository", "resume", "id" to id)
            }
            kickQueue()
        }
    }

    /**
     * STAGE C (audit 3.7): cancel the job, AWAIT its termination, THEN
     * delete the temp files + row. The old code deleted files under a
     * still-running job, which could recreate them (or have the merger
     * rename a file cancel had just deleted), and the job's
     * CancellationException handler then wrote PAUSED for a deleted row.
     * Status guard: cancelling a COMPLETED row is ignored — completed
     * downloads are removed via [deleteCompleted], not cancel.
     */
    fun cancel(id: Long) {
        networkPausedIds.remove(id)
        scope.launch {
            val job = jobs[id]
            if (job != null) {
                job.cancel()
                // Await termination: the job's finally (jobs.remove,
                // kickQueue) and its CancellationException handler (which
                // deletes the merged temp file and marks PAUSED) both run
                // before join() returns, so nothing below races them.
                runCatching { job.join() }
            }
            val task = dao.getById(id) ?: return@launch
            if (task.statusEnum == DownloadStatus.COMPLETED) return@launch
            deleteTempFiles(task)
            File(task.filePath).delete()
            dao.deleteById(id)
            VyroLog.event("repository", "cancel", "id" to id)
        }
    }

    /**
     * STAGE C (audit 3.10): pause every active download. Used by
     * [DownloadService] ACTION_STOP — stopping the service must stop the
     * downloads, not just hide the notification.
     */
    fun pauseAllActive() {
        scope.launch {
            dao.getActive().forEach { pause(it.id) }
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
        deleteMergedTmpFiles(task)
    }

    /**
     * Deletes the half-merged temp output(s). STAGE C (audit 3.12): the
     * .mp4->.mkv merge retry writes "<base>.mkv.merged.tmp" — a different
     * name from "<path>.merged.tmp" that was never deleted before.
     */
    private fun deleteMergedTmpFiles(task: DownloadTaskEntity) {
        File(task.filePath + MERGED_TMP_SUFFIX).delete()
        val base = task.filePath.substringBeforeLast('.', "")
        if (base.isNotEmpty() && base != task.filePath) {
            File("$base.mkv$MERGED_TMP_SUFFIX").delete()
        }
    }

    /**
     * Moves a finished download to Trash (restorable from Settings).
     * STAGE C (audit 3.18): atomic — the Room row is deleted ONLY when
     * the file move actually succeeded. The old code deleted the row even
     * when the move failed (and its renameTo-false fallback never ran,
     * because renameTo returns false instead of throwing), orphaning the
     * file with no row. On a failed move the row stays, so the user can
     * retry the delete.
     */
    fun deleteCompleted(id: Long) {
        scope.launch {
            val task = dao.getById(id) ?: return@launch
            val file = File(task.filePath)
            var moved = true
            if (file.exists()) {
                val trash = DownloadPaths.trashDir(appContext).apply { mkdirs() }
                val dest = DownloadPaths.uniqueFile(trash, file.name)
                moved = runCatching {
                    if (file.renameTo(dest)) true
                    else {
                        file.copyTo(dest, overwrite = true)
                        file.delete()
                        true
                    }
                }.getOrDefault(false)
            }
            if (moved) dao.deleteById(id)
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

    /**
     * Restores a trashed file to Downloads. STAGE C (audit 3.18): the file
     * move is verified synchronously before returning true (rename, or
     * copy + delete when rename fails) — a failed move returns false and
     * no row is created. The Room insert still lands asynchronously right
     * after (same scope); the Downloads screen observes the tasks Flow,
     * so the restored row appears as soon as the insert completes. The
     * caller (TrashScreen) ignores the return value and refreshes its
     * file list, so no signature change was needed.
     */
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
        VyroLog.event("repository", "start", "id" to taskId, "title" to task.title.take(60))
        // STAGE C (audit 3.4): set on the first loop iteration when the
        // re-resolve below picked a different format than the task was
        // downloading — the old resume state is then invalid and reset
        // after the probe.
        var pendingFormatReset = false
        // STAGE F: host-scoped cookies for the resolve step. The stored
        // cookies for the page's host win; task.cookies is the fallback
        // for rows enqueued before the per-host store existed (their
        // cookies were captured from this same page URL at enqueue time).
        val resolveCookies = cookiesForUrl(task.webpageUrl) ?: task.cookies
        try {
            // ---- 1. Resolve the real media URLs. ----
            // STAGE C (audit 3.4): the Round-10 re-resolve was DEAD CODE —
            // it only ran for FAILED/PAUSED rows, but resume() and
            // resetInterruptedTasks() always set QUEUED first, so no path
            // ever entered runDownload with that status and every retry
            // probed the EXPIRED stored URL. Now EVERY (re)start with a
            // stored URL re-resolves fresh URLs BEFORE the probe (a first
            // start with a blank URL resolves as before). Cost: one yt-dlp
            // extract per resume; correctness: retries can actually work.
            var audioUrl = task.audioDirectUrl
            if (task.directUrl.isBlank()) {
                dao.updateStatus(taskId, DownloadStatus.DOWNLOADING.name)
                val info = bridge.resolveUrl(task.webpageUrl, resolveCookies)
                val plan = resolvePlan(info, task.formatId)
                    ?: throw IllegalStateException("No downloadable format found for this video")
                // STAGE C (audit 3.14): reuse the directory pinned at
                // enqueue time (the placeholder filePath's parent) — never
                // re-derive it from the current permission state.
                val dir = pinnedDirFor(task).apply { mkdirs() }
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
            } else {
                // Retry / crash-restart with a stored URL: re-resolve
                // fresh URLs for the same format, keeping the file path so
                // finished part files resume instead of re-downloading
                // from zero. YouTube's direct URLs expire after a few
                // hours, so the stored ones are unusable by now.
                dao.updateStatus(taskId, DownloadStatus.DOWNLOADING.name)
                val info = bridge.resolveUrl(task.webpageUrl, resolveCookies)
                val plan = reResolvePlan(info, task)
                    ?: throw IllegalStateException("No downloadable format found for this video")
                val primary = when (plan) {
                    is DownloadPlan.AudioOnly -> plan.audio
                    is DownloadPlan.Video -> plan.video
                }
                val mergeAudio = (plan as? DownloadPlan.Video)?.audio
                // A different format (or a different audio stream) means
                // the old part files / chunk offsets belong to another
                // stream — reset resume state after the probe.
                pendingFormatReset =
                    primary.formatId != task.formatId ||
                        (mergeAudio?.formatId ?: "") != task.audioFormatId
                var newFilePath = task.filePath
                if (pendingFormatReset) {
                    // The new format's container may differ too (e.g.
                    // mp4 -> webm): move the output path to the matching
                    // extension in the same pinned directory. Safe here
                    // because resume state is reset and nothing has been
                    // downloaded for the new format yet.
                    val newOutExt = when {
                        mergeAudio != null &&
                            (mergeAudio.ext.equals("webm", ignoreCase = true) ||
                                mergeAudio.ext.equals("opus", ignoreCase = true)) -> "mkv"
                        plan is DownloadPlan.Video && primary.ext.equals("webm", ignoreCase = true) -> "mkv"
                        else -> primary.ext
                    }
                    val currentExt = task.filePath.substringAfterLast('.', "")
                    if (!newOutExt.equals(currentExt, ignoreCase = true)) {
                        val dir = pinnedDirFor(task).apply { mkdirs() }
                        val renamed = DownloadPaths.uniqueFile(
                            dir,
                            DownloadPaths.sanitizeFileName(task.title, newOutExt),
                        )
                        newFilePath = renamed.path
                    }
                }
                task = task.copy(
                    directUrl = primary.url,
                    formatId = primary.formatId,
                    audioDirectUrl = mergeAudio?.url ?: "",
                    audioFormatId = mergeAudio?.formatId ?: "",
                    fileName = File(newFilePath).name,
                    filePath = newFilePath,
                )
                dao.update(task)
                audioUrl = task.audioDirectUrl
            }
            val needsMerge = audioUrl.isNotBlank()
            // FAILURE 1 (2026-12-05): cookies for the media URLs go
            // through [cookiesForMediaUrl], not the exact-host-only
            // [cookiesForUrl]. The session cookies were captured under
            // the page host (e.g. instagram.com) but the media lives on
            // the platform's CDN (e.g. cdninstagram.com), which has no
            // stored entry of its own — exact-host lookup sent nothing
            // there, so a sign-in-gated stream came back as an HTML
            // error page. The CDN fallback sends the page host's
            // cookies ONLY to that same platform's CDN hosts, never to
            // another platform.
            val videoCookies = cookiesForMediaUrl(task.webpageUrl, task.directUrl)
            val audioCookies = if (audioUrl.isNotBlank()) cookiesForMediaUrl(task.webpageUrl, audioUrl) else null
            var finalFile = File(task.filePath)

            // ---- 2. Probe + 3. Download, with back-off retries. ----
            // STAGE C (audit 3.8): transient probe/download failures retry
            // with exponential back-off (2s/4s/8s, max 3 attempts). The
            // counter is persisted in the row (task.retryCount) and reset
            // on success / manual retry / crash-restart. Cancellation
            // (pause) is never retried — it propagates immediately.
            var videoProbe: ChunkedDownloader.ProbeResult? = null
            var audioProbe: ChunkedDownloader.ProbeResult? = null
            var totalBytes = 0L
            var chunkLists: Pair<List<Long>, List<Long>>? = null
            var attempt = task.retryCount
            while (true) {
                try {
                    // Probe size + Range support (video, and audio when merging).
                    val vp = downloader.probe(task.directUrl, videoCookies)
                    if (vp.totalBytes <= 0) {
                        throw IllegalStateException("Could not read the file size from the server")
                    }
                    val ap = if (needsMerge) downloader.probe(audioUrl, audioCookies) else null
                    if (needsMerge && (ap == null || ap.totalBytes <= 0)) {
                        throw IllegalStateException("Could not read the audio size from the server")
                    }
                    // FAILURE 1 (2026-12-05): fail fast when the probe
                    // itself reports an error page instead of media.
                    // An HTML/JSON body served with HTTP 200 + a
                    // Content-Length used to download byte-exactly and
                    // only fail later at merge time — and then poison
                    // every retry, because the corrupt part file was
                    // trusted as valid resume state. This throw is
                    // deterministic (not transient), so it fails at
                    // once instead of burning the back-off budget.
                    failFastOnErrorPageContentType(vp, "video")
                    if (ap != null) failFastOnErrorPageContentType(ap, "audio")
                    val probedTotal = vp.totalBytes + (ap?.totalBytes ?: 0L)
                    // STAGE C (audit 3.4/3.11): the format or size may have
                    // changed since the last attempt (re-resolve picked a
                    // different format, or the stream was re-encoded) — the
                    // old part files / chunk offsets then belong to another
                    // stream. Reset resume state instead of applying stale
                    // offsets to the new stream (data loss).
                    val sizeChanged =
                        (task.totalBytes > 0 && task.totalBytes != probedTotal) ||
                            (needsMerge && task.audioTotalBytes > 0 &&
                                task.audioTotalBytes != ap!!.totalBytes)
                    if (pendingFormatReset || sizeChanged) {
                        pendingFormatReset = false
                        resetResumeState(task)
                        task = task.copy(downloadedBytes = 0, chunkJson = null, audioChunkJson = null)
                    }
                    videoProbe = vp
                    audioProbe = ap
                    totalBytes = probedTotal
                    dao.updateResolved(
                        task.id, task.directUrl, task.formatId, task.qualityLabel,
                        task.fileName, task.filePath, totalBytes,
                        task.audioDirectUrl, task.audioFormatId, audioProbe?.totalBytes ?: -1L,
                    )
                    task = task.copy(totalBytes = totalBytes, audioTotalBytes = audioProbe?.totalBytes ?: -1L)

                    // STAGE C (audit 3.15): fail fast with STORAGE_ERROR
                    // instead of dying mid-download on ENOSPC.
                    val dir = pinnedDirFor(task).apply { mkdirs() }
                    if (!hasFreeSpace(dir, totalBytes + FREE_SPACE_MARGIN_BYTES)) {
                        throw IllegalStateException(
                            "Not enough free space to download this video (STORAGE_ERROR)",
                        )
                    }

                    // Already finished on a previous attempt (app died right
                    // at the end). STAGE C (audit 3.3): an existing final
                    // file is NOT complete by definition any more — the
                    // merged fast path now requires a plausible size (the
                    // merge output is close to the combined stream total),
                    // and the single-stream path requires an exact size
                    // match, so a stale/truncated file can never be stamped
                    // COMPLETED.
                    if (needsMerge) {
                        if (isPlausiblyCompleteMerged(finalFile, totalBytes)) {
                            finishTask(task, totalBytes, expectedExactSize = null)
                            return
                        }
                    } else if (finalFile.exists() && finalFile.length() == vp.totalBytes) {
                        finishTask(task, totalBytes, expectedExactSize = vp.totalBytes)
                        return
                    }

                    // Download (video + audio in parallel when merging).
                    val cap = if (speedUnlimited) 0L else SPEED_CAP_LIMITED_BYTES_PER_SEC
                    if (needsMerge) {
                        chunkLists = downloadMerged(task, audioUrl, vp, ap!!, cap, videoCookies, audioCookies)
                    } else {
                        downloadSingle(task, vp, cap, videoCookies)
                        chunkLists = null
                    }
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (attempt < MAX_DOWNLOAD_RETRIES && isTransientDownloadError(e)) {
                        attempt++
                        dao.updateRetryCount(taskId, attempt)
                        delay(RETRY_BACKOFF_MS[attempt - 1])
                        // Re-read the row: the failed attempt persisted its
                        // chunk progress, which the next attempt resumes.
                        task = dao.getById(taskId) ?: throw e
                        continue
                    }
                    throw e
                }
            }
            // The loop only exits via break (download done) or return
            // (already finished) — the probes are set by then.
            val videoProbeDone = videoProbe!!
            val audioProbeDone = audioProbe

            // ---- 4. Verify + finalize. ----
            if (needsMerge) {
                val videoPart = File(task.filePath + VIDEO_PART_SUFFIX)
                val audioPart = File(task.filePath + AUDIO_PART_SUFFIX)
                val audioTotal = audioProbeDone!!.totalBytes
                // STAGE C (audit 3.3): the part files must equal their
                // probed totals EXACTLY — the downloader already asserts
                // per-chunk byte counts, so a short part here means the
                // download did not really finish.
                if (videoPart.length() != videoProbeDone.totalBytes ||
                    audioPart.length() != audioTotal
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
                VyroLog.event("repository", "merge_start", "id" to task.id)
                dao.updateAudioChunks(task.id, chunkJson(audioChunks))
                // STAGE C (audit 3.15): the merge writes a second copy of
                // the whole file — it needs ~2x the output size free.
                val mergeDir = pinnedDirFor(task)
                if (!hasFreeSpace(
                        mergeDir,
                        videoPart.length() + audioPart.length() + FREE_SPACE_MARGIN_BYTES,
                    )
                ) {
                    throw IllegalStateException(
                        "Not enough free space to combine video and audio (STORAGE_ERROR)",
                    )
                }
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
                        VyroLog.event("repository", "merge_ok", "id" to task.id)
                        if (outFile.exists()) outFile.delete()
                        if (!outTmp.renameTo(outFile)) {
                            outTmp.copyTo(outFile, overwrite = true)
                            outTmp.delete()
                        }
                        // STAGE C (audit 3.3): verify the merged output
                        // BEFORE deleting the part files — a truncated
                        // merge must not destroy the inputs it came from.
                        if (!isPlausiblyCompleteMerged(outFile, totalBytes)) {
                            throw IllegalStateException(
                                "Combined file is incomplete (${outFile.length()}/$totalBytes bytes)",
                            )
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
                        // Short message only, but WITH the FULL real
                        // reason: the old generic line hid every cause
                        // (a missing ffmpeg library, a bad stream pair,
                        // a real ffmpeg error all looked identical), so
                        // a failed merge could never be diagnosed from
                        // the phone. FAILURE 1: the old 90-char
                        // truncation is gone — the whole first line is
                        // stored and shown, so the cause is no longer
                        // cut off mid-sentence. Still one line only,
                        // never a raw stderr dump.
                        val reason = merged.message
                            .lineSequence().firstOrNull().orEmpty()
                            .trim()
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
                if (downloaded < videoProbeDone.totalBytes) {
                    throw IllegalStateException("Incomplete file ($downloaded/${videoProbeDone.totalBytes} bytes)")
                }
                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
            }
            // STAGE C (audit 3.3): single-stream must equal the probed total
            // exactly; merged output was already plausibility-checked above
            // (its size is slightly below the combined stream total because
            // of container overhead, so no exact check here).
            finishTask(
                task.copy(totalBytes = totalBytes), totalBytes,
                if (needsMerge) null else videoProbeDone.totalBytes,
            )
        } catch (e: CancellationException) {
            // Pause (user or network) — partial files stay for resume; a
            // half-merged temp file is deleted, the two part files are kept
            // so the next run resumes the streams and merges again.
            // STAGE C (audit 3.12): deletes the .mkv retry variant too.
            deleteMergedTmpFiles(task)
            dao.updateStatus(taskId, DownloadStatus.PAUSED.name)
            throw e
        } catch (e: Exception) {
            val message = e.message ?: "Download failed"
            VyroLog.event(
                "repository", "fail", "id" to taskId,
                "code" to YtDlpBridge.parseEngineError(e).code,
                "error" to message.take(120),
            )
            dao.updateStatus(taskId, DownloadStatus.FAILED.name, message)
            // FAILURE 1: stamp the app version that produced this
            // failure, so the Failed row can show whether the task is
            // from an old build (and a retry after an update is a real
            // new attempt, not the same old bug).
            dao.updateFailedVersion(taskId, BuildConfig.VERSION_NAME)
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
     *
     * STAGE C (audit 3.5/3.11): progress ticks are serialised through
     * [progressMutex] and written with a status guard, so a tick launched
     * just before completion/pause can never flip a terminal row back to
     * DOWNLOADING; the final chunk snapshot is persisted in a finally
     * block without touching status, so a sub-500 ms finish (or a pause)
     * no longer leaves stale chunkJson behind.
     */
    private suspend fun downloadSingle(
        task: DownloadTaskEntity,
        probe: ChunkedDownloader.ProbeResult,
        speedCapBytesPerSec: Long,
        // STAGE F: host-scoped cookies for this stream's URL (never
        // task.cookies raw — that would send another host's session here).
        cookies: String?,
    ): List<Long> {
        val partFile = File(task.filePath + PART_SUFFIX)
        // STAGE C (audit 3.4/3.11): resume only from progress the part
        // file on disk actually backs (and only when the chunk layout
        // still matches the probed total).
        val initial = validatedResumeProgress(task.chunkJson, probe.totalBytes, probe.supportsRange, partFile)
        var lastPersisted = 0L
        var latestChunks: List<Long> = initial
        try {
            return downloader.download(
                url = task.directUrl,
                cookies = cookies,
                destFile = partFile,
                totalBytes = probe.totalBytes,
                supportsRange = probe.supportsRange,
                initialChunkProgress = initial,
                speedLimitBytesPerSec = speedCapBytesPerSec,
            ) { progress ->
                latestChunks = progress.chunkProgress
                val now = System.currentTimeMillis()
                if (now - lastPersisted >= 500L) {
                    lastPersisted = now
                    scope.launch {
                        progressMutex.withLock {
                            dao.updateProgressIfDownloading(
                                task.id, progress.downloadedBytes, progress.totalBytes,
                                progress.speedBytesPerSec, progress.etaSeconds,
                                chunkJson(progress.chunkProgress),
                            )
                        }
                    }
                }
            }
        } finally {
            runCatching {
                withContext(NonCancellable) {
                    progressMutex.withLock {
                        dao.updateChunkProgress(task.id, chunkJson(latestChunks))
                    }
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
     *
     * STAGE C (audit 3.5/3.11): the combined progress write is ONE atomic
     * guarded query (video + audio chunk progress together) instead of
     * two separate queries a crash could split; ticks are serialised
     * through [progressMutex]; the final chunk snapshots are persisted in
     * a finally block without touching status.
     */
    private suspend fun downloadMerged(
        task: DownloadTaskEntity,
        audioUrl: String,
        videoProbe: ChunkedDownloader.ProbeResult,
        audioProbe: ChunkedDownloader.ProbeResult,
        speedCapBytesPerSec: Long,
        // STAGE F: host-scoped cookies, one per stream URL (see
        // downloadSingle — never task.cookies raw).
        videoCookies: String?,
        audioCookies: String?,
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
        // STAGE C (audit 3.4/3.11): validate each stream's resume state
        // against its part file and probed total before starting.
        val initialVideo = validatedResumeProgress(
            task.chunkJson, videoProbe.totalBytes, videoProbe.supportsRange, videoPart,
        )
        val initialAudio = validatedResumeProgress(
            task.audioChunkJson, audioProbe.totalBytes, audioProbe.supportsRange, audioPart,
        )
        var latestVideoChunks: List<Long> = initialVideo
        var latestAudioChunks: List<Long> = initialAudio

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
                progressMutex.withLock {
                    dao.updateMergedProgressIfDownloading(
                        task.id, downloaded, totalBytes, speed, eta,
                        chunkJson(v.chunkProgress), chunkJson(a.chunkProgress),
                    )
                }
            }
        }

        try {
            val videoChunks = async {
                downloader.download(
                    url = task.directUrl,
                    cookies = videoCookies,
                    destFile = videoPart,
                    totalBytes = videoProbe.totalBytes,
                    supportsRange = videoProbe.supportsRange,
                    initialChunkProgress = initialVideo,
                    speedLimitBytesPerSec = capPerStream,
                ) { progress ->
                    latestVideoChunks = progress.chunkProgress
                    videoProgress.set(progress)
                    reportCombined()
                }
            }
            val audioChunks = async {
                downloader.download(
                    url = audioUrl,
                    cookies = audioCookies,
                    destFile = audioPart,
                    totalBytes = audioProbe.totalBytes,
                    supportsRange = audioProbe.supportsRange,
                    initialChunkProgress = initialAudio,
                    speedLimitBytesPerSec = capPerStream,
                ) { progress ->
                    latestAudioChunks = progress.chunkProgress
                    audioProgress.set(progress)
                    reportCombined()
                }
            }
            videoChunks.await() to audioChunks.await()
        } finally {
            runCatching {
                withContext(NonCancellable) {
                    progressMutex.withLock {
                        dao.updateChunkProgress(task.id, chunkJson(latestVideoChunks))
                        dao.updateAudioChunks(task.id, chunkJson(latestAudioChunks))
                    }
                }
            }
        }
    }

    /**
     * STAGE C (audit 3.3): never stamp a download COMPLETED on a non-empty
     * file alone. The finished file must exist with content, and — for a
     * single-stream download — its size must EQUAL the probed total
     * exactly ([expectedExactSize]). Merged output is checked by the
     * caller with [isPlausiblyCompleteMerged] instead (its size is
     * slightly below the combined stream total because of container
     * overhead), so merged calls pass null here.
     */
    private suspend fun finishTask(task: DownloadTaskEntity, total: Long, expectedExactSize: Long?) {
        val file = File(task.filePath)
        if (!file.exists() || file.length() <= 0) {
            failFinished(task, "Finished file is missing")
            return
        }
        if (expectedExactSize != null && file.length() != expectedExactSize) {
            failFinished(
                task,
                "Finished file is incomplete (${file.length()}/$expectedExactSize bytes)",
            )
            return
        }
        dao.updateRetryCount(task.id, 0)
        dao.markCompleted(task.id, file.length(), total, System.currentTimeMillis())
        VyroLog.event("repository", "complete", "id" to task.id, "bytes" to file.length())
        if (notificationsEnabled) {
            DownloadNotifier.showCompleted(appContext, task)
        }
    }

    private suspend fun failFinished(task: DownloadTaskEntity, reason: String) {
        VyroLog.event("repository", "fail", "id" to task.id, "reason" to reason.take(120))
        dao.updateStatus(task.id, DownloadStatus.FAILED.name, reason)
        // FAILURE 1: version stamp, as in runDownload's catch block.
        dao.updateFailedVersion(task.id, BuildConfig.VERSION_NAME)
        if (notificationsEnabled) {
            DownloadNotifier.showFailed(appContext, task, reason)
        }
    }

    /**
     * STAGE C (audit 3.4): re-resolves fresh URLs for a retry, preferring
     * the EXACT format this task was already downloading (same formatId),
     * so a resume keeps its quality and its part files. Only when that
     * format is no longer offered does it fall back to the original spec
     * resolution (which may pick a different format — the caller then
     * resets resume state and, if needed, the output extension).
     */
    private fun reResolvePlan(info: VideoInfo, task: DownloadTaskEntity): DownloadPlan? {
        val wanted = info.formats.firstOrNull {
            it.formatId == task.formatId && it.url.isNotBlank()
        }
        if (wanted != null) {
            return when {
                wanted.isAudioOnly -> DownloadPlan.AudioOnly(wanted)
                wanted.isVideoOnly -> {
                    val audio = info.bestAudioFormat("m4a") ?: info.bestAudioFormat()
                    DownloadPlan.Video(wanted, audio)
                }
                else -> DownloadPlan.Video(wanted, null)
            }
        }
        return resolvePlan(info, task.formatId)
    }

    /**
     * STAGE C (audit 3.14): the download directory pinned at enqueue time
     * — the task filePath's parent. Never re-derived from the current
     * permission state mid-download.
     */
    private fun pinnedDirFor(task: DownloadTaskEntity): File =
        File(task.filePath).parentFile ?: DownloadPaths.downloadDir(appContext)

    /**
     * STAGE F (audit §2.5 P0, item 11): host-scoped cookie lookup.
     * Returns the stored cookies for [url]'s host only — or null when
     * nothing was stored for that host or the entry expired. A host's
     * cookies are never returned for another host's URL.
     */
    private suspend fun cookiesForUrl(url: String): String? =
        CookieStore.hostOf(url)?.let { cookieStore.load(it) }

    /**
     * FAILURE 1 (2026-12-05): cookies for a MEDIA (CDN) URL, given the
     * page the download came from.
     *
     * Rule — exact media-host cookies first, then a same-platform CDN
     * family fallback, never cross-platform:
     * 1. Cookies stored under the media URL's own host win (the Stage F
     *    rule, unchanged).
     * 2. Otherwise, when the page host belongs to a platform whose CDN
     *    family contains the media host (see [CDN_COOKIE_FAMILIES]),
     *    the cookies stored under the PAGE host are returned. The
     *    session was captured on the page (instagram.com) but the media
     *    lives on the platform's CDN (cdninstagram.com / fbcdn.net),
     *    which has no stored entry of its own — without this, a
     *    sign-in-gated stream came back as an HTML error page.
     * 3. One platform's cookies are NEVER sent to another platform's
     *    hosts: instagram.com cookies go only to cdninstagram.com /
     *    fbcdn.net, never to googlevideo.com, and vice versa.
     *
     * Host matching is dot-boundary exact ([hostMatchesSuffix]), so
     * "notinstagram.com" never matches "instagram.com".
     */
    private suspend fun cookiesForMediaUrl(pageUrl: String, mediaUrl: String): String? {
        // 1. Exact media-host cookies first.
        CookieStore.hostOf(mediaUrl)?.let { cookieStore.load(it) }?.let { return it }
        // 2. Same-platform CDN family fallback.
        val pageHost = CookieStore.hostOf(pageUrl) ?: return null
        val mediaHost = CookieStore.hostOf(mediaUrl) ?: return null
        val cdnHosts = CDN_COOKIE_FAMILIES.firstOrNull { (pageSuffix, _) ->
            hostMatchesSuffix(pageHost, pageSuffix)
        }?.second ?: return null
        if (cdnHosts.none { hostMatchesSuffix(mediaHost, it) }) return null
        return cookieStore.load(pageHost)
    }

    /** True when [host] is exactly [suffix] or a sub-domain of it. */
    private fun hostMatchesSuffix(host: String, suffix: String): Boolean =
        host == suffix || host.endsWith(".$suffix")

    /**
     * FAILURE 1 (2026-12-05): fail fast when a probe reports an error
     * page instead of media. [ChunkedDownloader] trusts Content-Length
     * and never looks at Content-Type, so a text/html or
     * application/json body served with HTTP 200 used to download
     * byte-exactly and only fail at merge time. Throws a deterministic
     * (non-transient) error with an honest message. A missing
     * Content-Type never fails — some servers omit it on HEAD, and the
     * part-file sniff ([MediaSniffer]) is the backstop for those.
     */
    private fun failFastOnErrorPageContentType(
        probe: ChunkedDownloader.ProbeResult,
        role: String,
    ) {
        val type = probe.contentType?.substringBefore(';')?.trim()?.lowercase() ?: return
        if (type == "text/html" || type == "application/json") {
            throw IllegalStateException(
                "Server returned a web page instead of a $role — this link needs sign-in, or the video is unavailable",
            )
        }
    }

    /**
     * STAGE C (audit 3.4/3.11): validates persisted per-chunk progress
     * against the part file on disk and the (possibly new) total. Returns
     * the progress list the downloader may trust:
     * - empty when the file is gone, the total is unknown, or Range is
     *   unsupported (a partial file cannot be resumed without Range — a
     *   plain GET returns the body from byte 0, so the stale file is
     *   deleted and the download restarts from zero);
     * - empty (and the stale part file deleted) when the chunk layout
     *   changed, so old offsets are never applied to a different stream;
     * - otherwise each chunk's claimed bytes are clamped to what the part
     *   file actually contains, so a truncated/deleted file can never
     *   leave a zero-filled hole behind.
     */
    private fun validatedResumeProgress(
        savedJson: String?,
        totalBytes: Long,
        supportsRange: Boolean,
        partFile: File,
    ): List<Long> {
        if (totalBytes <= 0 || !partFile.exists()) return emptyList()
        // FAILURE 1 (2026-12-05): a part file that is an HTML/JSON
        // error page is NOT valid resume state, whatever its length
        // says. The old code trusted length + chunk layout only, so a
        // corrupt part file was re-trusted on every retry: zero bytes
        // re-downloaded, same merge failure, forever. Delete it and
        // return empty so the retry re-downloads from zero.
        // UNKNOWN kinds are left alone — only definitely-not-media
        // files are deleted (see MediaSniffer).
        if (MediaSniffer.isDefinitelyNotMedia(MediaSniffer.sniff(partFile))) {
            partFile.delete()
            return emptyList()
        }
        if (!supportsRange) {
            partFile.delete()
            return emptyList()
        }
        val expectedCount = chunkCountFor(totalBytes, supportsRange)
        val saved = parseChunkJson(savedJson)
        if (saved.size != expectedCount) {
            partFile.delete()
            return emptyList()
        }
        val chunkSize = if (expectedCount > 1) {
            (totalBytes + expectedCount - 1) / expectedCount
        } else totalBytes
        val fileLen = partFile.length()
        return saved.mapIndexed { i, done ->
            val chunkStart = i * chunkSize
            val present = (fileLen - chunkStart).coerceIn(0L, chunkSize)
            done.coerceIn(0L, present)
        }
    }

    /** Mirrors [ChunkedDownloader]'s chunk-count thresholds exactly. */
    private fun chunkCountFor(totalBytes: Long, supportsRange: Boolean): Int = when {
        !supportsRange || totalBytes <= 0 -> 1
        totalBytes >= 16L * 1024 * 1024 -> 8
        totalBytes >= 4L * 1024 * 1024 -> 4
        else -> 1
    }

    /**
     * STAGE C (audit 3.4): drops all resume state for a task whose format
     * or size changed — deletes the part files and clears the persisted
     * chunk progress / byte count, so the next attempt starts clean.
     */
    private suspend fun resetResumeState(task: DownloadTaskEntity) {
        deleteTempFiles(task)
        dao.updateProgress(
            task.id, 0, task.totalBytes, 0, -1,
            DownloadStatus.DOWNLOADING.name, null,
        )
        dao.updateAudioChunks(task.id, null)
    }

    /**
     * STAGE C (audit 3.15): free-space check. usableSpace is 0 when the
     * path cannot be statted, so a missing/unreadable directory never
     * passes the check.
     */
    private fun hasFreeSpace(dir: File, neededBytes: Long): Boolean =
        runCatching { dir.usableSpace }.getOrDefault(0L) >= neededBytes

    /**
     * STAGE C (audit 3.3): plausibility bound for a merged file. A
     * stream-copy merge is close to the sum of its inputs (container
     * overhead only), so anything under half the combined total is a
     * truncated/failed merge, never a completion. This cannot catch a
     * merge that silently drops a stream (output stays near-full size) —
     * that needs the stream probing Stage D adds to MediaMerger.
     */
    private fun isPlausiblyCompleteMerged(file: File, totalBytes: Long): Boolean =
        file.exists() && file.length() > 0 && file.length() >= totalBytes / 2

    /**
     * STAGE C (audit 3.8): transient failures worth a back-off retry.
     * Network IO errors (timeouts, DNS, refused/reset connections),
     * 429/5xx responses and unreadable-size probes. Everything else —
     * 404/403, "no downloadable format", merge failures, bad URLs — is
     * deterministic and fails immediately.
     */
    private fun isTransientDownloadError(e: Exception): Boolean {
        if (e is IOException) return true
        val msg = e.message.orEmpty()
        return msg.contains("HTTP 429") || msg.contains("HTTP 5") ||
            msg.contains("timeout", ignoreCase = true) ||
            msg.contains("Could not read the file size", ignoreCase = true)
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
                                if (task.statusEnum == DownloadStatus.DOWNLOADING) pauseForNetwork(task.id)
                            }
                        } else {
                            kickQueue()
                        }
                    }
                    // STAGE C (audit 3.9): the network is back — resume
                    // exactly the tasks the loss paused (manual pauses are
                    // never in networkPausedIds, so they stay paused).
                    // Only rows still PAUSED are re-queued, so a pause
                    // that is still in flight when this fires is not
                    // clobbered (that task stays paused for a manual retry).
                    if (networkPausedIds.isNotEmpty() && (onWifi || mobileDataAllowed)) {
                        val ids = networkPausedIds.toList()
                        networkPausedIds.clear()
                        scope.launch {
                            ids.forEach { id ->
                                val t = dao.getById(id)
                                if (t?.statusEnum == DownloadStatus.PAUSED) {
                                    dao.updateRetryCount(id, 0)
                                    dao.updateStatus(id, DownloadStatus.QUEUED.name)
                                }
                            }
                            kickQueue()
                        }
                    }
                }

                override fun onLost(network: Network) {
                    onWifi = isWifiNow(cm)
                    // STAGE C (audit 3.9): a lost network PAUSES active
                    // downloads instead of leaving chunks hanging until
                    // OkHttp's 60 s read timeout. The ids are remembered
                    // so onAvailable can resume exactly these tasks.
                    tasks.value.forEach { task ->
                        if (task.statusEnum == DownloadStatus.DOWNLOADING ||
                            task.statusEnum == DownloadStatus.MERGING
                        ) {
                            pauseForNetwork(task.id)
                        }
                    }
                }
            })
        }
    }

    private fun isWifiNow(cm: ConnectivityManager): Boolean {
        // STAGE C (audit 3.9): no active network is NOT Wi-Fi — the old
        // code returned true here, so a no-network start was treated as
        // Wi-Fi and downloads were attempted with no connectivity at all.
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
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
        /** STAGE C (audit 3.8): max back-off retries per run for transient
         *  probe/download failures (counter persisted in the row). */
        const val MAX_DOWNLOAD_RETRIES = 3
        /** STAGE C (audit 3.8): back-off before retry 1 / 2 / 3. */
        val RETRY_BACKOFF_MS = longArrayOf(2_000L, 4_000L, 8_000L)
        /** STAGE C (audit 3.15): free-space headroom kept beyond the
         *  download size (and beyond the merge output size). */
        const val FREE_SPACE_MARGIN_BYTES = 16L * 1024 * 1024

        /**
         * FAILURE 1 (2026-12-05): page host -> CDN hosts that may
         * receive that page's cookies (see [cookiesForMediaUrl]).
         * One platform's cookies are never sent to another platform's
         * hosts; a host not listed here gets no fallback at all.
         */
        val CDN_COOKIE_FAMILIES: List<Pair<String, List<String>>> = listOf(
            "instagram.com" to listOf("cdninstagram.com", "fbcdn.net"),
            "facebook.com" to listOf("fbcdn.net"),
            "youtube.com" to listOf("googlevideo.com"),
            "tiktok.com" to listOf("tiktokcdn.com", "byteoversea.com"),
        )

        @Volatile
        private var instance: DownloadRepository? = null

        fun get(context: Context): DownloadRepository =
            instance ?: synchronized(this) {
                instance ?: DownloadRepository(context.applicationContext).also { instance = it }
            }
    }
}
