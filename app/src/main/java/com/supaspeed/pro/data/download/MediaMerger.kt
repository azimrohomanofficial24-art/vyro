package com.supaspeed.pro.data.download

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * Merges a video-only file and an audio-only file into one playable file,
 * using FFmpegKit (stream copy — no re-encode, so the merge is fast and
 * lossless). This is what makes 1080p/4K downloads have audio: on YouTube
 * those streams are DASH video-only, so the engine downloads the best
 * video stream and the best audio stream separately and merges them here.
 *
 * Runs on Dispatchers.IO via the repository; the call is cancellable —
 * pausing mid-merge cancels the ffmpeg session and the caller deletes the
 * half-written temp output. A missing native library (e.g. an ABI the
 * ffmpeg-kit build does not ship) is reported as [Result.Failure],
 * never a crash.
 */
object MediaMerger {

    sealed interface Result {
        data object Success : Result
        data class Failure(val message: String) : Result
    }

    /**
     * Merges [videoFile] + [audioFile] into [outputFile] (stream copy,
     * `-movflags +faststart` so the result plays while streaming).
     * [outputFile] is a temp file the caller renames to the final file on
     * success; it is overwritten if it already exists.
     *
     * [containerExt] is the container of the FINAL file (e.g. "mp4" or
     * "mkv"). It must be passed explicitly: the temp output name ends in
     * ".merged.tmp", so ffmpeg cannot guess the container from the file
     * name — without an explicit `-f` it fails with "Unable to choose an
     * output format". That was the real reason every video+audio merge
     * failed on device (the .mkv retry failed the same way).
     */
    suspend fun mergeVideoAudio(
        videoFile: File,
        audioFile: File,
        outputFile: File,
        containerExt: String,
    ): Result {
        if (!videoFile.exists() || videoFile.length() <= 0) {
            return Result.Failure("video file is missing")
        }
        if (!audioFile.exists() || audioFile.length() <= 0) {
            return Result.Failure("audio file is missing")
        }
        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()
        val format = when (containerExt.lowercase()) {
            "mkv" -> "matroska"
            "webm" -> "webm"
            "mov" -> "mov"
            else -> "mp4"
        }
        // -movflags +faststart is an MP4/MOV muxer option only; keep it
        // out of matroska/webm merges.
        val fastStart = if (format == "mp4" || format == "mov") " -movflags +faststart" else ""
        // Paths are double-quoted: titles keep their spaces (sanitize only
        // collapses whitespace) and may contain single quotes; double quotes
        // never appear in a sanitized file name.
        val command = "-i \"${videoFile.absolutePath}\" -i \"${audioFile.absolutePath}\" " +
            "-map 0:v:0 -map 1:a:0 -c copy$fastStart -f $format -y \"${outputFile.absolutePath}\""
        return execute(command)
    }

    private suspend fun execute(command: String): Result =
        suspendCancellableCoroutine { cont ->
            val sessionRef = AtomicReference<com.arthenica.ffmpegkit.FFmpegSession?>(null)
            cont.invokeOnCancellation {
                sessionRef.get()?.let { session ->
                    runCatching { FFmpegKit.cancel(session.sessionId) }
                }
            }
            try {
                val session = FFmpegKit.executeAsync(command) { finished ->
                    if (!cont.isActive) return@executeAsync
                    val rc = finished.returnCode
                    when {
                        ReturnCode.isSuccess(rc) -> cont.resume(Result.Success)
                        ReturnCode.isCancel(rc) -> cont.resume(Result.Failure("merge cancelled"))
                        else -> {
                            val detail = finished.failStackTrace?.trim()?.takeLast(300).orEmpty()
                            // Log the real ffmpeg error for diagnosis;
                            // the UI only ever shows a short friendly line.
                            android.util.Log.e(
                                "MediaMerger",
                                "merge failed rc=$rc cmd=$command err=$detail",
                            )
                            cont.resume(Result.Failure("ffmpeg exited with code $rc. $detail".trim()))
                        }
                    }
                }
                sessionRef.set(session)
                // The job may have been cancelled while executeAsync started.
                if (!cont.isActive) runCatching { FFmpegKit.cancel(session.sessionId) }
            } catch (t: Throwable) {
                // Native library missing on this ABI, or FFmpegKit failed to
                // start — report it, never crash the download.
                if (cont.isActive) {
                    cont.resume(Result.Failure("merge engine unavailable on this device: ${t.message}"))
                }
            }
        }
}
