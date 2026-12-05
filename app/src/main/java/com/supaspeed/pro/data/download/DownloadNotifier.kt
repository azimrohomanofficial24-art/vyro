package com.supaspeed.pro.data.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.supaspeed.pro.MainActivity
import com.supaspeed.pro.R

/**
 * All download notifications. Notifications are ON by default in Settings
 * ([com.supaspeed.pro.settings.SettingsRepository] defaults
 * notificationsEnabled to true) and the system POST_NOTIFICATIONS permission
 * is requested on first launch, so these post without the user turning
 * anything on.
 *
 * - Foreground-service notification: live progress with real MB/s, percent
 *   and ETA, updated while downloading.
 * - Completion notification: posted when a download finishes.
 * - Failure notification: posted when a download fails, with the reason.
 */
object DownloadNotifier {
    const val CHANNEL_ID = "supaspeed_downloads"
    const val PROGRESS_NOTIFICATION_ID = 1001
    private const val COMPLETED_NOTIFICATION_BASE = 2000
    private const val FAILED_NOTIFICATION_BASE = 3000

    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notification_channel_downloads),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.notification_channel_downloads_desc)
            setShowBadge(true)
        }
        manager.createNotificationChannel(channel)
    }

    private fun openDownloadsIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_OPEN_TAB, MainActivity.TAB_DOWNLOADS)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** Foreground-service progress notification (live MB/s + % + ETA). */
    fun buildProgressNotification(
        context: Context,
        active: List<DownloadTaskEntity>,
    ): Notification {
        val totalBytes = active.sumOf { it.totalBytes.coerceAtLeast(0) }
        val downloaded = active.sumOf { it.downloadedBytes }
        val speed = active.sumOf { it.speedBytesPerSec }
        // STAGE C (audit 3.19): clamp to 0..100 — downloaded can exceed
        // total (e.g. the old Range-200 bug), and setProgress(100, >100)
        // is undefined behaviour.
        val percent = if (totalBytes > 0) (downloaded * 100 / totalBytes).toInt().coerceIn(0, 100) else 0
        val title: String
        val text: String
        when {
            active.isEmpty() -> {
                title = context.getString(R.string.notification_preparing)
                text = ""
            }
            active.size == 1 -> {
                val task = active.first()
                title = task.title
                text = buildString {
                    append("$percent%")
                    if (speed > 0) append(" • ${formatSpeed(speed)}")
                    val remaining = (task.totalBytes - task.downloadedBytes).coerceAtLeast(0)
                    if (speed > 0 && task.totalBytes > 0) {
                        append(" • ${formatEta(remaining / speed)} left")
                    }
                }
            }
            else -> {
                title = context.getString(R.string.notification_downloading) +
                    " (${active.size} files)"
                text = "$percent% • ${formatSpeed(speed)}"
            }
        }
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(100, percent, totalBytes <= 0)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setShowWhen(false)
            .setContentIntent(openDownloadsIntent(context))
            .setColor(0xFFE50914.toInt())  // VyroRed — brand red, not pink)
            .build()
    }

    fun showCompleted(context: Context, task: DownloadTaskEntity) {
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(context.getString(R.string.notification_download_complete))
            .setContentText(task.title)
            .setStyle(NotificationCompat.BigTextStyle().bigText(task.title))
            .setAutoCancel(true)
            .setContentIntent(openDownloadsIntent(context))
            .setColor(0xFFE50914.toInt())  // VyroRed — brand red, not pink)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(
                // STAGE C (audit 3.19): the notification id is the task's
                // own id (Room auto-increment, small in practice) — the old
                // `id % 10_000` made tasks 1 and 10001 overwrite each
                // other's completion/failure notifications. Separate bases
                // keep completed vs failed notifications distinct.
                COMPLETED_NOTIFICATION_BASE + task.id.toInt(),
                notification,
            )
        }
    }

    fun showFailed(context: Context, task: DownloadTaskEntity, reason: String) {
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(context.getString(R.string.notification_download_failed))
            .setContentText("${task.title} — $reason")
            .setStyle(NotificationCompat.BigTextStyle().bigText("${task.title} — $reason"))
            .setAutoCancel(true)
            .setContentIntent(openDownloadsIntent(context))
            .setColor(0xFFFF4D4D.toInt())  // VyroError)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(
                // STAGE C (audit 3.19): stable unique id per task — see
                // showCompleted above (no `id % 10_000` collision).
                FAILED_NOTIFICATION_BASE + task.id.toInt(),
                notification,
            )
        }
    }

    fun formatSpeed(bytesPerSec: Long): String = when {
        bytesPerSec <= 0 -> "0 B/s"
        bytesPerSec >= 1_000_000 -> "%.1f MB/s".format(bytesPerSec / 1_000_000.0)
        bytesPerSec >= 1_000 -> "%.0f KB/s".format(bytesPerSec / 1_000.0)
        else -> "$bytesPerSec B/s"
    }

    fun formatEta(seconds: Long): String = when {
        seconds < 0 -> "calculating"
        seconds < 60 -> "${seconds}s"
        seconds < 3600 -> "${seconds / 60}m ${seconds % 60}s"
        else -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
    }
}
