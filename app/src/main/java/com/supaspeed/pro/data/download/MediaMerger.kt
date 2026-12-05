package com.supaspeed.pro.data.download

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import com.arthenica.ffmpegkit.StreamInformation
import com.supaspeed.pro.util.VyroLog
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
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
 *
 * STAGE D (engine rebuild, 2026-12-05):
 * - the merge has a 10-minute deadline ([MERGE_TIMEOUT_MS]) — a hung
 *   ffmpeg session used to block the task in MERGING forever;
 * - the output is PROBED (FFprobeKit) before the caller renames it as
 *   final: it must exist, be non-empty, and contain a video stream (and
 *   an audio stream, since audio was merged in);
 * - the container is keyed on CODEC, not file extension — MP4 cannot
 *   hold Opus audio and WebM cannot hold AAC/H.264 (see
 *   [containerForCodecs]);
 * - the input files are probed first, so a file without the expected
 *   stream fails with a specific message instead of a generic ffmpeg
 *   error, and the `-map` indices come from the probed stream layout
 *   instead of assuming `0:v:0` / `1:a:0`.
 */
object MediaMerger {

    sealed interface Result {
        data object Success : Result
        data class Failure(val message: String) : Result
    }

    /**
     * Merge deadline. Implemented with [withTimeout]: on expiry the
     * coroutine is cancelled, which runs the session's
     * `invokeOnCancellation` handler and calls `FFmpegKit.cancel` — the
     * same path as a user pause. A separate timer thread calling
     * `FFmpegKit.cancel` would do the same thing with more moving parts,
     * so the coroutine timeout is the whole mechanism. 10 minutes is far
     * above any real stream-copy merge (seconds for a phone-sized file)
     * and far below "stuck forever".
     */
    const val MERGE_TIMEOUT_MS = 10L * 60 * 1000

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
     *
     * [videoCodec]/[audioCodec] are the real codecs of the two streams
     * (e.g. "h264"/"opus", as reported by yt-dlp); they decide the
     * container via [containerForCodecs]. Both default to "" — when the
     * caller does not know them, the probed codecs from the input files
     * are used instead, so existing callers keep working. The
     * repository should pass the resolved codecs (it knows them from
     * `VideoFormatInfo.vcodec`/`acodec`) so the container is chosen
     * before the first merge attempt, not after a failed one.
     */
    suspend fun mergeVideoAudio(
        videoFile: File,
        audioFile: File,
        outputFile: File,
        containerExt: String,
        videoCodec: String = "",
        audioCodec: String = "",
    ): Result {
        VyroLog.event("merge", "merge_start", "container" to containerExt)
        val result = mergeVideoAudioInner(
            videoFile, audioFile, outputFile, containerExt, videoCodec, audioCodec,
        )
        when (result) {
            is Result.Success ->
                VyroLog.event("merge", "merge_ok", "container" to containerExt)
            is Result.Failure ->
                VyroLog.event(
                    "merge", "merge_fail", "container" to containerExt,
                    "reason" to result.message.lineSequence().firstOrNull().orEmpty().take(120),
                )
        }
        return result
    }

    private suspend fun mergeVideoAudioInner(
        videoFile: File,
        audioFile: File,
        outputFile: File,
        containerExt: String,
        videoCodec: String = "",
        audioCodec: String = "",
    ): Result {
        if (!videoFile.exists() || videoFile.length() <= 0) {
            return Result.Failure("video file is missing")
        }
        if (!audioFile.exists() || audioFile.length() <= 0) {
            return Result.Failure("audio file is missing")
        }
        // FAILURE 1 (2026-12-05): sniff the part files BEFORE probing.
        // An HTML error page downloaded as the "video" part used to
        // reach ffprobe, which failed with the generic "probe failed"
        // line and hid the real cause (sign-in required / link expired).
        // A file that is definitely not media fails fast here with a
        // distinct, honest message; UNKNOWN kinds still go to ffprobe,
        // which is the authority on real media.
        MediaSniffer.notMediaReason(MediaSniffer.sniff(videoFile), "video")
            ?.let { return Result.Failure(it) }
        MediaSniffer.notMediaReason(MediaSniffer.sniff(audioFile), "audio")
            ?.let { return Result.Failure(it) }
        // Probe the inputs first: a file without the expected stream
        // layout fails here with a specific message, instead of ffmpeg
        // failing later on "-map 0:v:0" with a generic error. The probed
        // indices also drive the -map arguments, so a file whose video
        // stream is not stream 0 still merges.
        val videoStreams = probeStreams(videoFile)
            ?: return Result.Failure("video file could not be read (probe failed)")
        val videoStream = videoStreams.firstOrNull { it.type == "video" }
            ?: return Result.Failure("video file has no video stream")
        val audioStreams = probeStreams(audioFile)
            ?: return Result.Failure("audio file could not be read (probe failed)")
        val audioStream = audioStreams.firstOrNull { it.type == "audio" }
            ?: return Result.Failure("audio file has no audio stream")

        val vcodec = videoCodec.ifBlank { videoStream.codec.orEmpty() }
        val acodec = audioCodec.ifBlank { audioStream.codec.orEmpty() }
        val container = containerForCodecs(vcodec, acodec, containerExt)
        val format = when (container) {
            "mkv" -> "matroska"
            "webm" -> "webm"
            "mov" -> "mov"
            else -> "mp4"
        }
        // -movflags +faststart is an MP4/MOV muxer option only; keep it
        // out of matroska/webm merges.
        val fastStart = if (format == "mp4" || format == "mov") " -movflags +faststart" else ""
        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()
        // Command as ONE string, not an argument array: ffmpeg-kit 6.0.3
        // (dev.ffmpegkit-maintained, verified against the published AAR)
        // offers FFmpegKit.execute/executeAsync ONLY as (String) — there
        // is no String[] overload in this version. Paths are therefore
        // double-quoted with backslash and double-quote escaped: the old
        // "double quotes never appear in sanitized names" claim held only
        // for resolve-path filenames — restored trash files keep their
        // original names, so a `"` in a filename used to break the
        // command (or inject ffmpeg options).
        val command = "-i ${quote(videoFile.absolutePath)} -i ${quote(audioFile.absolutePath)} " +
            "-map 0:${videoStream.index} -map 1:${audioStream.index} -c copy$fastStart -f $format -y ${quote(outputFile.absolutePath)}"
        val executed = try {
            withTimeout(MERGE_TIMEOUT_MS) { execute(command) }
        } catch (e: TimeoutCancellationException) {
            // Only the timeout itself is converted to a Failure; a
            // genuine external cancellation still propagates as a
            // CancellationException (it is not a TimeoutCancellation-
            // Exception), so a user pause is never misreported as a
            // timeout.
            return Result.Failure("merge timed out after 10 minutes")
        }
        if (executed is Result.Failure) return executed
        // Verify the output BEFORE the caller renames it as final.
        return verifyMergedOutput(outputFile)
    }

