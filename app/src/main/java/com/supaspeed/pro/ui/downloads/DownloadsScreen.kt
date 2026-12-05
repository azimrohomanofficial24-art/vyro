package com.supaspeed.pro.ui.downloads

import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.supaspeed.pro.data.model.VideoInfo
import com.supaspeed.pro.data.model.formatSizeLabel
import com.supaspeed.pro.settings.SettingsRepository
import com.supaspeed.pro.ui.components.AUDIO_FORMATS
import com.supaspeed.pro.ui.components.AudioFormat
import com.supaspeed.pro.ui.components.EmptyState
import com.supaspeed.pro.ui.components.FormatRow
import com.supaspeed.pro.ui.components.SectionHeader
import com.supaspeed.pro.ui.components.VIDEO_QUALITIES
import com.supaspeed.pro.ui.components.VideoItem
import com.supaspeed.pro.ui.components.VideoQualityOption
import com.supaspeed.pro.ui.components.VyroPrimaryButton
import com.supaspeed.pro.ui.components.formatDuration
import com.supaspeed.pro.ui.theme.VyroBackground
import com.supaspeed.pro.ui.theme.VyroBorder
import com.supaspeed.pro.ui.theme.VyroElevated
import com.supaspeed.pro.ui.theme.VyroError
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroSurface
import com.supaspeed.pro.ui.theme.VyroText
import kotlinx.coroutines.launch
import java.io.File

