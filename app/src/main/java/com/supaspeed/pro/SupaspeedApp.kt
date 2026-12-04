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
                    appendLine("app: 1.2.7 (code 3)")
                    appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL}")
                    appendLine("android: ${Build.VERSION.SDK_INT} (${Build.VERSION.RELEASE})")
                    appendLine("abis: ${Build.SUPPORTED_ABIS.joinToString(",")}")
                    appendLine("thread: ${thread.name}")
                    appendLine(e.stackTraceToString())
                    e.cause?.let { appendLine("Caused by: ${it.stackTraceToString()}") }
                }
                val publicDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "VYRO",
                ).apply { mkdirs() }
                runCatching { File(publicDir, "crash-log.txt").writeText(log) }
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
