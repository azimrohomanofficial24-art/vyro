package com.supaspeed.pro.data.ytdlp

import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.supaspeed.pro.SupaspeedApp
import com.supaspeed.pro.data.model.VideoFormatInfo
import com.supaspeed.pro.data.model.VideoInfo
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
 */
class YtDlpBridge {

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
                } catch (t: Throwable) {
                    pythonStartError = t
                    throw IllegalStateException("VYRO engine failed to start", t)
                }
            }
        }

        /**
         * Never show a raw yt-dlp / Python traceback in the UI. Maps any
         * engine failure to one short, friendly line the user can act on.
         */
        fun friendlyError(e: Throwable): String {
            val text = (e.message ?: "") + " " + (e.cause?.message ?: "")
            return when {
                text.contains("engine failed to start", ignoreCase = true) ->
                    "The download engine failed to start on this phone. Restart the app; if it keeps happening, reinstall VYRO."
                text.contains("No address associated with hostname", ignoreCase = true) ||
                    text.contains("Name or service not known", ignoreCase = true) ||
                    text.contains("Unable to resolve", ignoreCase = true) ||
                    text.contains("Temporary failure in name resolution", ignoreCase = true) ->
                    "Couldn't reach YouTube (network/DNS). Check your connection and tap Retry."
                text.contains("timed out", ignoreCase = true) ||
                    text.contains("timeout", ignoreCase = true) ->
                    "YouTube is taking too long to answer. Check your connection and tap Retry."
                text.contains("Search failed", ignoreCase = true) ->
                    "Search didn't work right now. Check your connection and tap Retry."
                text.contains("Could not open this video", ignoreCase = true) ->
                    "Couldn't open this video. It may be private, removed, or region-locked."
                else -> "Something went wrong. Check your connection and tap Retry."
            }
        }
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
            val json = callJsonWithRetry("resolve_json", url, cookies)
            val obj = JSONObject(json)
            val formats = obj.optJSONArray("formats")?.let { parseFormats(it) } ?: emptyList()
            parseVideo(obj, formats)
        }

    /** Same as [resolveUrl]; kept as a separate name for the engine. */
    suspend fun extractFormats(url: String, cookies: String? = null): VideoInfo =
        resolveUrl(url, cookies)

    suspend fun ytDlpVersion(): String = withContext(Dispatchers.IO) {
        ensurePythonStarted()
        runCatching { callText("version") }.getOrDefault("unknown")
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
     * STAGE A: one retry on a failed Python call — but ONLY when the
     * bridge module was already proven to load. A failed Python.start()
     * or module import is never retried: re-running a half-started
     * interpreter doubles the native-crash window. A deterministic
     * failure (private video, bad URL) is therefore executed once, not
     * twice; only a call on a healthy interpreter gets a second chance
     * for a transient network hiccup.
     */
    private fun callJsonWithRetry(method: String, vararg args: Any?): String {
        val moduleWasReady = bridgeModuleReady
        return try {
            callJson(method, *args)
        } catch (e: Exception) {
            if (!moduleWasReady) throw e
            callJson(method, *args)
        }
    }

    private fun callText(method: String, vararg args: Any?): String = callJson(method, *args)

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
