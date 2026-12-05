package com.supaspeed.pro.data.ytdlp

import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.supaspeed.pro.SupaspeedApp
import com.supaspeed.pro.data.model.VideoFormatInfo
import com.supaspeed.pro.data.model.VideoInfo
import com.supaspeed.pro.util.VyroLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Bridge to yt-dlp, running as embedded Python (Chaquopy) inside the app —
 * the same approach the original VidFlix used. All calls are blocking Python
 * calls, so they run on [Dispatchers.IO].
 *
 * Only yt-dlp-supported sites are resolved. DRM / paywalled / OnlyFans links
 * are not supported and surface as errors from yt-dlp itself.
 *
 * STAGE B (engine rebuild): failures are structured, not collapsed.
 * The Python bridge raises ``[CODE] message``; [parseEngineError] turns
 * that into a typed [EngineError] with one of the codes in
 * [EngineErrorCode]. Only transient codes are ever retried.
 */
class YtDlpBridge {

    /** Structured engine failure: a machine-readable code + a short
     *  human-readable message. Codes are stable across the bridge. */
    data class EngineError(val code: String, override val message: String) :
        Exception("[$code] $message")

    object EngineErrorCode {
        const val INVALID_URL = "INVALID_URL"
        const val UNSUPPORTED_PLATFORM = "UNSUPPORTED_PLATFORM"
        const val EXTRACTION_FAILED = "EXTRACTION_FAILED"
        const val NETWORK_TIMEOUT = "NETWORK_TIMEOUT"
        const val RATE_LIMITED = "RATE_LIMITED"
        const val MEDIA_UNAVAILABLE = "MEDIA_UNAVAILABLE"
        const val STORAGE_ERROR = "STORAGE_ERROR"
        const val PROCESSING_FAILED = "PROCESSING_FAILED"
        const val DOWNLOAD_CANCELLED = "DOWNLOAD_CANCELLED"
        const val ENGINE_START_FAILED = "ENGINE_START_FAILED"
        const val UNKNOWN = "UNKNOWN"
    }

    /** What ``detect_url`` found, before any network is touched. */
    data class UrlDetection(
        val platform: String,
        val kind: String,
        val videoId: String,
        val playlistId: String,
        val normalizedUrl: String,
        val error: EngineError?,
    )

    /** Result of the runtime dependency health check (no network). */
    data class EngineHealth(
        val ytDlpVersion: String,
        val bridgeOk: Boolean,
        val extractorCount: Int,
        val youtubeExtractorOk: Boolean,
    )

