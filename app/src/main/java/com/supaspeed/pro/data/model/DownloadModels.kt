package com.supaspeed.pro.data.model

/**
 * One direct stream offered by a video, as extracted by yt-dlp.
 * [url] is the real media URL the chunked downloader fetches.
 */
data class VideoFormatInfo(
    val formatId: String,
    val label: String,
    val ext: String,
    val height: Int = 0,
    val width: Int = 0,
    /** Bytes, or -1 when the site does not report a size. */
    val fileSize: Long = -1,
    val url: String,
    val isAudioOnly: Boolean = false,
    /** Audio bitrate in kbps, when known. */
    val audioBitrate: Int = 0,
    val vcodec: String = "",
    val acodec: String = "",
) {
    /** True when this stream carries an audio track (yt-dlp reports a real codec). */
    val hasAudio: Boolean
        get() = acodec.isNotBlank() && !acodec.equals("none", ignoreCase = true)

    /**
     * True when yt-dlp did not report an audio codec at all: we do NOT
     * know whether this stream has audio. A blank acodec is "unknown —
     * verify", NOT "combined" (STAGE E): treating it as combined used to
     * ship possibly-silent videos with no merge and no warning.
     * See [isVideoOnly] and [VideoDownloadPlan.audioUnknown].
     */
    val audioUnknown: Boolean
        get() = !isAudioOnly && acodec.isBlank()

    /**
     * True when this is a video stream with no audio track — DASH
     * video-only (YouTube 720p+). Such a stream must be paired with an
     * audio stream and merged; downloading it alone produces silent video.
     * Only an explicit `acodec == "none"` counts: a blank acodec is
     * unknown, not video-only (see [audioUnknown]) — a video-only stream
     * whose codec is unreported must go through the verify/warn path,
     * not be silently treated as either combined or video-only.
     */
    val isVideoOnly: Boolean
        get() = !isAudioOnly && acodec.equals("none", ignoreCase = true)
}

/**
 * Full video metadata, as returned by [com.supaspeed.pro.data.ytdlp.YtDlpBridge].
 * The field names match what [com.supaspeed.pro.ui.home.HomeViewModel] reads
 * (title / uploader / viewCount / durationSec / thumbnailUrl / webpageUrl /
 * uploadDateLabel) plus the [formats] the download engine needs.
 */
