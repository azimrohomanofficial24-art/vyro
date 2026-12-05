package com.supaspeed.pro.ui.browser

import android.app.Application
import android.webkit.CookieManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.supaspeed.pro.data.cookies.CookieStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class SiteShortcut(val name: String, val url: String, val isStatusSaver: Boolean = false)

data class BrowserUiState(
    val currentUrl: String = "https://www.google.com",
    val canGoBack: Boolean = false,
    val detectedVideoUrl: String? = null,
    val detectedVideoTitle: String = "",
    val signedInSites: Set<String> = emptySet(),
    val bookmarks: List<SiteShortcut> = emptyList(),
    val history: List<String> = emptyList(),
)

/** Sites the in-app browser supports. OnlyFans and any DRM/paywall-bypass target are deliberately absent. */
val SUPPORTED_SITES: List<SiteShortcut> = listOf(
    SiteShortcut("YouTube", "https://www.youtube.com"),
    SiteShortcut("Instagram", "https://www.instagram.com"),
    SiteShortcut("Facebook", "https://www.facebook.com"),
    SiteShortcut("TikTok", "https://www.tiktok.com"),
    SiteShortcut("Twitter/X", "https://x.com"),
    SiteShortcut("Dailymotion", "https://www.dailymotion.com"),
    SiteShortcut("Status Saver", "https://web.whatsapp.com", isStatusSaver = true),
)

private val VIDEO_URL_PATTERNS = listOf(
    "watch?v=", "/shorts/", "/reel", "/reels/", "/video/", "/watch/", "/status/",
)

class BrowserViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(BrowserUiState())
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    // STAGE F (audit §2.5 P0, item 11): per-host cookie store, so a
    // signed-in session survives an app restart. AndroidViewModel (not
    // plain ViewModel) so the store gets an application Context.
    // FAILURE 2 (2026-12-05): the old comment here claimed the
    // default viewModel() factory constructs AndroidViewModels — it
    // does NOT in this app. The NavHost destination's default factory
    // cannot build a ViewModel with no no-arg constructor, so the bare
    // viewModel() call in BrowserScreen threw at composition and the
    // app closed on every browser open. BrowserScreen now passes an
    // explicit ViewModelProvider.Factory, same as Home/Explore.
    private val cookieStore = CookieStore(application.applicationContext)

    fun onUrlChanged(url: String, canGoBack: Boolean) {
        val detected = if (VIDEO_URL_PATTERNS.any { url.contains(it) }) url else null
        _uiState.value = _uiState.value.copy(
            currentUrl = url,
            canGoBack = canGoBack,
            detectedVideoUrl = detected ?: _uiState.value.detectedVideoUrl,
        )
        if (url.isNotBlank()) {
            viewModelScope.launch {
                _uiState.value = _uiState.value.copy(
                    history = (listOf(url) + _uiState.value.history).distinct().take(50),
                )
            }
        }
    }

    fun clearDetectedVideo() {
        _uiState.value = _uiState.value.copy(detectedVideoUrl = null)
    }

    fun navigateTo(urlOrQuery: String) {
        val trimmed = urlOrQuery.trim()
        val url = when {
            trimmed.isEmpty() -> return
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> "https://www.google.com/search?q=" + java.net.URLEncoder.encode(trimmed, "UTF-8")
        }
        _uiState.value = _uiState.value.copy(currentUrl = url, detectedVideoUrl = null)
    }

    fun openSite(site: SiteShortcut) = navigateTo(site.url)

    fun addBookmark(site: SiteShortcut) {
        _uiState.value = _uiState.value.copy(
            bookmarks = (_uiState.value.bookmarks + site).distinctBy { it.url },
        )
    }

    fun removeBookmark(url: String) {
        _uiState.value = _uiState.value.copy(bookmarks = _uiState.value.bookmarks.filterNot { it.url == url })
    }

    fun clearHistory() {
        _uiState.value = _uiState.value.copy(history = emptyList())
    }

    /**
     * Returns the WebView cookies for [url] so a signed-in download can reuse the user's session.
     * STAGE F: also persists them under the URL's host in the per-host
     * [CookieStore] (fire-and-forget on viewModelScope — the return value
     * is unchanged), so the session survives an app restart. A fresh
     * save refreshes the entry's 7-day TTL.
     */
    fun cookiesFor(url: String): String? {
        val cookies = CookieManager.getInstance().getCookie(url)
        if (!cookies.isNullOrBlank()) {
            viewModelScope.launch {
                cookieStore.save(CookieStore.hostOf(url), cookies)
            }
        }
        return cookies
    }

    /** True when the site currently has any cookie — i.e. the user signed in on the official site in this WebView. */
    fun isSignedIn(url: String): Boolean = !cookiesFor(url).isNullOrBlank()

    fun refreshSignedInState() {
        val signedIn = SUPPORTED_SITES.filter { isSignedIn(it.url) }.map { it.name }.toSet()
        _uiState.value = _uiState.value.copy(signedInSites = signedIn)
    }
}