/**
 * Download Manager (design 09): active downloads with progress bar,
 * speed and ETA, Pause / Resume / Cancel; completed rows show the REAL
 * saved path (/Download/VYRO/…) and play on tap. All state comes from
 * DownloadsViewModel (engine Room tasks) — no demo rows.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    onPlay: (filePath: String, title: String, videoId: String) -> Unit,
    onOpenWatchLater: () -> Unit = {},
    onGrantStorageAccess: () -> Unit = {},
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
    val active by viewModel.active.collectAsState()
    val completed by viewModel.completed.collectAsState()
    val failed by viewModel.failed.collectAsState()
    val filter by viewModel.filter.collectAsState()
    val scope = rememberCoroutineScope()
    val settingsRepo = remember { SettingsRepository(context.applicationContext) }
    var vaultPinPrompt by remember { mutableStateOf<CompletedDownload?>(null) }

    Column(
        modifier = Modifier.fillMaxSize().background(VyroBackground).padding(16.dp),
    ) {
        Text(
            "Downloads",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = VyroText,
        )
        Spacer(Modifier.height(12.dp))
        // Storage permission banner: without All-files access, downloads
        // land in the app's own folder, where no gallery or file manager
        // can see them. This is the permission the user asked about —
        // it has to be findable right here, not only in Settings.
        if (!Environment.isExternalStorageManager()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = VyroSurface),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, VyroRed),
                modifier = Modifier.fillMaxWidth().clickable { onGrantStorageAccess() },
            ) {
                Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Folder, contentDescription = null, tint = VyroRed)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Storage permission needed", style = MaterialTheme.typography.titleSmall, color = VyroText)
                        Text(
                            "Videos are saving inside the app folder and won't appear in your Gallery. Tap Grant, then turn ON \"Allow access to all files\" on the settings page that opens.",
                            style = MaterialTheme.typography.bodySmall, color = VyroMuted,
                        )
                    }
                    Text("Grant", style = MaterialTheme.typography.titleSmall, color = VyroRed)
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        Card(
            colors = CardDefaults.cardColors(containerColor = VyroSurface),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().clickable { onOpenWatchLater() },
        ) {
            Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.BookmarkAdd, contentDescription = null, tint = VyroRed)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Watch Later", style = MaterialTheme.typography.titleSmall, color = VyroText)
                    Text("Videos you saved to watch later", style = MaterialTheme.typography.bodySmall, color = VyroMuted)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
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
        Spacer(Modifier.height(8.dp))
        Text(
            "Saved Offline: ${completed.size} file${if (completed.size == 1) "" else "s"}",
            style = MaterialTheme.typography.bodyMedium, color = VyroMuted,
        )
        Spacer(Modifier.height(12.dp))

        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize()) {
            if (active.isNotEmpty()) {
                item { SectionHeader("Active downloads") }
                items(active, key = { it.id }) { item ->
                    ActiveDownloadRow(
                        item = item,
                        onPause = { viewModel.pause(item.id) },
                        onResume = { viewModel.resume(item.id) },
                        onCancel = { viewModel.cancel(item.id) },
                    )
                }
            }
            // Failed downloads used to vanish from this screen entirely
            // (the row hit 100% during the merge, the merge failed, and
            // nothing remained). They now stay visible with the reason
            // and a Retry button.
            if (failed.isNotEmpty()) {
                item { SectionHeader("Failed downloads") }
                items(failed, key = { it.id }) { item ->
                    FailedDownloadRow(
                        item = item,
                        onRetry = { viewModel.retryFailed(item.id) },
                        onDelete = { viewModel.deleteFailed(item.id) },
                    )
                }
            }
            item { SectionHeader("Completed") }
            val shown = when (filter) {
                "Music" -> completed.filter { it.filePath.endsWith(".mp3", true) || it.filePath.endsWith(".m4a", true) || it.filePath.endsWith(".opus", true) }
                "Video" -> completed.filter { it.filePath.endsWith(".mp4", true) || it.filePath.endsWith(".mkv", true) || it.filePath.endsWith(".webm", true) }
                "Pictures" -> completed.filter { it.filePath.endsWith(".jpg", true) || it.filePath.endsWith(".png", true) || it.filePath.endsWith(".webp", true) }
                else -> completed
            }
            if (shown.isEmpty()) {
                item { EmptyState("Nothing downloaded yet", "Downloaded videos and music will appear here.") }
            }
            items(shown, key = { it.id }) { item ->
                CompletedDownloadRow(
                    item = item,
                    onPlay = { onPlay(item.filePath, item.title, item.id.toString()) },
                    onShare = {
                        // Share through FileProvider (file:// URIs are
                        // rejected on Android 7+).
                        val uri = runCatching {
                            androidx.core.content.FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                File(item.filePath),
                            )
                        }.getOrNull() ?: Uri.fromFile(File(item.filePath))
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "*/*"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(intent, "Share ${item.title}"))
                    },
                    onDelete = { viewModel.deleteCompleted(item.id) },
                    onMoveToVault = { vaultPinPrompt = item },
                )
            }
        }
    }

    vaultPinPrompt?.let { item ->
        VaultPinSheet(
            onConfirm = { pin ->
                scope.launch {
                    val ok = settingsRepo.verifyVaultPin(pin)
                    if (ok) {
                        val vaultDir = File(context.filesDir, "vault")
                        viewModel.moveToVault(File(item.filePath), vaultDir)
                        viewModel.deleteCompleted(item.id)
                    }
                    vaultPinPrompt = null
                }
            },
            onDismiss = { vaultPinPrompt = null },
        )
    }
}

