package com.supaspeed.pro.data.download

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.supaspeed.pro.ui.components.VideoItem
import com.supaspeed.pro.ui.downloads.DownloadQueue
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * [DownloadQueue] implementation backed by the real engine
 * ([DownloadRepository] + [ChunkedDownloader]) instead of Android's system
 * DownloadManager. This is what the Downloads screen now uses, so Pause is
 * a true byte-range pause, Resume continues the same partial file, and the
 * progress / MB/s / ETA shown in the UI are the engine's real values.
 */
class EngineDownloadQueue(context: Context) : DownloadQueue {

    private val appContext = context.applicationContext
    private val repository = DownloadRepository.get(appContext)

    /** Live task list for the ViewModel to observe. */
    val tasks: StateFlow<List<DownloadTaskEntity>> = repository.tasks

    fun repository(): DownloadRepository = repository

    // STAGE C (audit 3.16): suspend now — DownloadRepository.enqueue is a
    // suspend fun (no runBlocking Room insert); the DownloadQueue
    // interface and its callers were updated to match.
    override suspend fun enqueue(video: VideoItem, formatId: String, qualityLabel: String, cookies: String?): Long {
        // FormatSheet passes the audio id ("m4a-128", "mp3-320", …) or the
        // video height ("360", "720", …). The repository wants the
        // "a:<id>" / "v:<height>" form.
        val spec = if (formatId.startsWith("a:") || formatId.startsWith("v:")) {
            formatId
        } else if (formatId.matches(Regex("\\d+"))) {
            "v:$formatId"
        } else {
            "a:$formatId"
        }
        return repository.enqueue(video, spec, qualityLabel, cookies)
    }

    override fun pause(id: Long) = repository.pause(id)

    override fun resume(id: Long) = repository.resume(id)

    override fun cancel(id: Long) = repository.cancel(id)

    override fun deleteCompleted(id: Long) = repository.deleteCompleted(id)

    override fun localUri(id: Long): Uri? {
        val file = repository.localFile(id) ?: return null
        // STAGE C (audit 3.19): return null when FileProvider fails —
        // the old Uri.fromFile fallback throws FileUriExposedException
        // on Android 7+ in the share/play path. Callers treat null as
        // "cannot share/play this file".
        return runCatching {
            FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
        }.getOrNull()
    }

    override fun downloadedFile(id: Long): File? = repository.localFile(id)
}
