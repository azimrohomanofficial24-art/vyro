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
     * True when this is a video stream with no audio track — DASH
     * video-only (YouTube 720p+). Such a stream must be paired with an
     * audio stream and merged; downloading it alone produces silent video.
     * A blank acodec is treated as "unknown, assume combined" so a site
     * that does not report codecs never triggers a needless merge.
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
        return byExt.maxByOrNull { it.height * 1_000_000L + it.fileSize.coerceAtLeast(0) }
    }

    /** Best COMBINED (audio+video in one stream) format at or below
     *  [maxHeight] — e.g. itag 22 (720p mp4). ROUND 10: playback prefers
     *  this, because a single combined stream plays smoothly with sound
     *  and no second stream to buffer; the merged video+audio plan is
     *  only the fallback for higher quality. Null when no combined
     *  stream exists at or below [maxHeight]. */
    fun bestCombinedFormat(maxHeight: Int = 720): VideoFormatInfo? {
        val combined = formats.filter {
            !it.isAudioOnly && !it.isVideoOnly && it.url.isNotBlank() && it.height in 1..maxHeight
        }
        if (combined.isEmpty()) return null
        return combined.maxByOrNull { it.height * 1_000_000L + it.fileSize.coerceAtLeast(0) }
    }

    /** Best audio-only stream, preferring [preferExt] (m4a/opus/webm). */
    fun bestAudioFormat(preferExt: String? = null): VideoFormatInfo? {
        val audio = formats.filter { it.isAudioOnly && it.url.isNotBlank() }
        if (audio.isEmpty()) return null
        val byExt = preferExt?.let { ext ->
            audio.filter { it.ext.equals(ext, ignoreCase = true) }
        }.orEmpty().ifEmpty { audio }
        return byExt.maxByOrNull { it.audioBitrate * 1_000L + it.fileSize.coerceAtLeast(0) }
    }

    /**
     * The streams a video download needs: the video stream plus, when it
     * carries no audio, the audio stream to merge in afterwards.
     * [audio] is null for combined (audio+video) streams, and also when
     * the video genuinely has no audio stream anywhere (truly silent
     * content — downloading the video alone is then correct).
     */
    fun pickVideoDownload(maxHeight: Int = 0, preferExt: String = "mp4"): VideoDownloadPlan? {
        val video = bestVideoFormat(maxHeight, preferExt) ?: return null
        if (!video.isVideoOnly) return VideoDownloadPlan(video, null)
        // DASH video-only (YouTube 720p+): pair it with the best audio
        // stream. m4a is preferred — it muxes into MP4 cleanly; any other
        // audio container is still merged by ffmpeg.
        val audio = bestAudioFormat("m4a") ?: bestAudioFormat()
        return VideoDownloadPlan(video, audio)
    }

    /** Direct stream URL for a plain "play it now" request (best video). */
    fun bestStreamUrl(): String? =
        bestVideoFormat()?.url ?: formats.firstOrNull { it.url.isNotBlank() }?.url
}

/** A video download: the video stream plus the audio stream to merge in. */
data class VideoDownloadPlan(val video: VideoFormatInfo, val audio: VideoFormatInfo?)