@Composable
private fun ActiveDownloadRow(
    item: ActiveDownload,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
) {
    Card(colors = CardDefaults.cardColors(containerColor = VyroSurface), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AsyncImage(
                    model = item.thumbnailUrl, contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(width = 72.dp, height = 44.dp).clip(RoundedCornerShape(8.dp)).background(VyroElevated),
                )
                Spacer(Modifier.width(12.dp))
                Text(item.title, style = MaterialTheme.typography.titleSmall, color = VyroText, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                IconButton(onClick = onCancel, modifier = Modifier.size(48.dp)) { Icon(Icons.Filled.Delete, contentDescription = "Cancel download", tint = VyroMuted) }
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { item.progress },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                color = VyroRed,
                trackColor = VyroElevated,
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${DownloadsViewModel.formatSize(item.downloadedBytes)} / ${DownloadsViewModel.formatSize(item.totalBytes)} • ${DownloadsViewModel.formatSpeed(item.speedBytesPerSec)} • ${DownloadsViewModel.formatEta(item.etaSeconds)}",
                    style = MaterialTheme.typography.bodySmall, color = VyroMuted, modifier = Modifier.weight(1f),
                )
                if (item.state == DownloadState.PAUSED) {
                    TextButton(onClick = onResume) { Text("Resume", color = VyroRed) }
                } else {
                    IconButton(onClick = onPause, modifier = Modifier.size(48.dp)) { Icon(Icons.Filled.Pause, contentDescription = "Pause download", tint = VyroRed) }
                }
            }
        }
    }
}

@Composable
private fun FailedDownloadRow(
    item: FailedDownload,
    onRetry: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(colors = CardDefaults.cardColors(containerColor = VyroSurface), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AsyncImage(
                    model = item.thumbnailUrl, contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(width = 72.dp, height = 44.dp).clip(RoundedCornerShape(8.dp)).background(VyroElevated),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.title, style = MaterialTheme.typography.titleSmall, color = VyroText, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    // FAILURE 1 (2026-12-05): the FULL failure reason,
                    // wrapped over as many lines as it needs — the old
                    // maxLines = 2 + Ellipsis cut the cause off, and the
                    // stored reason itself was truncated to 90 chars.
                    // The reason is still first-line-only in storage,
                    // never a raw stderr dump.
                    Text(item.error, style = MaterialTheme.typography.bodySmall, color = VyroError)
                    // FAILURE 1: version tag — makes clear whether this
                    // task failed on an old build. Hidden for rows that
                    // failed before the stamp existed (blank version).
                    if (item.failedVersion.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Box(
                            modifier = Modifier
                                .background(VyroElevated, RoundedCornerShape(4.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                "v${item.failedVersion}",
                                style = MaterialTheme.typography.labelSmall,
                                color = VyroMuted,
                            )
                        }
                    }
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) { Icon(Icons.Filled.Delete, contentDescription = "Delete", tint = VyroMuted) }
            }
            Spacer(Modifier.height(8.dp))
            VyroPrimaryButton(text = "Retry download", onClick = onRetry, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun CompletedDownloadRow(
    item: CompletedDownload,
    onPlay: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    onMoveToVault: () -> Unit,
) {
    var showMenu by remember { mutableStateOf(false) }
    Card(colors = CardDefaults.cardColors(containerColor = VyroSurface), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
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
                // Real saved path (bug 3): shows where the file actually is.
                Text(
                    item.filePath,
                    style = MaterialTheme.typography.bodySmall,
                    color = VyroMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onPlay, modifier = Modifier.size(48.dp)) { Icon(Icons.Filled.PlayArrow, contentDescription = "Play", tint = VyroRed) }
            IconButton(onClick = onShare, modifier = Modifier.size(48.dp)) { Icon(Icons.Filled.Share, contentDescription = "Share", tint = VyroMuted) }
            IconButton(onClick = { showMenu = !showMenu }, modifier = Modifier.size(48.dp)) { Icon(Icons.Filled.MoreVert, contentDescription = "More options", tint = VyroMuted) }
        }
        if (showMenu) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { showMenu = false; onMoveToVault() }) {
                    Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Move to Private Vault", color = VyroText)
                }
                TextButton(onClick = { showMenu = false; onDelete() }) {
                    Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Delete", color = VyroError)
                }
            }
        }
    }
}

