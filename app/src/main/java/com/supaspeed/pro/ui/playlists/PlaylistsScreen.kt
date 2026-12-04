package com.supaspeed.pro.ui.playlists

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.supaspeed.pro.ui.downloads.DownloadsViewModel
import com.supaspeed.pro.ui.downloads.WatchLaterRepository
import com.supaspeed.pro.ui.components.EmptyState
import com.supaspeed.pro.ui.theme.VyroBackground
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroSurface
import com.supaspeed.pro.ui.theme.VyroText

/**
 * Playlists (design 12). Only real collections are shown — no invented
 * content: Watch Later (the user's saved videos), Downloaded Videos and
 * Downloaded Music (built from the real completed downloads). There is
 * no custom-playlist storage in the app, so none is faked here.
 */
@Composable
fun PlaylistsScreen(
    onOpenWatchLater: () -> Unit,
    onOpenLibrary: () -> Unit,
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
    val watchLaterRepo = remember { WatchLaterRepository(context.applicationContext) }
    val watchLater by watchLaterRepo.items.collectAsState(initial = emptyList())

    val videos = completed.filter {
        it.filePath.endsWith(".mp4", true) || it.filePath.endsWith(".mkv", true) || it.filePath.endsWith(".webm", true)
    }
    val music = completed.filter {
        it.filePath.endsWith(".mp3", true) || it.filePath.endsWith(".m4a", true) || it.filePath.endsWith(".opus", true)
    }

    val playlists = listOf(
        PlaylistEntry("Watch Later", "${watchLater.size} saved video${if (watchLater.size == 1) "" else "s"}", Icons.Filled.BookmarkAdd, onOpenWatchLater),
        PlaylistEntry("Downloaded Videos", "${videos.size} video${if (videos.size == 1) "" else "s"} offline", Icons.Filled.VideoLibrary, onOpenLibrary),
        PlaylistEntry("Downloaded Music", "${music.size} track${if (music.size == 1) "" else "s"} offline", Icons.Filled.MusicNote, onOpenLibrary),
    )

    Column(
        modifier = Modifier.fillMaxSize().background(VyroBackground).padding(16.dp),
    ) {
        Text(
            "Playlists",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = VyroText,
        )
        Text("Your collections", style = MaterialTheme.typography.bodyMedium, color = VyroMuted)
        Spacer(Modifier.height(16.dp))
        if (playlists.all { it.subtitle.startsWith("0 ") }) {
            EmptyState(
                "No playlists yet",
                "Save videos to Watch Later or download something — your collections will appear here.",
            )
        }
        LazyColumn(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
            items(playlists, key = { it.title }) { playlist ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = VyroSurface),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().clickable { playlist.onOpen() },
                ) {
                    Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(playlist.icon, contentDescription = null, tint = VyroRed)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(playlist.title, style = MaterialTheme.typography.titleSmall, color = VyroText)
                            Text(playlist.subtitle, style = MaterialTheme.typography.bodySmall, color = VyroMuted)
                        }
                        Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = VyroMuted)
                    }
                }
            }
        }
    }
}

private data class PlaylistEntry(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val onOpen: () -> Unit,
)