    companion object {
        private val startMutex = Mutex()
        @Volatile
        private var pythonStarted = false

        /**
         * The first Python.start() failure, cached forever. A failed
         * native start (UnsatisfiedLinkError / native load failure) must
         * NEVER be re-invoked on a later tap — re-running Python.start()
         * after it threw just repeats the crash on every tap.
         */
        @Volatile
        private var pythonStartError: Throwable? = null

        /**
         * True once getModule("ytdlp_bridge") has succeeded at least once.
         * The retry in [callJsonWithRetry] is gated on this: a failed
         * module import must never be retried either.
         */
        @Volatile
        private var bridgeModuleReady = false

        /** Last bridge method attempted ("none" if Python was never called). */
        @Volatile
        var lastBridgeCall: String = "none"
            private set

        /** One-line engine state for the crash log / diagnostics. */
        fun engineState(): String =
            "pythonStarted=$pythonStarted moduleReady=$bridgeModuleReady " +
                "lastCall=$lastBridgeCall " +
                "startError=${pythonStartError?.javaClass?.simpleName ?: "none"}"

        /** Starts the embedded Python runtime once, on first use. */
        suspend fun ensurePythonStarted() {
            if (pythonStarted) return
            pythonStartError?.let { throw IllegalStateException("VYRO engine failed to start", it) }
            startMutex.withLock {
                if (pythonStarted) return
                pythonStartError?.let { throw IllegalStateException("VYRO engine failed to start", it) }
                try {
                    withContext(Dispatchers.IO) {
                        if (!Python.isStarted()) {
                            Python.start(AndroidPlatform(SupaspeedApp.appContext))
                        }
                        pythonStarted = true
                    }
                    // STAGE B: real caller for the health check — once
                    // per app start, log yt-dlp version + extractor
                    // state for diagnostics. Never blocks the caller on
                    // failure.
                    runCatching {
                        val health = YtDlpBridge().healthCheck()
                        android.util.Log.i(
                            "YtDlpBridge",
                            "engine health: yt-dlp ${health.ytDlpVersion}, " +
                                "bridgeOk=${health.bridgeOk}, " +
                                "extractors=${health.extractorCount}, " +
                                "youtubeOk=${health.youtubeExtractorOk}",
                        )
                    }
                } catch (t: Throwable) {
                    pythonStartError = t
                    throw IllegalStateException("VYRO engine failed to start", t)
                }
            }
        }

        /** Parse a ``[CODE] message`` failure into a typed error. Any
         *  unprefixed failure becomes [EngineErrorCode.UNKNOWN]. */
        fun parseEngineError(e: Throwable): EngineError {
            if (e is EngineError) return e
            val cause = generateSequence(e) { it.cause }.firstOrNull { it is EngineError } as? EngineError
            if (cause != null) return cause
            val raw = (e.message ?: "").trim()
            val m = Regex("^\\[([A-Z_]+)\\]\\s*(.*)$", RegexOption.DOT_MATCHES_ALL).matchEntire(raw)
            if (m != null) return EngineError(m.groupValues[1], m.groupValues[2].ifBlank { raw })
            val text = raw.ifBlank { e.javaClass.simpleName }
            return when {
                text.contains("engine failed to start", ignoreCase = true) ->
                    EngineError(EngineErrorCode.ENGINE_START_FAILED, text)
                text.contains("No address associated with hostname", ignoreCase = true) ||
                    text.contains("Name or service not known", ignoreCase = true) ||
                    text.contains("Unable to resolve", ignoreCase = true) ||
                    text.contains("Temporary failure in name resolution", ignoreCase = true) ->
                    EngineError(EngineErrorCode.NETWORK_TIMEOUT, text)
                text.contains("timed out", ignoreCase = true) ||
                    text.contains("timeout", ignoreCase = true) ->
                    EngineError(EngineErrorCode.NETWORK_TIMEOUT, text)
                else -> EngineError(EngineErrorCode.UNKNOWN, text)
            }
        }

        /** Only these codes may be retried: a retry can only help a
         *  transient failure. Deterministic codes (bad URL, unsupported
         *  platform, private/removed video, rate limit) fail fast. */
        fun isRetryableCode(code: String): Boolean =
            code == EngineErrorCode.NETWORK_TIMEOUT ||
                code == EngineErrorCode.EXTRACTION_FAILED

        /**
         * Never show a raw yt-dlp / Python traceback in the UI. Maps any
         * engine failure to one short, friendly line the user can act on.
         * Implemented through [parseEngineError] so the code and the
         * message can never drift apart.
         */
        fun friendlyError(e: Throwable): String {
            return when (parseEngineError(e).code) {
                EngineErrorCode.ENGINE_START_FAILED ->
                    "The download engine failed to start on this phone. Restart the app; if it keeps happening, reinstall VYRO."
                EngineErrorCode.INVALID_URL ->
                    "That link doesn't look like a video link. Check it and try again."
                EngineErrorCode.UNSUPPORTED_PLATFORM ->
                    "This site isn't supported for download."
                EngineErrorCode.RATE_LIMITED ->
                    "YouTube is rate-limiting requests right now. Wait a bit and try again."
                EngineErrorCode.MEDIA_UNAVAILABLE ->
                    "This video is private, removed or otherwise unavailable."
                EngineErrorCode.NETWORK_TIMEOUT ->
                    "Couldn't reach YouTube (network/DNS). Check your connection and tap Retry."
                EngineErrorCode.EXTRACTION_FAILED ->
                    "Couldn't open this video. It may be private, removed, or region-locked."
                else -> "Something went wrong. Check your connection and tap Retry."
            }
        }
    }

    /** Detect platform/kind/ids for a URL without touching the network.
     *  Used for early, specific errors on pasted links. Never throws —
     *  an unusable URL comes back as [UrlDetection.error]. */
    suspend fun detectUrl(url: String): UrlDetection = withContext(Dispatchers.IO) {
        ensurePythonStarted()
        val json = callJsonWithRetry("detect_url", url)
        val obj = JSONObject(json)
        val errObj = obj.optJSONObject("error")
        UrlDetection(
            platform = obj.optString("platform", "unknown"),
            kind = obj.optString("kind", "unknown"),
            videoId = obj.optString("video_id", ""),
            playlistId = obj.optString("playlist_id", ""),
            normalizedUrl = obj.optString("normalized_url", ""),
            error = errObj?.let {
                EngineError(
                    it.optString("code", EngineErrorCode.UNKNOWN),
                    it.optString("message", ""),
                )
            },
        )
    }

    /** Runtime dependency health check (no network): yt-dlp version,
     *  bridge import, extractor registry. Called once after Python
     *  starts; the result is logged for diagnostics. */
    suspend fun healthCheck(): EngineHealth = withContext(Dispatchers.IO) {
        ensurePythonStarted()
        val json = runCatching { callJsonWithRetry("health_check") }.getOrNull()
            ?: return@withContext EngineHealth("unknown", false, 0, false)
        val obj = JSONObject(json)
        EngineHealth(
            ytDlpVersion = obj.optString("yt_dlp_version", "unknown"),
            bridgeOk = obj.optBoolean("bridge_ok", false),
            extractorCount = obj.optInt("extractor_count", 0),
            youtubeExtractorOk = obj.optBoolean("youtube_extractor_ok", false),
        )
    }

    /** YouTube search. Returns up to 10 video summaries (no formats). */
    suspend fun search(query: String): List<VideoInfo> = withContext(Dispatchers.IO) {
        ensurePythonStarted()
        val json = callJsonWithRetry("search_json", query)
        val arr = JSONArray(json)
        buildList {
            for (i in 0 until arr.length()) {
                parseVideo(arr.getJSONObject(i), emptyList()).let { add(it) }
            }
        }
    }