data class VideoInfo(
    val id: String,
    val title: String,
    val uploader: String,
    val viewCount: Long?,
    val durationSec: Long,
    val thumbnailUrl: String,
    val webpageUrl: String,
    /** Human label such as "3 days ago" or "12 Nov 2025". Empty when unknown. */
    val uploadDateLabel: String,
    val formats: List<VideoFormatInfo> = emptyList(),
    /** STAGE B: playlist reporting — a playlist URL is reported, not
     *  silently collapsed to its first video. */
    val isPlaylist: Boolean = false,
    val playlistCount: Int = 0,
    val playlistTitle: String = "",
    /** Platform from URL detection (youtube/facebook/…/unknown). */
    val platform: String = "",
) {
    /** Best combined (audio+video) MP4 stream at or below [maxHeight]; 0 = best available. */
    fun bestVideoFormat(maxHeight: Int = 0, preferExt: String = "mp4"): VideoFormatInfo? {
        val video = formats.filter { !it.isAudioOnly && it.url.isNotBlank() }
        if (video.isEmpty()) return null
        val capped = if (maxHeight > 0) video.filter { it.height in 1..maxHeight } else video
        val pool = capped.ifEmpty { video }
        val byExt = pool.filter { it.ext.equals(preferExt, ignoreCase = true) }.ifEmpty { pool }
        // STAGE E: resolution dominates — a smaller lower-quality file
        // must never outrank a higher-quality one just because its
        // filesize is bigger. Filesize only breaks ties between streams
        // of the same height. (The old score `height * 1_000_000 +
        // fileSize` let a 720p 2 GB file beat a 1080p 500 MB file.)
        return byExt.maxWithOrNull(
            compareByDescending<VideoFormatInfo> { it.height }
                .thenByDescending { it.fileSize.coerceAtLeast(0) },
        )
    }

    /** Best COMBINED (audio+video in one stream) format at or below
     *  [maxHeight] — e.g. itag 22 (720p mp4). ROUND 10: playback prefers
     *  this, because a single combined stream plays smoothly with sound
     *  and no second stream to buffer; the merged video+audio plan is
     *  only the fallback for higher quality. Null when no combined
     *  stream exists at or below [maxHeight]. Only streams that REPORT
     *  a real audio codec count as combined — a blank acodec is
     *  unknown, not combined (STAGE E), so such a stream falls through
     *  to [pickVideoDownload], which flags it for verification. */
    fun bestCombinedFormat(maxHeight: Int = 720): VideoFormatInfo? {
        val combined = formats.filter {
            !it.isAudioOnly && it.hasAudio && it.url.isNotBlank() && it.height in 1..maxHeight
        }
        if (combined.isEmpty()) return null
        return combined.maxWithOrNull(
            compareByDescending<VideoFormatInfo> { it.height }
                .thenByDescending { it.fileSize.coerceAtLeast(0) },
        )
    }

    /** Best audio-only stream, preferring [preferExt] (m4a/opus/webm). */
    fun bestAudioFormat(preferExt: String? = null): VideoFormatInfo? {
        val audio = formats.filter { it.isAudioOnly && it.url.isNotBlank() }
        if (audio.isEmpty()) return null
        val byExt = preferExt?.let { ext ->
            audio.filter { it.ext.equals(ext, ignoreCase = true) }
        }.orEmpty().ifEmpty { audio }
        // STAGE E: bitrate dominates — a long 128 kbps file must never
        // outrank a short 320 kbps one just because it is bigger.
        // Filesize only breaks ties between equal-bitrate streams.
        return byExt.maxWithOrNull(
            compareByDescending<VideoFormatInfo> { it.audioBitrate }
                .thenByDescending { it.fileSize.coerceAtLeast(0) },
        )
    }

    /**
     * The streams a video download needs: the video stream plus, when it
     * carries no audio, the audio stream to merge in afterwards.
     * [audio] is null for combined (audio+video) streams, and also when
     * the video genuinely has no audio stream anywhere (truly silent
     * content — downloading the video alone is then correct, but the
     * plan carries [VideoDownloadPlan.audioMissing] so the caller can
     * warn the user instead of silently shipping a silent video).
     * When the video's audio status is unknown (blank acodec), the plan
     * carries [VideoDownloadPlan.audioUnknown] and no audio stream: the
     * caller must warn/verify instead of silently shipping a
     * possibly-silent video.
     */
    fun pickVideoDownload(maxHeight: Int = 0, preferExt: String = "mp4"): VideoDownloadPlan? {
        val video = bestVideoFormat(maxHeight, preferExt) ?: return null
        if (video.audioUnknown) return VideoDownloadPlan(video, null, audioUnknown = true)
        if (!video.isVideoOnly) return VideoDownloadPlan(video, null)
        // DASH video-only (YouTube 720p+): pair it with the best audio
        // stream. m4a is preferred — it muxes into MP4 cleanly; any other
        // audio container is still merged by ffmpeg.
        val audio = bestAudioFormat("m4a") ?: bestAudioFormat()
        return VideoDownloadPlan(video, audio, audioMissing = audio == null)
    }

    /** Distinct video heights actually resolved for this video, highest
     *  first. Drives the format sheet: only heights that exist are
     *  offered (STAGE E — no more hardcoded 4K/1080p/… list). */
    fun availableHeights(): List<Int> =
        formats.filter { !it.isAudioOnly && it.url.isNotBlank() && it.height > 0 }
            .map { it.height }.distinct().sortedDescending()

    /** Best video format at exactly [height] (same ext preference as
     *  [bestVideoFormat]); null when no stream exists at that height.
     *  The sheet uses this stream's real [VideoFormatInfo.fileSize] for
     *  the size shown next to the quality. */
    fun bestVideoFormatAtHeight(height: Int, preferExt: String = "mp4"): VideoFormatInfo? {
        val at = formats.filter { !it.isAudioOnly && it.url.isNotBlank() && it.height == height }
        if (at.isEmpty()) return null
        val byExt = at.filter { it.ext.equals(preferExt, ignoreCase = true) }.ifEmpty { at }
        return byExt.maxWithOrNull(
            compareByDescending<VideoFormatInfo> { it.fileSize.coerceAtLeast(0) },
        )
    }

    /** Best audio-only stream per container (one per ext), best bitrate
     *  first. Drives the format sheet's audio list from the real
     *  resolved streams — including their real sizes. */
    fun bestAudioPerExt(): List<VideoFormatInfo> =
        formats.filter { it.isAudioOnly && it.url.isNotBlank() }
            .groupBy { it.ext.lowercase() }
            .mapNotNull { (_, list) ->
                list.maxWithOrNull(
                    compareByDescending<VideoFormatInfo> { it.audioBitrate }
                        .thenByDescending { it.fileSize.coerceAtLeast(0) },
                )
            }
            .sortedByDescending { it.audioBitrate }

    /** Direct stream URL for a plain "play it now" request (best video). */
    fun bestStreamUrl(): String? =
        bestVideoFormat()?.url ?: formats.firstOrNull { it.url.isNotBlank() }?.url
}

/** A video download: the video stream plus the audio stream to merge in.
 *
 *  [audioUnknown] — the video stream reported no audio codec at all, so
 *  nobody knows whether it carries audio. The plan ships no audio stream;
 *  the caller MUST warn the user (or verify) instead of silently
 *  downloading a possibly-silent video.
 *
 *  [audioMissing] — the video is video-only AND no audio stream exists
 *  anywhere for this video, so the download will be silent. The caller
 *  MUST warn the user before downloading (truly-silent content is
 *  possible, but so is extraction-missed audio — the plan cannot tell
 *  them apart). Both flags default false, so existing callers keep
 *  working; only the flag, never silence, is new.
 *
 *  NOTE for the coordinator: these flags currently live only on this
 *  plan. DownloadRepository.resolvePlan builds DownloadPlan.Video from
 *  it — the flags must be carried into DownloadPlan and surfaced in the
 *  UI there; until that wiring lands, the flags are set but nobody
 *  reads them.
 */
data class VideoDownloadPlan(
    val video: VideoFormatInfo,
    val audio: VideoFormatInfo?,
    val audioUnknown: Boolean = false,
    val audioMissing: Boolean = false,
)

/**
 * Human size label for a resolved format. A size of -1/0 means yt-dlp
 * did not report one: show "size unknown", NEVER a fabricated number
 * (STAGE E — the format sheet used to show hardcoded "~120 MB" guesses).
 */
fun formatSizeLabel(fileSize: Long): String {
    if (fileSize <= 0) return "size unknown"
    return when {
        fileSize >= 1_000_000 -> "%.0f MB".format(java.util.Locale.US, fileSize / 1_000_000.0)
        fileSize >= 1_000 -> "%.0f KB".format(java.util.Locale.US, fileSize / 1_000.0)
        else -> "$fileSize B"
    }
}
