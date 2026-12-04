package com.supaspeed.pro.ui.library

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
import androidx.compose.foundation.layout.matchParentSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.item
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.supaspeed.pro.ui.downloads.CompletedDownload
import com.supaspeed.pro.ui.downloads.DownloadsViewModel
import com.supaspeed.pro.ui.downloads.WatchLaterRepository
import com.supaspeed.pro.ui.components.EmptyState
import com.supaspeed.pro.ui.components.SectionHeader
import com.supaspeed.pro.ui.theme.VyroBackground
import com.supaspeed.pro.ui.theme.VyroElevated
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroSurface
import com.supaspeed.pro.ui.theme.VyroText

/**
 * Offline Library (design 10): completed / offline files plus Watch
 * Later, with filter chips (All / Video / Music / Pictures). Everything
 * listed is a real downloaded file or a real Watch Later save.
 */
@Composable
fun LibraryScreen(
    onPlay: (filePath: String, title: String, videoId: String) -> Unit,
    onOpenWatchLater: () -> Unit = {},
    onOpenPlaylists: () -> Unit = {},
    viewModel: DownloadsViewModel = run {
        val ctx = LocalContext.current
        val queue = remember { com.supaspeed.pro.data.download.EngineDownloadQueue(ctx.applicationContext) }
        val repo = remember { WatchLaterRepository(ctx.applicationContext) }
        viewModel(factory = object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                DownloadsViewModel(queue, repo) as T
        })
    },
) {
    val context = LocalContext.current
    val completed by viewModel.completed.collectAsState()
    val filter by viewModel.filter.collectAsState()
    val watchLaterRepo = remember { WatchLaterRepository(context.applicationContext) }
    val watchLater by watchLaterRepo.items.collectAsState(initial = emptyList())

    Column(
        modifier = Modifier.fillMaxSize().background(VyroBackground).padding(16.dp),
    ) {
        Text(
            "Library",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = VyroText,
        )
        Text(
            "Your offline files",
            style = MaterialTheme.typography.bodyMedium,
            color = VyroMuted,
        )
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Card(
                colors = CardDefaults.cardColors(containerColor = VyroSurface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.weight(1f).clickable { onOpenWatchLater() },
            ) {
                Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.BookmarkAdd, contentDescription = null, tint = VyroRed)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("Watch Later", style = MaterialTheme.typography.titleSmall, color = VyroText)
                        Text("${watchLater.size} saved", style = MaterialTheme.typography.bodySmall, color = VyroMuted)
                    }
                }
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = VyroSurface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.weight(1f).clickable { onOpenPlaylists() },
            ) {
                Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.PlaylistPlay, contentDescription = null, tint = VyroRed)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("Playlists", style = MaterialTheme.typography.titleSmall, color = VyroText)
                        Text("${completed.size} downloaded", style = MaterialTheme.typography.bodySmall, color = VyroMuted)
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("All", "Video", "Music", "Pictures").forEach { f ->
                AssistChip(
                    onClick = { viewModel.setFilter(f) },
                    label = { Text(f) },
                    colors = AssistChipDefaults.assistChipColors(
                        containerColor = if (filter == f) VyroRed else VyroSurface,
                        labelColor = if (filter == f) Color.White else VyroText,
                    ),
                    border = null,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        val shown = when (filter) {
            "Music" -> completed.filter { it.filePath.endsWith(".mp3", true) || it.filePath.endsWith(".m4a", true) || it.filePath.endsWith(".opus", true) }
            "Video" -> completed.filter { it.filePath.endsWith(".mp4", true) || it.filePath.endsWith(".mkv", true) || it.filePath.endsWith(".webm", true) }
            "Pictures" -> completed.filter { it.filePath.endsWith(".jpg", true) || it.filePath.endsWith(".png", true) || it.filePath.endsWith(".webp", true) }
            else -> completed
        }
        if (shown.isEmpty()) {
            EmptyState(
                "Library is empty",
                "Downloaded videos and music will appear here for offline playback.",
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize()) {
                item { SectionHeader("Offline files (${shown.size})") }
                items(shown, key = { it.id }) { item ->
                    LibraryRow(item = item, onPlay = { onPlay(item.filePath, item.title, item.id.toString()) })
                }
            }
        }
    }
}

@Composable
private fun LibraryRow(item: CompletedDownload, onPlay: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = VyroSurface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().clickable { onPlay() },
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(width = 72.dp, height = 44.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(VyroElevated),
                contentAlignment = Alignment.Center,
            ) {
                AsyncImage(
                    model = item.thumbnailUrl, contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
                if (item.thumbnailUrl.isBlank()) {
                    Icon(Icons.Filled.MusicNote, contentDescription = null, tint = VyroMuted)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.titleSmall, color = VyroText, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(DownloadsViewModel.formatSize(item.sizeBytes), style = MaterialTheme.typography.bodySmall, color = VyroMuted)
                Text(
                    item.filePath,
                    style = MaterialTheme.typography.bodySmall,
                    color = VyroMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onPlay, modifier = Modifier.size(48.dp)) {
                Box(
                    modifier = Modifier.size(40.dp).background(VyroRed, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = "Play", tint = Color.White)
                }
            }
        }
    }
}