/** Vault PIN entry as a dark bottom sheet (never a system dialog). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VaultPinSheet(onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var pin by remember { mutableStateOf("") }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = VyroSurface,
    ) {
        Column(Modifier.padding(16.dp)) {
            Text("Enter vault PIN", style = MaterialTheme.typography.titleLarge, color = VyroText)
            Spacer(Modifier.height(8.dp))
            Text(
                "The file will be moved to your Private Vault, hidden behind your PIN.",
                style = MaterialTheme.typography.bodyMedium,
                color = VyroMuted,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = pin,
                onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) pin = it },
                singleLine = true,
                placeholder = { Text("4–8 digit PIN", color = VyroMuted) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = VyroElevated,
                    unfocusedContainerColor = VyroElevated,
                    focusedBorderColor = VyroRed,
                    unfocusedBorderColor = VyroBorder,
                    focusedTextColor = VyroText,
                    unfocusedTextColor = VyroText,
                    cursorColor = VyroRed,
                ),
            )
            Spacer(Modifier.height(12.dp))
            VyroPrimaryButton(
                text = "Move to vault",
                onClick = { if (pin.length >= 4) onConfirm(pin) },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text("Cancel", color = VyroMuted)
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/**
 * Quality Selection (design 08) — the format sheet Home, Explore, Watch
 * Later, Browser and Video Details all share. One radio list:
 * 4K / 1080p (Full HD) / 720p (HD) / 480p / 360p / Audio Only, each with its
 * size, then a red "Download Now" button.
 * Trim and CC open their real handlers when provided; otherwise the
 * buttons are hidden (never dead).
 *
 * STAGE E — the quality/size list is DATA, not design: when [videoInfo]
 * is supplied, the rows come from the REAL resolved formats
 * ([VideoInfo.formats]) — only heights that exist are offered, each with
 * its real size from the stream that would actually download, and "size
 * unknown" where yt-dlp reported no size (-1). The audio list likewise
 * comes from the real audio streams (one per container, best bitrate
 * first, real sizes) — so no fake "MP3 320K" row appears. When no
 * resolved info is available yet (all current callers), the sheet falls
 * back to the static VIDEO_QUALITIES / AUDIO_FORMATS lists, whose sizes
 * honestly read "size unknown". Wiring the callers to pass the resolved
 * VideoInfo is a coordinator step (they only hold a VideoItem today).
 * Visuals are unchanged — only which rows exist and what size text they
 * carry.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FormatSheet(
    video: VideoItem,
    onDownload: (format: AudioFormat, quality: VideoQualityOption, audioMode: Boolean) -> Unit,
    onWatchLater: () -> Unit,
    onDismiss: () -> Unit,
    onTrim: (() -> Unit)? = null,
    onCaptions: (() -> Unit)? = null,
    isWatchLaterSaved: Boolean = false,
    /** Resolved formats for this video, when the caller has them. */
    videoInfo: VideoInfo? = null,
) {
    // Real resolved options when available, static fallback otherwise.
    // (No visual change: the same QualityRow/FormatRow render these.)
    val qualities: List<VideoQualityOption> = videoInfo?.let { info ->
        info.availableHeights().mapNotNull { height ->
            info.bestVideoFormatAtHeight(height)?.let { format ->
                VideoQualityOption(
                    label = if (height >= 2160) "4K" else "${height}p",
                    height = height,
                    formatId = height.toString(),
                    sizeEstimate = formatSizeLabel(format.fileSize),
                )
            }
        }.ifEmpty { null }
    } ?: VIDEO_QUALITIES
    val audioFormats: List<AudioFormat> = videoInfo?.let { info ->
        val best = info.bestAudioFormat()
        info.bestAudioPerExt().map { format ->
            val bitrate = if (format.audioBitrate > 0) " ${format.audioBitrate}K" else ""
            AudioFormat(
                // Id shape matches DownloadRepository.resolvePlan's audio
                // parsing ("m4a-…"/"opus-…" pick that container, anything
                // else means best audio, real container kept).
                id = "${format.ext.lowercase()}-${format.audioBitrate}",
                label = "${format.ext.uppercase()}$bitrate",
                note = if (format == best) "BEST" else "",
                sizeEstimate = formatSizeLabel(format.fileSize),
            )
        }.ifEmpty { null }
    } ?: AUDIO_FORMATS
    var selectedAudio by remember { mutableStateOf(audioFormats.firstOrNull { it.note == "BEST" } ?: audioFormats.firstOrNull() ?: AUDIO_FORMATS[2]) }
    var selectedQuality by remember { mutableStateOf(qualities.firstOrNull { it.height == 1080 } ?: qualities.firstOrNull() ?: VIDEO_QUALITIES.first()) }
    var audioOnly by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(
                model = video.thumbnailUrl, contentDescription = video.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(width = 96.dp, height = 56.dp).clip(RoundedCornerShape(10.dp)).background(VyroElevated),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(video.title, style = MaterialTheme.typography.titleSmall, color = VyroText, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    listOf(video.channel, formatDuration(video.durationSec))
                        .filter { it.isNotBlank() }.joinToString(" • "),
                    style = MaterialTheme.typography.bodySmall, color = VyroMuted,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (onTrim != null) {
                AssistChip(
                    onClick = onTrim,
                    label = { Text("Trim") },
                    leadingIcon = { Icon(Icons.Filled.ContentCut, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    colors = AssistChipDefaults.assistChipColors(containerColor = VyroElevated, labelColor = VyroText),
                    border = null,
                )
            }
            if (onCaptions != null) {
                AssistChip(
                    onClick = onCaptions,
                    label = { Text("CC") },
                    leadingIcon = { Icon(Icons.Filled.ClosedCaption, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    colors = AssistChipDefaults.assistChipColors(containerColor = VyroElevated, labelColor = VyroText),
                    border = null,
                )
            }
            AssistChip(
                onClick = onWatchLater,
                label = { Text(if (isWatchLaterSaved) "Saved to Watch Later" else "Watch Later") },
                leadingIcon = {
                    Icon(
                        if (isWatchLaterSaved) Icons.Filled.BookmarkAdded else Icons.Filled.BookmarkAdd,
                        contentDescription = null, modifier = Modifier.size(18.dp),
                    )
                },
                colors = AssistChipDefaults.assistChipColors(containerColor = VyroElevated, labelColor = VyroText),
                border = null,
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "Choose Download Quality",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = VyroText,
        )
        Spacer(Modifier.height(8.dp))
        qualities.forEach { quality ->
            QualityRow(
                label = quality.label,
                note = when (quality.height) {
                    1080 -> "Full HD"
                    720 -> "HD"
                    else -> ""
                },
                sizeEstimate = quality.sizeEstimate,
                selected = !audioOnly && quality == selectedQuality,
                onSelect = { audioOnly = false; selectedQuality = quality },
            )
        }
        QualityRow(
            label = "Audio Only",
            note = "",
            sizeEstimate = selectedAudio.sizeEstimate,
            selected = audioOnly,
            onSelect = { audioOnly = true },
        )
        if (audioOnly) {
            Spacer(Modifier.height(4.dp))
            audioFormats.forEach { format ->
                FormatRow(format = format, selected = format == selectedAudio, onSelect = { selectedAudio = it })
            }
        }
        Spacer(Modifier.height(16.dp))
        VyroPrimaryButton(
            text = "Download Now",
            onClick = { onDownload(selectedAudio, selectedQuality, audioOnly) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text("Cancel", color = VyroMuted)
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun QualityRow(
    label: String,
    note: String,
    sizeEstimate: String,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onSelect() }
            .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (selected) Icons.Filled.RadioButtonChecked else Icons.Filled.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (selected) VyroRed else VyroMuted,
        )
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, color = VyroText)
        if (note.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            Text("($note)", style = MaterialTheme.typography.bodyMedium, color = VyroMuted)
        }
        Spacer(Modifier.weight(1f))
        Text(sizeEstimate, style = MaterialTheme.typography.bodySmall, color = VyroMuted)
    }
}
