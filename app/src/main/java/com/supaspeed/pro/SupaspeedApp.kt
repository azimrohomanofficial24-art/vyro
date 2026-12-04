package com.supaspeed.pro

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Environment
import com.supaspeed.pro.data.download.DownloadNotifier
import com.supaspeed.pro.data.download.DownloadRepository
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
    }

    /** Saves the full stack trace of any fatal crash where the user can
     *  reach it, then lets the system show its normal crash dialog. */
    private fun installCrashLog() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val log = buildString {
                    appendLine("VYRO crash log")
                    appendLine("app: 1.2.8 (code 4)")
                    appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL}")
                    appendLine("android: ${Build.VERSION.SDK_INT} (${Build.VERSION.RELEASE})")
                    appendLine("abis: ${Build.SUPPORTED_ABIS.joinToString(",")}")
                    appendLine("thread: ${thread.name}")
                    appendLine(e.stackTraceToString())
                    e.cause?.let { appendLine("Caused by: ${it.stackTraceToString()}") }
                }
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
                runCatching { File(filesDir, "crash-log.txt").writeText(log) }
            }
            previous?.uncaughtException(thread, e)
        }
    }

    companion object {
        lateinit var appContext: Context
            private set
    }
}
