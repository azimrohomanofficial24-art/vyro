package com.supaspeed.pro.ui.details

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.supaspeed.pro.data.ytdlp.YtDlpBridge
import com.supaspeed.pro.ui.components.ErrorState
import com.supaspeed.pro.ui.components.LoadingState
import com.supaspeed.pro.ui.components.VideoItem
import com.supaspeed.pro.ui.components.VyroPrimaryButton
import com.supaspeed.pro.ui.components.formatDuration
import com.supaspeed.pro.ui.home.HomeViewModel
import com.supaspeed.pro.ui.theme.VyroBackground
import com.supaspeed.pro.ui.theme.VyroElevated
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroText

/**
 * Video Details (design 07): hero thumbnail, title, channel / views /
 * duration, Download button (opens the quality sheet) and Play option.
 * If the video was opened from a plain URL the metadata is resolved live
 * through yt-dlp — no demo data.
 */
@Composable
fun VideoDetailsScreen(
    videoUrl: String,
    initialVideo: VideoItem?,
    onDownload: (VideoItem) -> Unit,
    onPlay: (VideoItem) -> Unit,
    onBack: () -> Unit,
) {
    var video by remember { mutableStateOf(initialVideo) }
    var error by remember { mutableStateOf<String?>(null) }
    var reloadTick by remember { mutableStateOf(0) }

    LaunchedEffect(videoUrl, reloadTick) {
        if (video == null && videoUrl.isNotBlank()) {
            error = null
            runCatching { YtDlpBridge().resolveUrl(videoUrl) }.onSuccess { info ->
                video = VideoItem(
                    id = info.id.ifBlank { videoUrl },
                    title = info.title,
                    channel = info.uploader,
                    views = HomeViewModel.formatCount(info.viewCount),
                    age = info.uploadDateLabel,
                    durationSec = info.durationSec,
                    thumbnailUrl = info.thumbnailUrl,
                    videoUrl = info.webpageUrl.ifBlank { videoUrl },
                )
            }.onFailure { e ->
                // Friendly line only — never the raw yt-dlp traceback.
                error = YtDlpBridge.friendlyError(e)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(VyroBackground)
            .verticalScroll(rememberScrollState()),
    ) {
        Box {
            if (video != null) {
                AsyncImage(
                    model = video!!.thumbnailUrl,
                    contentDescription = video!!.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .background(VyroElevated),
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .background(VyroElevated),
                )
            }
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .size(48.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(Color.Black.copy(alpha = 0.6f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
            }
        }
        when {
            error != null -> ErrorState(
                "Could not load video",
                error ?: "",
                onRetry = { reloadTick++ },
            )
            video == null -> LoadingState("Loading video…")
            else -> {
                val v = video!!
                Column(Modifier.padding(16.dp)) {
                    Text(
                        v.title,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = VyroText,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        listOf(v.channel, v.views, v.age, formatDuration(v.durationSec))
                            .filter { it.isNotBlank() }.joinToString(" • "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = VyroMuted,
                    )
                    Spacer(Modifier.height(20.dp))
                    VyroPrimaryButton(
                        text = "Download",
                        onClick = { onDownload(v) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(12.dp))
                    // The whole row is the Play button — before, only the
                    // small red circle at the end was tappable, so the row
                    // looked like a button that did nothing.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(26.dp))
                            .background(VyroElevated)
                            .clickable { onPlay(v) }
                            .padding(vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Spacer(Modifier.width(16.dp))
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = VyroRed)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Play",
                            style = MaterialTheme.typography.titleMedium,
                            color = VyroText,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { onPlay(v) }, modifier = Modifier.size(48.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .background(VyroRed, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = "Play", tint = Color.White)
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(
                        "Downloads save to Downloads/VYRO with audio included. " +
                            "Only download content you own or are allowed to download.",
                        style = MaterialTheme.typography.bodySmall,
                        color = VyroMuted,
                    )
                }
            }
        }
    }
}
