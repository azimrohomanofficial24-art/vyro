package com.supaspeed.pro.ui.browser

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import com.supaspeed.pro.R
import com.supaspeed.pro.settings.SettingsRepository
import com.supaspeed.pro.ui.components.SiteBrandIcon
import com.supaspeed.pro.ui.theme.VyroBackground
import com.supaspeed.pro.ui.theme.VyroBorder
import com.supaspeed.pro.ui.theme.VyroElevated
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroSuccess
import com.supaspeed.pro.ui.theme.VyroSurface
import com.supaspeed.pro.ui.theme.VyroText
import java.io.ByteArrayInputStream
import kotlinx.coroutines.launch

/**
 * In-app browser, rebuilt to the VidFlix reference layout — in VYRO's
 * black/red theme, not the reference's light theme: a Google search bar
 * on top, a grid of REAL site icons, Bookmarks / History / Sites cards,
 * and a DNS Protection card. Sign-in happens on the official site inside
 * this WebView; the app never asks for or stores the user's site
 * password. Cookies from the WebView session are passed to downloads so
 * signed-in content downloads.
 *
 * Fixes in this rebuild:
 * - Site icons are drawn locally (SiteBrandIcon) — the old tiles loaded
 *   each logo from Google's favicon service and on the user's phone that
 *   load never completed, so Explore and the browser only ever showed
 *   plain letters. Local tiles always render.
 * - Bookmarks and History were dead: the Bookmarks card's onClick was a
 *   no-op comment and the History card had no onClick at all, and there
 *   was no way to add a bookmark. All three cards now open real lists,
 *   and a bookmark button in the top bar saves the page you are on.
 * - The DNS card said "Toggle it in Settings" but did nothing here.
 *   Its sheet now has a working toggle (persisted in Settings): when on,
 *   the WebView blocks known ad/tracker hosts (see AD_TRACKER_HOSTS) —
 *   real in-browser protection, video hosts untouched.
 * - The search field and add-site field were white boxes in a black
 *   theme; they are dark surfaces now, like everything else.
 * - The sites home column scrolls, so the cards never clip on small
 *   screens. The screen-fit WebView and loading behaviour are unchanged.
 */
