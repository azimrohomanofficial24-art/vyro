package com.supaspeed.pro.data.download

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps downloads alive in the background and owns
 * the live progress notification (real MB/s + percent + ETA).
 *
 * The service starts when the first download starts, updates its
 * notification about twice a second while anything is downloading, and
 * stops itself a few seconds after the queue goes idle.
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var repository: DownloadRepository

    override fun onCreate() {
        super.onCreate()
        repository = DownloadRepository.get(this)
        scope.launch {
            while (true) {
                // STAGE C (audit 3.10): MERGING counts as active — the old
                // check only counted DOWNLOADING/QUEUED, so the service
                // stopped itself mid-merge and the merge ran with no
                // foreground protection (killable mid-merge).
                val active = repository.tasks.value.filter {
                    it.statusEnum == DownloadStatus.DOWNLOADING ||
                        it.statusEnum == DownloadStatus.QUEUED ||
                        it.statusEnum == DownloadStatus.MERGING
                }
                if (active.isEmpty()) {
                    // Idle: stop after a short grace period (a new download
                    // may be enqueued right away).
                    delay(5_000)
                    val stillIdle = repository.tasks.value.none {
                        it.statusEnum == DownloadStatus.DOWNLOADING ||
                            it.statusEnum == DownloadStatus.QUEUED ||
                            it.statusEnum == DownloadStatus.MERGING
                    }
                    if (stillIdle) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                        return@launch
                    }
                } else {
                    val notification = DownloadNotifier.buildProgressNotification(this@DownloadService, active)
                    startForeground(DownloadNotifier.PROGRESS_NOTIFICATION_ID, notification)
                    delay(500)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Post an initial notification immediately (Android requires the
        // foreground notification within seconds of startForegroundService).
        val initial: Notification = DownloadNotifier.buildProgressNotification(
            this,
            repository.tasks.value.filter {
                it.statusEnum == DownloadStatus.DOWNLOADING ||
                    it.statusEnum == DownloadStatus.QUEUED ||
                    it.statusEnum == DownloadStatus.MERGING
            },
        )
        startForeground(DownloadNotifier.PROGRESS_NOTIFICATION_ID, initial)
        when (intent?.action) {
            ACTION_STOP -> {
                // STAGE C (audit 3.10): stop() must actually stop the
                // downloads — pausing every active task first. The old code
                // only stopped the service while the repository kept
                // downloading (and runDownload's finally → kickQueue()
                // restarted the service if any job was active).
                repository.pauseAllActive()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> repository.kickQueue()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.supaspeed.pro.action.START_DOWNLOADS"
        const val ACTION_STOP = "com.supaspeed.pro.action.STOP_DOWNLOADS"

        fun start(context: Context) {
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_START
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ContextCompat.startForegroundService(context, intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_STOP
            }
            // STAGE C (audit 3.10): runCatching like start() — a bare
            // startService() from the background on Android 12+ can throw
            // (ForegroundServiceStartNotAllowedException / IllegalState).
            runCatching { context.startService(intent) }
        }
    }
}
