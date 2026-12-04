package com.supaspeed.pro

import android.app.Application
import android.content.Context
import com.supaspeed.pro.data.download.DownloadNotifier
import com.supaspeed.pro.data.download.DownloadRepository

/**
 * Application entry point. Holds the app-wide [Context] used by the
 * yt-dlp bridge (Chaquopy needs a Context to start Python) and creates the
 * download notification channels + the download repository singleton.
 */
class SupaspeedApp : Application() {

    override fun onCreate() {
        super.onCreate()
        appContext = applicationContext
        // Notifications are ON by default: create the channels up front so
        // the foreground-service progress notification can post immediately.
        DownloadNotifier.createChannels(this)
        DownloadRepository.get(this)
    }

    companion object {
        lateinit var appContext: Context
            private set
    }
}
