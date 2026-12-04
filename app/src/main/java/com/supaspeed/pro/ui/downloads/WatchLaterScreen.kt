package com.supaspeed.pro.ui.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkRemove
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.supaspeed.pro.ui.components.AudioFormat
import com.supaspeed.pro.ui.components.EmptyState
import com.supaspeed.pro.ui.components.VideoItem
import com.supaspeed.pro.ui.components.VideoQualityOption
import com.supaspeed.pro.ui.components.formatDuration
import com.supaspeed.pro.ui.theme.VyroBackground
import com.supaspeed.pro.ui.theme.VyroElevated
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroSurface
import com.supaspeed.pro.ui.theme.VyroText
import kotlinx.coroutines.launch

/**
 * Watch Later list. Videos the user saved explicitly; tapping Play streams
 * the video through the in-app player (resolved via yt-dlp), tapping the
 * download icon opens the real format sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WatchLaterScreen(
    onPlayVideo: (VideoItem) -> Unit,
    onDownloadEnqueue: (VideoItem, AudioFormat, VideoQualityOption, Boolean) -> Unit,
) {
    val context = LocalContext.current
    val repo = remember { WatchLaterRepository(context.applicationContext) }
    val items by repo.items.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var selectedVideo by remember { mutableStateOf<VideoItem?>(null) }

    Column(
        modifier = Modifier.fillMaxSize().background(VyroBackground).padding(16.dp),
    ) {
        Text("Watch Later", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = VyroText)
        Text(
            "${items.size} saved video${if (items.size == 1) "" else "s"}",
            style = MaterialTheme.typography.bodyMedium, color = VyroMuted,
        )
        Spacer(Modifier.height(16.dp))
        if (items.isEmpty()) {
            EmptyState(
                "Nothing saved yet",
                "Tap the Watch Later button on any video to save it here.",
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(items, key = { it.id }) { video ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = VyroSurface),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            AsyncImage(
                                model = video.thumbnailUrl,
                                contentDescription = video.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(width = 96.dp, height = 56.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(VyroElevated),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    video.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = VyroText,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    listOf(video.channel, formatDuration(video.durationSec))
                                        .filter { it.isNotBlank() }.joinToString(" • "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = VyroMuted,
                                )
                            }
                            IconButton(onClick = { onPlayVideo(video) }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = "Play", tint = VyroRed)
                            }
                            IconButton(onClick = { selectedVideo = video }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Filled.Download, contentDescription = "Download", tint = VyroRed)
                            }
                            IconButton(onClick = { scope.launch { repo.remove(video.id) } }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Filled.BookmarkRemove, contentDescription = "Remove from Watch Later", tint = VyroMuted)
                            }
                        }
                    }
                }
            }
        }
    }

    selectedVideo?.let { video ->
        androidx.compose.material3.ModalBottomSheet(
            onDismissRequest = { selectedVideo = null },
            containerColor = VyroSurface,
        ) {
            FormatSheet(
                video = video,
                onDownload = { format, quality, audioMode ->
                    selectedVideo = null
                    onDownloadEnqueue(video, format, quality, audioMode)
                },
                onWatchLater = { selectedVideo = null },
                onDismiss = { selectedVideo = null },
                isWatchLaterSaved = true,
            )
        }
    }
}
