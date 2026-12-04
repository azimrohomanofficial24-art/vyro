package com.supaspeed.pro.ui.browser

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.item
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
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import com.supaspeed.pro.ui.components.SupaspeedBackground
import com.supaspeed.pro.ui.components.SupaspeedPink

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

    // Open a specific site when the shell asks (e.g. "Sign in" from Profile).
    androidx.compose.runtime.LaunchedEffect(initialUrl) {
        if (!initialUrl.isNullOrBlank()) {
            viewModel.navigateTo(initialUrl)
            addressText = initialUrl
            showWebView = true
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(SupaspeedBackground)) {
        Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = {
                        if (webViewRef?.canGoBack() == true) webViewRef?.goBack() else showWebView = false
                    },
                    enabled = showWebView || state.canGoBack,
                ) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                }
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

            Spacer(Modifier.height(12.dp))

            if (showWebView) {
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.mediaPlaybackRequiresUserGesture = false
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                    viewModel.onUrlChanged(request.url.toString(), view.canGoBack())
                                    return false
                                }

                                override fun onPageFinished(view: WebView, url: String) {
                                    viewModel.onUrlChanged(url, view.canGoBack())
                                    viewModel.refreshSignedInState()
                                }
                            }
                            webChromeClient = WebChromeClient()
                            loadUrl(state.currentUrl)
                            webViewRef = this
                        }
                    },
                    update = { webView ->
                        if (webView.url != state.currentUrl && state.currentUrl.isNotBlank()) {
                            webView.loadUrl(state.currentUrl)
                        }
                    },
                    modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)),
                )
            } else {
                Text("Sites", style = MaterialTheme.typography.titleMedium, color = Color(0xFF211B3B))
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
                                Text(site.name.take(1), style = MaterialTheme.typography.titleLarge, color = SupaspeedPink)
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(site.name, style = MaterialTheme.typography.labelSmall, color = Color(0xFF211B3B))
                            if (state.signedInSites.contains(site.name)) {
                                Text("Signed in", style = MaterialTheme.typography.labelSmall, color = Color(0xFF20B981))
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
                            Text("Add site", style = MaterialTheme.typography.labelSmall, color = Color(0xFF211B3B))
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
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Shield, contentDescription = null, tint = SupaspeedPink)
                        Spacer(Modifier.size(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("DNS Protection", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "AdGuard DNS blocks ads and trackers while browsing. Toggle it in Settings.",
                                style = MaterialTheme.typography.bodySmall, color = Color(0xFF77728C),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color.White),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.weight(1f).clickable { /* bookmarks list is in state.bookmarks */ },
                    ) {
                        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Bookmark, contentDescription = null, tint = SupaspeedPink)
                            Spacer(Modifier.size(8.dp))
                            Text("Bookmarks (${state.bookmarks.size})", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color.White),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.History, contentDescription = null, tint = SupaspeedPink)
                            Spacer(Modifier.size(8.dp))
                            Text("History (${state.history.size})", style = MaterialTheme.typography.bodyMedium)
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
