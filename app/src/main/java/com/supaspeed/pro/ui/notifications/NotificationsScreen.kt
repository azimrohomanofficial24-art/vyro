package com.supaspeed.pro.ui.notifications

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Error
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.supaspeed.pro.data.download.DownloadRepository
import com.supaspeed.pro.data.download.DownloadStatus
import com.supaspeed.pro.data.download.DownloadTaskEntity
import com.supaspeed.pro.ui.components.EmptyState
import com.supaspeed.pro.ui.downloads.DownloadsViewModel
import com.supaspeed.pro.ui.theme.VyroBackground
import com.supaspeed.pro.ui.theme.VyroError
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroSuccess
import com.supaspeed.pro.ui.theme.VyroSurface
import com.supaspeed.pro.ui.theme.VyroText

/**
 * Notifications (design 15). Real download events only, derived from the
 * engine's persisted task list: completed, failed and in-progress
 * downloads. No fake notifications are ever shown. (The system
 * notifications themselves are posted by DownloadNotifier and are ON by
 * default.)
 */
@Composable
fun NotificationsScreen() {
    val context = LocalContext.current
    val repository = remember { DownloadRepository.get(context.applicationContext) }
    val tasks by repository.tasks.collectAsState()

    val events = tasks
        .filter { it.statusEnum != DownloadStatus.CANCELLED }
        .sortedByDescending { it.completedAt ?: it.createdAt }

    Column(
        modifier = Modifier.fillMaxSize().background(VyroBackground).padding(16.dp),
    ) {
        Text(
            "Notifications",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = VyroText,
        )
        Text("Download activity", style = MaterialTheme.typography.bodyMedium, color = VyroMuted)
        Spacer(Modifier.height(16.dp))
        if (events.isEmpty()) {
            EmptyState(
                "No notifications yet",
                "When a download completes or fails, it will show up here.",
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(events, key = { it.id }) { task ->
                    NotificationRow(task = task)
                }
            }
        }
    }
}

@Composable
private fun NotificationRow(task: DownloadTaskEntity) {
    val (icon, tint, title, body) = when (task.statusEnum) {
        DownloadStatus.COMPLETED -> Quad(
            Icons.Filled.CheckCircle, VyroSuccess,
            "Download complete",
            "${task.title} • ${DownloadsViewModel.formatSize(task.totalBytes.coerceAtLeast(task.downloadedBytes))}",
        )
        DownloadStatus.FAILED -> Quad(
            Icons.Filled.Error, VyroError,
            "Download failed",
            task.error?.takeIf { it.isNotBlank() }?.let { "${task.title} • $it" } ?: task.title,
        )
        DownloadStatus.PAUSED -> Quad(
            Icons.Filled.Download, VyroMuted,
            "Download paused",
            "${task.title} • ${(task.progress * 100).toInt()}% downloaded",
        )
        DownloadStatus.QUEUED -> Quad(
            Icons.Filled.Download, VyroMuted,
            "Download queued",
            task.title,
        )
        else -> Quad(
            Icons.Filled.Download, VyroRed,
            "Downloading",
            "${task.title} • ${(task.progress * 100).toInt()}% • ${DownloadsViewModel.formatSpeed(task.speedBytesPerSec)}",
        )
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = VyroSurface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.layout.Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(tint.copy(alpha = 0.15f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = VyroText)
                Text(body, style = MaterialTheme.typography.bodySmall, color = VyroMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private data class Quad(val icon: ImageVector, val tint: Color, val title: String, val body: String)