    /**
     * Picks the container from the actual CODECS, not the file
     * extension: an Opus track reported with ext `m4a`/`mp4`, or an AAC
     * track in a WebM container, would miss an extension-keyed rule and
     * fail the merge. Rules (ffmpeg muxer limits):
     * - MP4/MOV cannot hold Opus audio -> MKV (WebM can hold Opus, so a
     *   WebM request keeps WebM);
     * - WebM cannot hold AAC audio or H.264 video -> MP4;
     * - MKV holds every codec pair, so an explicit MKV request is kept;
     * - anything else keeps the requested container (unknown codecs
     *   cannot be decided — the caller's mp4->mkv retry is the backstop).
     * Public so the repository can pick the final file extension from
     * the resolved codecs before downloading, instead of retrying after
     * a failed merge.
     */
    fun containerForCodecs(videoCodec: String, audioCodec: String, preferredExt: String): String {
        val pref = preferredExt.lowercase().trim()
        val acodec = audioCodec.lowercase().trim()
        val vcodec = videoCodec.lowercase().trim()
        val opusAudio = acodec == "opus" || acodec.startsWith("opus")
        val aacAudio = acodec == "aac" || acodec.startsWith("aac")
        val h264Video = vcodec == "h264" || vcodec.startsWith("h264") ||
            vcodec == "avc1" || vcodec.startsWith("avc")
        return when {
            pref == "mkv" -> "mkv"
            opusAudio && pref != "webm" -> "mkv"
            pref == "webm" && (aacAudio || h264Video) -> "mp4"
            pref == "mp4" || pref == "webm" || pref == "mov" || pref == "mkv" -> pref
            else -> "mp4"
        }
    }

    /** Output gate: exists, non-empty, and really contains the streams
     *  that were merged in. A 0-byte/truncated output, or a merge that
     *  silently dropped the audio stream, used to be renamed as final
     *  on a success return code alone. */
    private fun verifyMergedOutput(outputFile: File): Result {
        if (!outputFile.exists() || outputFile.length() <= 0) {
            return Result.Failure("merged file is empty or missing")
        }
        val streams = probeStreams(outputFile)
            ?: return Result.Failure("merged file could not be probed")
        if (streams.none { it.type == "video" }) {
            return Result.Failure("merged file has no video stream")
        }
        if (streams.none { it.type == "audio" }) {
            return Result.Failure("merged file has no audio stream")
        }
        return Result.Success
    }

    /** Stream list of [file] via ffprobe (FFprobeKit ships in
     *  ffmpeg-kit-min). Null when ffprobe itself fails (unreadable file
     *  or missing native library) — the caller turns that into a
     *  specific Failure, never a crash. */
    private fun probeStreams(file: File): List<StreamInformation>? = runCatching {
        FFprobeKit.getMediaInformation(file.absolutePath)
            .mediaInformation?.streams?.filterIsInstance<StreamInformation>()
    }.getOrNull()

    /** Double-quote a path for the single-string ffmpeg command, escaping
     *  backslash and double-quote so a `"` in a filename cannot break
     *  out of the quotes (see the note in [mergeVideoAudio]). */
    private fun quote(path: String): String =
        "\"" + path.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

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