@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
    onDownloadVideo: (videoUrl: String, cookies: String?) -> Unit,
    initialUrl: String? = null,
    // FAILURE 2 (2026-12-05): explicit factory, same as HomeScreen
    // (round 12) and ExploreScreen (Stage B2). BrowserViewModel is an
    // AndroidViewModel — it has no no-arg constructor, so the bare
    // viewModel() call threw at composition and the app closed the
    // moment any navigation reached the "browser" route (Explore site
    // tile, Profile "Sign in", any browser icon). Building it here
    // with the Application, exactly like Home/Explore, removes it.
    // The factory stays the default parameter value so MainActivity's
    // existing call (onDownloadVideo + initialUrl only) is unchanged.
    viewModel: BrowserViewModel = run {
        val ctx = LocalContext.current
        viewModel(factory = object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                BrowserViewModel(ctx.applicationContext as android.app.Application) as T
        })
    },
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsState()
    val settingsRepo = remember { SettingsRepository(context.applicationContext) }
    val appSettings by settingsRepo.settings.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    var addressText by remember { mutableStateOf("") }
    var showWebView by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var showAddSite by remember { mutableStateOf(false) }
    var customSiteUrl by remember { mutableStateOf("") }
    // Page-load state: drives the top progress bar + loading animation.
    // WebView itself gives no loading UI, so without this the screen sits
    // black/blank until the page renders.
    var loadProgress by remember { mutableIntStateOf(0) }
    var isPageLoading by remember { mutableStateOf(false) }
    // Which bottom-sheet list is open: "bookmarks" | "history" | "sites" | "dns".
    var listSheet by remember { mutableStateOf<String?>(null) }
    // DNS protection switch, kept in a plain state so the WebViewClient
    // (created once in the AndroidView factory) always reads the current
    // value when it intercepts a request.
    var dnsProtection by remember { mutableStateOf(true) }
    LaunchedEffect(appSettings?.dnsProtectionEnabled) {
        appSettings?.dnsProtectionEnabled?.let { dnsProtection = it }
    }
    // Pulsing logo while a page loads (smooth loading animation).
    val logoAlpha by rememberInfiniteTransition(label = "browserLoading").animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "logoAlpha",
    )
    val isBookmarked = state.bookmarks.any { it.url == state.currentUrl }

    // Open a specific site when the shell asks (e.g. "Sign in" from Profile).
    LaunchedEffect(initialUrl) {
        if (!initialUrl.isNullOrBlank()) {
            viewModel.navigateTo(initialUrl)
            addressText = initialUrl
            showWebView = true
        }
    }

    fun openUrl(url: String) {
        viewModel.navigateTo(url)
        addressText = url
        listSheet = null
        showWebView = true
    }

    Box(modifier = Modifier.fillMaxSize().background(VyroBackground)) {
        // NOTE: no 16dp padding on this Column — the WebView must fill the
        // screen edge-to-edge (screen fit). The sites list below adds its
        // own padding; the WebView branch deliberately has none.
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                IconButton(
                    onClick = {
                        if (webViewRef?.canGoBack() == true) webViewRef?.goBack() else showWebView = false
                    },
                    // Dead when the sites home is showing — it did nothing
                    // there before (showWebView was already false).
                    enabled = showWebView,
                ) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = VyroText)
                }
                // Google Engine search bar: the "G" badge marks it as a
                // Google search bar (plain text goes to google.com/search
                // in BrowserViewModel.navigateTo); tapping it opens Google.
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(Color.White, CircleShape)
                        .clickable {
                            viewModel.navigateTo("https://www.google.com")
                            addressText = "https://www.google.com"
                            showWebView = true
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "G",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Black,
                        color = VyroRed,
                    )
                }
                Spacer(Modifier.width(8.dp))
                OutlinedTextField(
                    value = addressText,
                    onValueChange = { addressText = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Search Google or type a URL", color = VyroMuted) },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "Search", tint = VyroMuted) },
                    trailingIcon = {
                        IconButton(onClick = {
                            viewModel.navigateTo(addressText)
                            showWebView = true
                        }) {
                            Icon(Icons.Filled.Search, contentDescription = "Go", tint = VyroRed)
                        }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        viewModel.navigateTo(addressText)
                        showWebView = true
                    }),
                    shape = RoundedCornerShape(28.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = VyroSurface,
                        unfocusedContainerColor = VyroSurface,
                        focusedBorderColor = VyroRed,
                        unfocusedBorderColor = VyroBorder,
                        focusedTextColor = VyroText,
                        unfocusedTextColor = VyroText,
                        cursorColor = VyroRed,
                    ),
                )
                // Bookmark the page you are on (only while browsing).
                if (showWebView) {
                    IconButton(onClick = {
                        if (isBookmarked) {
                            viewModel.removeBookmark(state.currentUrl)
                        } else {
                            val host = runCatching {
                                android.net.Uri.parse(state.currentUrl).host
                            }.getOrNull() ?: state.currentUrl
                            viewModel.addBookmark(SiteShortcut(host ?: "Page", state.currentUrl))
                        }
                    }) {
                        Icon(
                            if (isBookmarked) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                            contentDescription = if (isBookmarked) "Remove bookmark" else "Bookmark this page",
                            tint = if (isBookmarked) VyroRed else VyroText,
                        )
                    }
                }
            }

            if (showWebView) {
                // Screen-fit WebView: fills the whole remaining area, no
                // inset, no rounded-corner clip (the old 16dp padding +
                // RoundedCornerShape(16.dp) left black bars all around the
                // page, as in the user's YouTube screenshot).
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.mediaPlaybackRequiresUserGesture = false
                                // Fit the page to the screen width instead
                                // of rendering a wide desktop layout.
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = true
                                settings.setSupportZoom(true)
                                settings.builtInZoomControls = false
                                settings.displayZoomControls = false
                                CookieManager.getInstance().setAcceptCookie(true)
                                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                        viewModel.onUrlChanged(request.url.toString(), view.canGoBack())
                                        return false
                                    }

                                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                        // DNS Protection: block known ad /
                                        // tracker hosts inside the browser.
                                        // Video hosts (youtube.com,
                                        // googlevideo.com, …) are not on
                                        // the list, so playback is
                                        // untouched.
                                        if (dnsProtection) {
                                            val host = request.url.host.orEmpty()
                                            if (AD_TRACKER_HOSTS.any { host == it || host.endsWith(".$it") }) {
                                                return WebResourceResponse(
                                                    "text/plain", "utf-8",
                                                    ByteArrayInputStream(ByteArray(0)),
                                                )
                                            }
                                        }
                                        return super.shouldInterceptRequest(view, request)
                                    }

                                    override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                                        isPageLoading = true
                                        loadProgress = 0
                                    }

                                    override fun onPageFinished(view: WebView, url: String) {
                                        viewModel.onUrlChanged(url, view.canGoBack())
                                        viewModel.refreshSignedInState()
                                        isPageLoading = false
                                        loadProgress = 100
                                    }
                                }
                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView, newProgress: Int) {
                                        loadProgress = newProgress
                                        isPageLoading = newProgress < 100
                                    }
                                }
                                loadUrl(state.currentUrl)
                                webViewRef = this
                            }
                        },
                        update = { webView ->
                            if (webView.url != state.currentUrl && state.currentUrl.isNotBlank()) {
                                webView.loadUrl(state.currentUrl)
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    // Smooth loading: thin red progress bar at the top,
                    // plus a pulsing-logo loading animation over the page
                    // until it has mostly rendered.
                    if (isPageLoading) {
                        LinearProgressIndicator(
                            progress = (loadProgress.coerceIn(0, 100) / 100f).coerceAtLeast(0.05f),
                            color = VyroRed,
                            trackColor = Color.Transparent,
                            modifier = Modifier.fillMaxWidth().height(3.dp).align(Alignment.TopCenter),
                        )
                    }
                    if (isPageLoading && loadProgress < 90) {
                        Column(
                            modifier = Modifier.fillMaxSize().background(VyroBackground),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Image(
                                painter = painterResource(R.drawable.vyro_mark),
                                contentDescription = "VYRO",
                                modifier = Modifier.size(64.dp).alpha(logoAlpha),
                            )
                            Spacer(Modifier.height(20.dp))
                            CircularProgressIndicator(color = VyroRed)
                            Spacer(Modifier.height(12.dp))
                            Text("Loading…", color = VyroMuted)
                        }
                    }
                }
            } else {
                // Browser home: search bar above, then the reference
                // layout — sites grid, Bookmarks / History / Sites cards,
                // DNS Protection card. Scrolls so nothing clips on small
                // screens.
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp),
                ) {
                    Spacer(Modifier.height(12.dp))
                    Text("Sites", style = MaterialTheme.typography.titleMedium, color = VyroText)
                    Spacer(Modifier.height(8.dp))
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(4),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height((((SUPPORTED_SITES.size + 3) / 4) * 92).dp),
                        userScrollEnabled = false,
                    ) {
                        items(SUPPORTED_SITES) { site ->
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.clickable {
                                    viewModel.openSite(site)
                                    addressText = site.url
                                    showWebView = true
                                },
                            ) {
                                // Real brand tile, drawn locally — never a
                                // network fetch, so it always renders.
                                SiteBrandIcon(site.name, size = 56.dp)
                                Spacer(Modifier.height(4.dp))
                                Text(site.name, style = MaterialTheme.typography.labelSmall, color = VyroText)
                                if (state.signedInSites.contains(site.name)) {
                                    Text("Signed in", style = MaterialTheme.typography.labelSmall, color = VyroSuccess)
                                }
                            }
                        }
                        item {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.clickable { showAddSite = true },
                            ) {
                                Box(
                                    modifier = Modifier.size(56.dp).background(Color.White, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) { Icon(Icons.Filled.Add, contentDescription = "Add site", tint = VyroRed) }
                                Spacer(Modifier.height(4.dp))
                                Text("Add site", style = MaterialTheme.typography.labelSmall, color = VyroText)
                            }
                        }
                    }

                    if (showAddSite) {
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = customSiteUrl,
                            onValueChange = { customSiteUrl = it },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text("https://example.com", color = VyroMuted) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = {
                                if (customSiteUrl.isNotBlank()) {
                                    viewModel.navigateTo(customSiteUrl)
                                    addressText = customSiteUrl
                                    showAddSite = false
                                    showWebView = true
                                }
                            }),
                            shape = RoundedCornerShape(16.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = VyroSurface,
                                unfocusedContainerColor = VyroSurface,
                                focusedBorderColor = VyroRed,
                                unfocusedBorderColor = VyroBorder,
                                focusedTextColor = VyroText,
                                unfocusedTextColor = VyroText,
                                cursorColor = VyroRed,
                            ),
                        )
                    }

                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                        BrowserHomeCard(
                            icon = Icons.Filled.Bookmark,
                            label = "Bookmarks",
                            count = "${state.bookmarks.size}",
                            onClick = { listSheet = "bookmarks" },
                            modifier = Modifier.weight(1f),
                        )
                        BrowserHomeCard(
                            icon = Icons.Filled.History,
                            label = "History",
                            count = "${state.history.size}",
                            onClick = { listSheet = "history" },
                            modifier = Modifier.weight(1f),
                        )
                        BrowserHomeCard(
                            icon = Icons.Filled.Language,
                            label = "Sites",
                            count = "${SUPPORTED_SITES.size}",
                            onClick = { listSheet = "sites" },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Card(
                        colors = CardDefaults.cardColors(containerColor = VyroSurface),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth().clickable { listSheet = "dns" },
                    ) {
                        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Shield, contentDescription = null, tint = VyroRed)
                            Spacer(Modifier.size(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "DNS Protection · AdGuard",
                                    style = MaterialTheme.typography.titleSmall, color = VyroText,
                                )
                                Text(
                                    if (dnsProtection) "On — ads and trackers are blocked while browsing. Tap to configure."
                                    else "Off — ads and trackers are allowed. Tap to turn it on.",
                                    style = MaterialTheme.typography.bodySmall, color = VyroMuted,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }

        state.detectedVideoUrl?.let { videoUrl ->
            FloatingActionButton(
                onClick = {
                    onDownloadVideo(videoUrl, viewModel.cookiesFor(videoUrl))
                    viewModel.clearDetectedVideo()
                },
                containerColor = VyroRed,
                contentColor = Color.White,
                modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp),
            ) {
                Icon(Icons.Filled.Download, contentDescription = "Download this video")
            }
        }

        // Bookmarks / History / Sites / DNS lists as bottom sheets.
        listSheet?.let { kind ->
            ModalBottomSheet(
                onDismissRequest = { listSheet = null },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = VyroSurface,
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    when (kind) {
                        "bookmarks" -> {
                            Text("Bookmarks", style = MaterialTheme.typography.titleLarge, color = VyroText)
                            Spacer(Modifier.height(12.dp))
                            if (state.bookmarks.isEmpty()) {
                                Text(
                                    "No bookmarks yet. Open a page and tap the bookmark icon in the top bar to save it.",
                                    style = MaterialTheme.typography.bodyMedium, color = VyroMuted,
                                )
                            }
                            state.bookmarks.forEach { bookmark ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { openUrl(bookmark.url) }
                                        .padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(bookmark.name, style = MaterialTheme.typography.bodyLarge, color = VyroText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(bookmark.url, style = MaterialTheme.typography.bodySmall, color = VyroMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    IconButton(onClick = { viewModel.removeBookmark(bookmark.url) }) {
                                        Icon(Icons.Filled.Delete, contentDescription = "Remove bookmark", tint = VyroMuted)
                                    }
                                }
                            }
                        }
                        "history" -> {
                            Text("History", style = MaterialTheme.typography.titleLarge, color = VyroText)
                            Spacer(Modifier.height(12.dp))
                            if (state.history.isEmpty()) {
                                Text("No pages visited yet.", style = MaterialTheme.typography.bodyMedium, color = VyroMuted)
                            }
                            state.history.forEach { url ->
                                Text(
                                    url,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { openUrl(url) }
                                        .padding(vertical = 8.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = VyroText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (state.history.isNotEmpty()) {
                                Spacer(Modifier.height(8.dp))
                                TextButton(onClick = { viewModel.clearHistory() }) {
                                    Text("Clear history", color = VyroRed)
                                }
                            }
                        }
                        "sites" -> {
                            Text("Sites", style = MaterialTheme.typography.titleLarge, color = VyroText)
                            Spacer(Modifier.height(12.dp))
                            SUPPORTED_SITES.forEach { site ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { openUrl(site.url) }
                                        .padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    SiteBrandIcon(site.name, size = 40.dp)
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(site.name, style = MaterialTheme.typography.bodyLarge, color = VyroText)
                                        if (state.signedInSites.contains(site.name)) {
                                            Text("Signed in", style = MaterialTheme.typography.bodySmall, color = VyroSuccess)
                                        }
                                    }
                                }
                            }
                        }
                        "dns" -> {
                            Text("DNS Protection", style = MaterialTheme.typography.titleLarge, color = VyroText)
                            Spacer(Modifier.height(12.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "Block ads and trackers",
                                        style = MaterialTheme.typography.bodyLarge, color = VyroText,
                                    )
                                    Text(
                                        "When on, known ad and tracker hosts are blocked inside the browser. Video sites keep working.",
                                        style = MaterialTheme.typography.bodySmall, color = VyroMuted,
                                    )
                                }
                                Switch(
                                    checked = dnsProtection,
                                    onCheckedChange = { enabled ->
                                        scope.launch { settingsRepo.setDnsProtectionEnabled(enabled) }
                                    },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = Color.White,
                                        checkedTrackColor = VyroRed,
                                        uncheckedThumbColor = VyroMuted,
                                        uncheckedTrackColor = VyroElevated,
                                    ),
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "This blocks requests in VYRO's browser only — it does not change your phone's system DNS.",
                                style = MaterialTheme.typography.bodySmall, color = VyroMuted,
                            )
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable
private fun BrowserHomeCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    count: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = VyroSurface),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.clickable { onClick() },
    ) {
        Column(modifier = Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, tint = VyroRed)
            Spacer(Modifier.height(8.dp))
            Text(label, style = MaterialTheme.typography.bodyMedium, color = VyroText)
            Text(count, style = MaterialTheme.typography.bodySmall, color = VyroMuted)
        }
    }
}

/**
 * Known ad / tracker hosts blocked by DNS Protection inside the browser.
 * Deliberately conservative: no video host (youtube.com, googlevideo.com,
 * facebook.com, tiktok.com, …) is on this list, so playback and sign-in
 * keep working while ad/tracker requests are dropped.
 */
private val AD_TRACKER_HOSTS = setOf(
    "doubleclick.net",
    "googlesyndication.com",
    "googleadservices.com",
    "adservice.google.com",
    "ads.google.com",
    "pagead2.googlesyndication.com",
    "adnxs.com",
    "adsystem.com",
    "amazon-adsystem.com",
    "criteo.com",
    "moatads.com",
    "scorecardresearch.com",
    "googletagmanager.com",
    "googletagservices.com",
)