    /** YouTube's real Trending feed (what the Home grid shows on launch). */
    suspend fun trending(): List<VideoInfo> = withContext(Dispatchers.IO) {
        ensurePythonStarted()
        val json = callJsonWithRetry("trending_json")
        val arr = JSONArray(json)
        buildList {
            for (i in 0 until arr.length()) {
                parseVideo(arr.getJSONObject(i), emptyList()).let { add(it) }
            }
        }
    }

    /** Full metadata + direct formats for one video URL. Cookies (from the
     *  in-app browser session) let signed-in content resolve. */
    suspend fun resolveUrl(url: String, cookies: String? = null): VideoInfo =
        withContext(Dispatchers.IO) {
            ensurePythonStarted()
            val host = VyroLog.urlHost(url)
            VyroLog.event("ytdlp", "extract_attempt", "host" to host, "method" to "resolve_json")
            try {
                val json = callJsonWithRetry("resolve_json", url, cookies)
                val obj = JSONObject(json)
                val formats = obj.optJSONArray("formats")?.let { parseFormats(it) } ?: emptyList()
                val info = parseVideo(obj, formats)
                VyroLog.event(
                    "ytdlp", "extract_ok", "host" to host,
                    "formats" to info.formats.size, "platform" to info.platform,
                )
                info
            } catch (e: Exception) {
                VyroLog.event(
                    "ytdlp", "extract_fail", "host" to host,
                    "code" to parseEngineError(e).code,
                )
                throw e
            }
        }

    suspend fun ytDlpVersion(): String = withContext(Dispatchers.IO) {
        ensurePythonStarted()
        runCatching { callJson("version") }.getOrDefault("unknown")
    }

    private fun callJson(method: String, vararg args: Any?): String {
        lastBridgeCall = method
        val py = Python.getInstance()
        val module = py.getModule("ytdlp_bridge")
        bridgeModuleReady = true
        val result = module.callAttr(method, *args)
            ?: throw IllegalStateException("yt-dlp returned nothing for $method")
        return result.toString()
    }

    /**
     * STAGE B: one retry on a failed Python call — but ONLY when the
     * bridge module was already proven to load AND the failure is
     * transient (NETWORK_TIMEOUT / EXTRACTION_FAILED). A failed
     * Python.start() or module import is never retried, and neither
     * is a deterministic failure (bad URL, unsupported platform,
     * private video, rate limit): re-running those just doubles the
     * wait and, for a half-started interpreter, the native-crash
     * window.
     */
    private fun callJsonWithRetry(method: String, vararg args: Any?): String {
        val moduleWasReady = bridgeModuleReady
        return try {
            callJson(method, *args)
        } catch (e: Exception) {
            if (!moduleWasReady) throw e
            if (!isRetryableCode(parseEngineError(e).code)) throw e
            callJson(method, *args)
        }
    }

    private fun parseVideo(obj: JSONObject, formats: List<VideoFormatInfo>): VideoInfo {
        val thumb = obj.optString("thumbnail", "")
        return VideoInfo(
            id = obj.optString("id", obj.optString("webpage_url", "")),
            title = obj.optString("title", "Untitled video"),
            uploader = obj.optString("uploader", ""),
            viewCount = if (obj.isNull("view_count")) null else obj.optLong("view_count"),
            durationSec = obj.optLong("duration", 0),
            thumbnailUrl = thumb,
            webpageUrl = obj.optString("webpage_url", ""),
            uploadDateLabel = obj.optString("upload_date_label", ""),
            formats = formats,
            isPlaylist = obj.optBoolean("is_playlist", false),
            playlistCount = obj.optInt("playlist_count", 0),
            playlistTitle = obj.optString("playlist_title", ""),
            platform = obj.optString("platform", ""),
        )
    }

    private fun parseFormats(arr: JSONArray): List<VideoFormatInfo> {
        val out = ArrayList<VideoFormatInfo>(arr.length())
        for (i in 0 until arr.length()) {
            val f = arr.getJSONObject(i)
            val url = f.optString("url", "")
            if (url.isBlank()) continue
            out.add(
                VideoFormatInfo(
                    formatId = f.optString("format_id", ""),
                    label = buildLabel(f),
                    ext = f.optString("ext", ""),
                    height = f.optInt("height", 0),
                    width = f.optInt("width", 0),
                    fileSize = f.optLong("filesize", -1),
                    url = url,
                    isAudioOnly = f.optBoolean("is_audio_only", false),
                    audioBitrate = f.optInt("abr", 0),
                    vcodec = f.optString("vcodec", ""),
                    acodec = f.optString("acodec", ""),
                ),
            )
        }
        return out
    }

    private fun buildLabel(f: JSONObject): String {
        val height = f.optInt("height", 0)
        val ext = f.optString("ext", "")
        val abr = f.optInt("abr", 0)
        return when {
            height > 0 -> "${height}p $ext".trim()
            abr > 0 -> "$abr kbps $ext".trim()
            else -> ext
        }
    }
}
