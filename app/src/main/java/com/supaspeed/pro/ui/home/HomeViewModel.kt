package com.supaspeed.pro.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.supaspeed.pro.data.ytdlp.YtDlpBridge
import com.supaspeed.pro.ui.components.VideoItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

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
    private val bridge: YtDlpBridge = YtDlpBridge(),
) : ViewModel() {

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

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
     *  On failure the error is a short friendly line (never a raw
     *  traceback) and the screen offers Retry + the trending chips. */
    fun loadTrending() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(
                isLoading = true, error = null, hasSearched = true,
                isTrendingFeed = true, query = "",
            )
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
                _uiState.value = _uiState.value.copy(isLoading = false, videos = results)
            }.onFailure { e ->
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    videos = emptyList(),
                    error = YtDlpBridge.friendlyError(e),
                )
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
                _uiState.value = _uiState.value.copy(isLoading = false, videos = results)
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
