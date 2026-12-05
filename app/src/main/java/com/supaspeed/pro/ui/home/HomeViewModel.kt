package com.supaspeed.pro.ui.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.supaspeed.pro.data.ytdlp.YtDlpBridge
import com.supaspeed.pro.ui.components.VideoItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Home feed state. On launch the feed auto-loads YouTube's real Trending
 * feed ([loadTrending]) — the grid must never sit empty by design.
 * Results only appear from real yt-dlp calls; no demo videos are ever
 * seeded. [YtDlpBridge.search] (download-engine agent's class; assumed
 * API: `suspend fun search(query: String): List<YtDlpBridge.SearchResult>`
 * where SearchResult exposes title, uploader/channel, viewCount,
 * durationSec, thumbnailUrl and webpageUrl/videoUrl — see report if the
 * bridge differs).
 */
data class HomeUiState(
    val query: String = "",
    val isLoading: Boolean = false,
    val videos: List<VideoItem> = emptyList(),
    val error: String? = null,
    val hasSearched: Boolean = false,
    val clipboardLink: String? = null,
    /** True when the grid is showing the auto-loaded Trending feed. */
    val isTrendingFeed: Boolean = false,
)

class HomeViewModel(
    application: Application,
    private val bridge: YtDlpBridge = YtDlpBridge(),
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    // Trending cache (ROUND 10): the grid used to sit on a spinner for
    // 20-60s on a slow connection ("mone hoi 1G network"). The last
    // good trending list is now saved to a file, so the grid appears
    // INSTANTLY from cache on launch while a fresh list loads in the
    // background and replaces it. No fake videos — only real results
    // from a previous successful load, clearly refreshed each launch.
    private val trendingCacheFile = File(application.filesDir, "trending_cache.json")

    private fun saveTrendingCache(videos: List<VideoItem>) {
        runCatching {
            val arr = JSONArray()
            videos.forEach { v ->
                arr.put(
                    JSONObject().apply {
                        put("id", v.id)
                        put("title", v.title)
                        put("channel", v.channel)
                        put("views", v.views)
                        put("age", v.age)
                        put("durationSec", v.durationSec)
                        put("thumbnailUrl", v.thumbnailUrl)
                        put("videoUrl", v.videoUrl)
                    },
                )
            }
            trendingCacheFile.writeText(arr.toString())
        }
    }

    private fun loadTrendingCache(): List<VideoItem> {
        if (!trendingCacheFile.exists()) return emptyList()
        val arr = JSONArray(trendingCacheFile.readText())
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                add(
                    VideoItem(
                        id = o.optString("id"),
                        title = o.optString("title"),
                        channel = o.optString("channel"),
                        views = o.optString("views"),
                        age = o.optString("age"),
                        durationSec = o.optLong("durationSec"),
                        thumbnailUrl = o.optString("thumbnailUrl"),
                        videoUrl = o.optString("videoUrl"),
                    ),
                )
            }
        }
    }

    val trendingSearches: List<String> = listOf(
        "Coke Studio Bangla",
        "Bangla New Song",
        "Bangla New Natok",
        "Hindi Romantic Hits",
        "Lo-Fi Chill Beats",
        "Islamic Gojol",
    )

    fun onQueryChange(query: String) {
        _uiState.value = _uiState.value.copy(query = query)
    }

    fun onClipboardLinkDetected(link: String) {
        if (link.isBlank()) return
        _uiState.value = _uiState.value.copy(clipboardLink = link)
    }

    fun dismissClipboardLink() {
        _uiState.value = _uiState.value.copy(clipboardLink = null)
    }

    /** Loads YouTube's real Trending feed for the Home grid. Called once
     *  when Home first appears — the grid must never sit empty by design.
     *  ROUND 10: a cached list (if any) shows instantly first, then the
     *  fresh list replaces it; if the refresh fails, the cached grid
     *  simply stays. On failure with no cache the error is a short
     *  friendly line (never a raw traceback) and the screen offers
     *  Retry + the trending chips. */
    fun loadTrending() {
        viewModelScope.launch {
            val cached = runCatching { loadTrendingCache() }.getOrDefault(emptyList())
            // STAGE A: the cache path used to assign `cached` raw — a
            // blank videoUrl (or a duplicate) yields duplicate "" Lazy
            // keys and Compose throws IllegalStateException. Drop blank
            // URLs and dedupe, exactly like the fresh-results path does.
            val cachedUnique = cached
                .filter { it.videoUrl.isNotBlank() }
                .distinctBy { it.videoUrl }
            if (cachedUnique.isNotEmpty()) {
                _uiState.value = _uiState.value.copy(
                    isLoading = false, error = null, hasSearched = true,
                    isTrendingFeed = true, query = "", videos = cachedUnique,
                )
            } else {
                _uiState.value = _uiState.value.copy(
                    isLoading = true, error = null, hasSearched = true,
                    isTrendingFeed = true, query = "",
                )
            }
            runCatching {
                bridge.trending().map { r ->
                    VideoItem(
                        id = r.webpageUrl,
                        title = r.title,
                        channel = r.uploader,
                        views = formatCount(r.viewCount),
                        age = r.uploadDateLabel,
                        durationSec = r.durationSec,
                        thumbnailUrl = r.thumbnailUrl,
                        videoUrl = r.webpageUrl,
                    )
                }
            }.onSuccess { results ->
                val unique = results.distinctBy { it.videoUrl }
                _uiState.value = _uiState.value.copy(isLoading = false, videos = unique)
                runCatching { saveTrendingCache(unique) }
            }.onFailure { e ->
                // No cache: show the friendly error. With cache: keep
                // the cached grid, silently — a failed refresh must not
                // blank a grid the user is already looking at.
                if (cachedUnique.isEmpty()) {
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        videos = emptyList(),
                        error = YtDlpBridge.friendlyError(e),
                    )
                } else {
                    _uiState.value = _uiState.value.copy(isLoading = false)
                }
            }
        }
    }

    /** Re-runs whatever last filled the grid (trending feed or search). */
    fun retry() {
        if (_uiState.value.isTrendingFeed && _uiState.value.query.isBlank()) {
            loadTrending()
        } else {
            search()
        }
    }

    /** Runs a real search through yt-dlp. A pasted URL is resolved directly. */
    fun search(query: String = _uiState.value.query) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true, error = null, hasSearched = true, query = trimmed, isTrendingFeed = false)
            runCatching {
                if (looksLikeUrl(trimmed)) {
                    listOf(resolveUrl(trimmed))
                } else {
                    bridge.search(trimmed).map { r ->
                        VideoItem(
                            id = r.webpageUrl,
                            title = r.title,
                            channel = r.uploader,
                            views = formatCount(r.viewCount),
                            age = r.uploadDateLabel,
                            durationSec = r.durationSec,
                            thumbnailUrl = r.thumbnailUrl,
                            videoUrl = r.webpageUrl,
                        )
                    }
                }
            }.onSuccess { results ->
                _uiState.value = _uiState.value.copy(isLoading = false, videos = results.distinctBy { it.videoUrl })
            }.onFailure { e ->
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    videos = emptyList(),
                    // Friendly line only — never the raw Python traceback.
                    error = YtDlpBridge.friendlyError(e),
                )
            }
        }
    }

    private suspend fun resolveUrl(url: String): VideoItem {
        val info = bridge.resolveUrl(url)
        return VideoItem(
            id = info.webpageUrl,
            title = info.title,
            channel = info.uploader,
            views = formatCount(info.viewCount),
            age = info.uploadDateLabel,
            durationSec = info.durationSec,
            thumbnailUrl = info.thumbnailUrl,
            videoUrl = info.webpageUrl,
        )
    }

    fun clearError() { _uiState.value = _uiState.value.copy(error = null) }

    companion object {
        fun looksLikeUrl(text: String): Boolean =
            text.startsWith("http://") || text.startsWith("https://") || text.startsWith("www.")

        fun formatCount(count: Long?): String = when {
            count == null -> ""
            count >= 1_000_000 -> "%.1fM views".format(count / 1_000_000.0)
            count >= 1_000 -> "%.1fK views".format(count / 1_000.0)
            else -> "$count views"
        }
    }
}
