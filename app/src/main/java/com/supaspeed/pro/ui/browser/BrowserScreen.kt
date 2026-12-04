package com.supaspeed.pro.ui.browser

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.supaspeed.pro.R
import com.supaspeed.pro.ui.components.SupaspeedBackground
import com.supaspeed.pro.ui.components.SupaspeedPink
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroSuccess
import com.supaspeed.pro.ui.theme.VyroSurface
import com.supaspeed.pro.ui.theme.VyroText

/**
 * In-app browser. Sign-in happens on the official site inside this WebView;
 * the app never asks for or stores the user's site password. Cookies from the
 * WebView session are passed to downloads so signed-in content downloads.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(
    onDownloadVideo: (videoUrl: String, cookies: String?) -> Unit,
    initialUrl: String? = null,
    viewModel: BrowserViewModel = viewModel(),
) {
    val state by viewModel.uiState.collectAsState()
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

    // Open a specific site when the shell asks (e.g. "Sign in" from Profile).
    androidx.compose.runtime.LaunchedEffect(initialUrl) {
        if (!initialUrl.isNullOrBlank()) {
            viewModel.navigateTo(initialUrl)
            addressText = initialUrl
            showWebView = true
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(SupaspeedBackground)) {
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
                    enabled = showWebView || state.canGoBack,
                ) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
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
                    placeholder = { Text("Search Google or type a URL") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "Search") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        viewModel.navigateTo(addressText)
                        showWebView = true
                    }),
                    shape = RoundedCornerShape(28.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = Color.White,
                        unfocusedContainerColor = Color.White,
                    ),
                )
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
                            modifier = Modifier.fillMaxSize().background(SupaspeedBackground),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Image(
                                painter = painterResource(R.drawable.vyro_logo),
                                contentDescription = "VYRO",
                                modifier = Modifier.width(160.dp).height(48.dp).alpha(logoAlpha),
                            )
                            Spacer(Modifier.height(20.dp))
                            CircularProgressIndicator(color = VyroRed)
                            Spacer(Modifier.height(12.dp))
                            Text("Loading…", color = VyroMuted)
                        }
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                Spacer(Modifier.height(12.dp))
                Text("Sites", style = MaterialTheme.typography.titleMedium, color = VyroText)
                Spacer(Modifier.height(8.dp))
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth(),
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
                            Box(
                                modifier = Modifier.size(56.dp).background(Color.White, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                // Letter behind the logo, so a failed
                                // favicon load still shows something neat.
                                Text(site.name.take(1), style = MaterialTheme.typography.titleLarge, color = SupaspeedPink)
                                // Premium real site logo (official favicon,
                                // via Google's favicon service) instead of
                                // a plain letter.
                                AsyncImage(
                                    model = "https://www.google.com/s2/favicons?domain=${Uri.parse(site.url).host}&sz=128",
                                    contentDescription = site.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(56.dp).clip(CircleShape),
                                )
                            }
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
                            ) { Icon(Icons.Filled.Add, contentDescription = "Add site", tint = SupaspeedPink) }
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
                        placeholder = { Text("https://example.com") },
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
                            focusedContainerColor = Color.White, unfocusedContainerColor = Color.White,
                        ),
                    )
                }

                Spacer(Modifier.height(16.dp))
                Card(
                    colors = CardDefaults.cardColors(containerColor = VyroSurface),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Shield, contentDescription = null, tint = SupaspeedPink)
                        Spacer(Modifier.size(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("DNS Protection", style = MaterialTheme.typography.titleSmall, color = VyroText)
                            Text(
                                "AdGuard DNS blocks ads and trackers while browsing. Toggle it in Settings.",
                                style = MaterialTheme.typography.bodySmall, color = VyroMuted,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = VyroSurface),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.weight(1f).clickable { /* bookmarks list is in state.bookmarks */ },
                    ) {
                        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Bookmark, contentDescription = null, tint = SupaspeedPink)
                            Spacer(Modifier.size(8.dp))
                            Text("Bookmarks (${state.bookmarks.size})", style = MaterialTheme.typography.bodyMedium, color = VyroText)
                        }
                    }
                    Card(
                        colors = CardDefaults.cardColors(containerColor = VyroSurface),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.History, contentDescription = null, tint = SupaspeedPink)
                            Spacer(Modifier.size(8.dp))
                            Text("History (${state.history.size})", style = MaterialTheme.typography.bodyMedium, color = VyroText)
                        }
                    }
                }
                if (state.bookmarks.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    state.bookmarks.forEach { bookmark ->
                        Text(
                            bookmark.name,
                            modifier = Modifier.fillMaxWidth().clickable {
                                viewModel.openSite(bookmark)
                                addressText = bookmark.url
                                showWebView = true
                            }.padding(vertical = 6.dp),
                            color = SupaspeedPink,
                        )
                    }
                }
                } // inner sites Column (padding for the sites list only)
            }
        }

        state.detectedVideoUrl?.let { videoUrl ->
            FloatingActionButton(
                onClick = {
                    onDownloadVideo(videoUrl, viewModel.cookiesFor(videoUrl))
                    viewModel.clearDetectedVideo()
                },
                containerColor = SupaspeedPink,
                contentColor = Color.White,
                modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp),
            ) {
                Icon(Icons.Filled.Download, contentDescription = "Download this video")
            }
        }
    }
}
