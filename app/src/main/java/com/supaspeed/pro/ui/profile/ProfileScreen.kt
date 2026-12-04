package com.supaspeed.pro.ui.profile

import android.webkit.CookieManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.align
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.supaspeed.pro.data.download.DownloadRepository
import com.supaspeed.pro.data.download.DownloadStatus
import com.supaspeed.pro.ui.browser.SUPPORTED_SITES
import com.supaspeed.pro.ui.components.SectionHeader
import com.supaspeed.pro.ui.downloads.DownloadsViewModel
import com.supaspeed.pro.ui.theme.VyroBackground
import com.supaspeed.pro.ui.theme.VyroError
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroSuccess
import com.supaspeed.pro.ui.theme.VyroSurface
import com.supaspeed.pro.ui.theme.VyroText

/**
 * Profile (design 13). Sign-in state is read live from the WebView
 * [CookieManager] — a site shows "Signed in" only when it actually has
 * cookies in this app's WebView. Tapping Sign in opens the site in the
 * in-app browser ([onOpenSite]); the app never handles the password.
 *
 * Stats are real: download count + total size come from the engine's
 * persisted task list. No name, avatar, "Premium User" badge or download
 * counts are invented — the design's concept-board profile ("Azim Miya",
 * 124 downloads, 12.5 GB) is demo data and is NOT reproduced here.
 */
@Composable
fun ProfileScreen(
    onOpenSite: (url: String) -> Unit,
    onOpenBrowser: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenWatchLater: () -> Unit = {},
    onOpenPlaylists: () -> Unit = {},
    onOpenAbout: () -> Unit = {},
    onOpenNotifications: () -> Unit = {},
) {
    val context = LocalContext.current
    var refreshTick by remember { mutableStateOf(0) }
    // Re-read cookies on every composition triggered by the refresh button.
    @Suppress("UNUSED_VARIABLE")
    val tick = refreshTick
    val repository = remember { DownloadRepository.get(context.applicationContext) }
    val tasks by repository.tasks.collectAsState()
    val completedTasks = tasks.filter { it.statusEnum == DownloadStatus.COMPLETED }
    val totalBytes = completedTasks.sumOf { it.totalBytes.coerceAtLeast(it.downloadedBytes).coerceAtLeast(0) }

    Column(
        modifier = Modifier.fillMaxSize().background(VyroBackground)
            .verticalScroll(rememberScrollState()).padding(16.dp),
    ) {
        Text("Profile", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = VyroText)
        Spacer(Modifier.height(16.dp))

        // Real stats only.
        Card(
            colors = CardDefaults.cardColors(containerColor = VyroSurface),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(modifier = Modifier.padding(16.dp)) {
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${completedTasks.size}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = VyroText)
                    Text("Downloads", style = MaterialTheme.typography.bodySmall, color = VyroMuted)
                }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(DownloadsViewModel.formatSize(totalBytes), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = VyroText)
                    Text("Downloaded", style = MaterialTheme.typography.bodySmall, color = VyroMuted)
                }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${tasks.count { it.statusEnum == DownloadStatus.DOWNLOADING || it.statusEnum == DownloadStatus.QUEUED }}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = VyroText)
                    Text("Active", style = MaterialTheme.typography.bodySmall, color = VyroMuted)
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Card(
            colors = CardDefaults.cardColors(containerColor = VyroSurface),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Lock, contentDescription = null, tint = VyroRed, modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Direct & Secure Session", style = MaterialTheme.typography.titleMedium, color = VyroText)
                    Text(
                        "Sign in on the official site inside the app. Your login stays in the site's own session — VYRO never sees or stores your password.",
                        style = MaterialTheme.typography.bodySmall, color = VyroMuted,
                    )
                }
            }
        }

        Spacer(Modifier.height(20.dp))
        SectionHeader("Supported Sites")
        Spacer(Modifier.height(8.dp))
        SUPPORTED_SITES.filterNot { it.isStatusSaver }.forEach { site ->
            val cookies = CookieManager.getInstance().getCookie(site.url)
            val signedIn = !cookies.isNullOrBlank()
            Card(
                colors = CardDefaults.cardColors(containerColor = VyroSurface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            ) {
                Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Language, contentDescription = null, tint = VyroRed)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(site.name, style = MaterialTheme.typography.titleSmall, color = VyroText)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (signedIn) {
                                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = VyroSuccess, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Signed in", style = MaterialTheme.typography.bodySmall, color = VyroSuccess)
                            } else {
                                Text("Not signed in", style = MaterialTheme.typography.bodySmall, color = VyroMuted)
                            }
                        }
                    }
                    if (signedIn) {
                        TextButton(onClick = {
                            CookieManager.getInstance().removeAllCookies {}
                            refreshTick++
                        }) { Text("Sign out", color = VyroError) }
                    } else {
                        Button(
                            onClick = { onOpenSite(site.url) },
                            colors = ButtonDefaults.buttonColors(containerColor = VyroRed),
                            shape = RoundedCornerShape(20.dp),
                        ) { Text("Sign in", color = Color.White) }
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))
        ProfileRow(icon = Icons.Filled.BookmarkAdd, title = "Watch Later", subtitle = "Your saved videos", onClick = onOpenWatchLater)
        ProfileRow(icon = Icons.Filled.PlaylistPlay, title = "Playlists", subtitle = "Your collections", onClick = onOpenPlaylists)
        ProfileRow(icon = Icons.Filled.Notifications, title = "Notifications", subtitle = "Download activity", onClick = onOpenNotifications)
        ProfileRow(icon = Icons.Filled.Settings, title = "Settings", subtitle = "Downloads, player, account", onClick = onOpenSettings)
        ProfileRow(icon = Icons.Filled.Info, title = "About VYRO", subtitle = "Version and info", onClick = onOpenAbout)

        Spacer(Modifier.height(20.dp))
        Card(
            colors = CardDefaults.cardColors(containerColor = VyroSurface),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp)) {
                Text("Any other website", style = MaterialTheme.typography.titleMedium, color = VyroText)
                Spacer(Modifier.height(4.dp))
                Text(
                    "You can open almost any website in the built-in browser and download public videos from it. Only the supported sites above offer sign-in.",
                    style = MaterialTheme.typography.bodySmall, color = VyroMuted,
                )
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onOpenBrowser) { Text("Open browser", color = VyroRed) }
            }
        }

        Spacer(Modifier.height(24.dp))
        Text(
            "VYRO v1.2.5",
            style = MaterialTheme.typography.bodySmall,
            color = VyroMuted,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        TextButton(onClick = { refreshTick++ }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text("Refresh sign-in status", color = VyroRed)
        }
    }
}

@Composable
private fun ProfileRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = VyroSurface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { onClick() },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = VyroRed)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = VyroText)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = VyroMuted)
            }
            Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = VyroMuted)
        }
    }
}
