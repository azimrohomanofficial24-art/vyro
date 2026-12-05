package com.supaspeed.pro

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Environment
import androidx.core.content.pm.PackageInfoCompat
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.ReturnCode
import com.supaspeed.pro.data.download.DownloadNotifier
import com.supaspeed.pro.data.download.DownloadPaths
import com.supaspeed.pro.data.download.DownloadRepository
import com.supaspeed.pro.data.ytdlp.YtDlpBridge
import com.supaspeed.pro.util.VyroLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Application entry point. Holds the app-wide [Context] used by the
 * yt-dlp bridge (Chaquopy needs a Context to start Python) and creates the
 * download notification channels + the download repository singleton.
 */
class SupaspeedApp : Application() {

    override fun onCreate() {
        super.onCreate()
        // ROUND 11 — crash log: the app closes on launch on his phone
        // and no logcat is available, so every uncaught crash is saved
        // to Downloads/VYRO/crash-log.txt (findable in his file manager)
        // with the device + ABI info that decides the real cause.
        installCrashLog()
        appContext = applicationContext
        // Notifications are ON by default: create the channels up front so
        // the foreground-service progress notification can post immediately.
        DownloadNotifier.createChannels(this)
        DownloadRepository.get(this)
        // STAGE F1 (audit 22/24): engine health check — Python start,
        // yt-dlp import + version, ffmpeg presence, download-dir
        // writability. Background thread, never blocks launch.
        runStartupHealthCheck()
    }

    /** Saves the full stack trace of any fatal crash where the user can
     *  reach it, then lets the system show its normal crash dialog.
     *  STAGE A: the filesDir copy is written FIRST (it is the reliable
     *  one — the MediaStore insert can fail on a dying process), the
     *  version comes from PackageManager instead of a hardcoded string,
     *  and the log carries the engine state (was Python started? which
     *  bridge call ran last?) so a native Python death can be told
     *  apart from a Java crash. A native crash still never reaches this
     *  handler — an ABSENT log after a close is itself the diagnosis. */
    private fun installCrashLog() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val pkg = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull()
                val versionCode = pkg?.let { PackageInfoCompat.getLongVersionCode(it) }
                val log = buildString {
                    appendLine("VYRO crash log")
                    appendLine("app: ${pkg?.versionName ?: "?"} (code ${versionCode ?: "?"})")
                    appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL}")
                    appendLine("android: ${Build.VERSION.SDK_INT} (${Build.VERSION.RELEASE})")
                    appendLine("abis: ${Build.SUPPORTED_ABIS.joinToString(",")}")
                    appendLine("engine: ${YtDlpBridge.engineState()}")
                    appendLine("breadcrumbs:")
                    VyroLog.breadcrumbs().forEach { appendLine(it) }
                    appendLine("thread: ${thread.name}")
                    appendLine(e.stackTraceToString())
                    e.cause?.let { appendLine("Caused by: ${it.stackTraceToString()}") }
                }
                // filesDir first: always writable, even on a dying process.
                runCatching { File(filesDir, "crash-log.txt").writeText(log) }
                // ROUND 12 — MediaStore, not a raw file write: on
                // Android 10+ a direct write to public Downloads is
                // blocked until All-files access is granted, and the
                // app crashes before the user can grant it — so the
                // round-11 log was unreachable. MediaStore puts the
                // file in Downloads/VYRO visible in the Files app.
                runCatching {
                    val values = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "crash-log.txt")
                        put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                        put(
                            android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                            Environment.DIRECTORY_DOWNLOADS + "/VYRO",
                        )
                    }
                    val uri = contentResolver.insert(
                        android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        values,
                    )
                    uri?.let { contentResolver.openOutputStream(it)?.use { out -> out.write(log.toByteArray()) } }
                }
            }
            previous?.uncaughtException(thread, e)
        }
    }

    companion object {
        lateinit var appContext: Context
            private set

        /** STAGE F1: delay before the startup health check touches the
         *  engine. ROUND 11 removed the splash-time Python warm-up
         *  because starting Chaquopy during the splash was the prime
         *  suspect for the launch-close crash — so the check waits
         *  until the UI is up, then runs on a background thread. */
        const val STARTUP_HEALTH_CHECK_DELAY_MS = 2_000L
    }

    private val healthScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * STAGE F1 (audit 22/24): startup health check — Python start,
     * yt-dlp import + version, ffmpeg presence, download-dir
     * writability. Runs on [healthScope] (Dispatchers.IO) after a short
     * delay, so it can never block or slow the launch; every step is
     * wrapped in runCatching, so a failed check is a log line, never a
     * crash. Results go through [VyroLog], so they also land in the
     * crash-log breadcrumbs when the app later dies.
     */
    private fun runStartupHealthCheck() {
        healthScope.launch {
            delay(STARTUP_HEALTH_CHECK_DELAY_MS)
            val bridge = YtDlpBridge()
            // 1. Python start (also runs the bridge's own one-time
            // health log inside ensurePythonStarted).
            val pythonOk = runCatching { YtDlpBridge.ensurePythonStarted() }.fold(
                onSuccess = { true },
                onFailure = { e ->
                    VyroLog.event(
                        "startup", "health_python_fail",
                        "error" to (e.message?.take(120) ?: e.javaClass.simpleName),
                    )
                    false
                },
            )
            VyroLog.event(
                "startup", "health_python",
                "ok" to pythonOk, "engine" to YtDlpBridge.engineState(),
            )
            // 2. yt-dlp import + version (no network).
            val health = runCatching { bridge.healthCheck() }.getOrNull()
            if (health != null) {
                VyroLog.event(
                    "startup", "health_ytdlp",
                    "version" to health.ytDlpVersion,
                    "bridge_ok" to health.bridgeOk,
                    "extractors" to health.extractorCount,
                    "youtube_ok" to health.youtubeExtractorOk,
                )
            } else {
                VyroLog.event("startup", "health_ytdlp_fail")
            }
            // 3. ffmpeg presence: a real "-version" run proves the
            // native library loads on this ABI. getVersion() alone is
            // a Java-side constant and would not catch a missing .so.
            val ffmpegVersion = runCatching { FFmpegKitConfig.getVersion() }.getOrNull()
            val ffmpegOk = runCatching {
                FFmpegKit.execute("-version").returnCode
                    ?.let { ReturnCode.isSuccess(it) } == true
            }.getOrDefault(false)
            VyroLog.event(
                "startup", "health_ffmpeg",
                "present" to ffmpegOk, "version" to (ffmpegVersion ?: "unknown"),
            )
            // 4. Download dir writable: a real probe-file write, not
            // just canWrite() (which can lie on scoped storage).
            val dir = DownloadPaths.downloadDir(this@SupaspeedApp).apply { mkdirs() }
            val dirWritable = runCatching {
                val probeFile = File(dir, ".vyro-healthcheck")
                val created = probeFile.createNewFile()
                if (created) probeFile.delete()
                dir.exists() && dir.canWrite() && created
            }.getOrDefault(false)
            VyroLog.event(
                "startup", "health_storage", "dir" to dir.path, "writable" to dirWritable,
            )
            VyroLog.event(
                "startup", "health_done",
                "python" to pythonOk, "ytdlp" to (health?.bridgeOk ?: false),
                "ffmpeg" to ffmpegOk, "storage" to dirWritable,
            )
        }
    }
}
