package com.supaspeed.pro.ui.home

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.supaspeed.pro.R
import com.supaspeed.pro.ui.components.AudioFormat
import com.supaspeed.pro.ui.components.EmptyState
import com.supaspeed.pro.ui.components.ErrorState
import com.supaspeed.pro.ui.components.LoadingState
import com.supaspeed.pro.ui.components.SectionHeader
import com.supaspeed.pro.ui.components.SupaspeedSearchBar
import com.supaspeed.pro.ui.components.VideoCard
import com.supaspeed.pro.ui.components.VideoItem
import com.supaspeed.pro.ui.components.VideoQualityOption
import com.supaspeed.pro.ui.components.formatDuration
import com.supaspeed.pro.ui.downloads.FormatSheet
import com.supaspeed.pro.ui.theme.VyroBackground
import com.supaspeed.pro.ui.theme.VyroBorder
import com.supaspeed.pro.ui.theme.VyroElevated
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroSurface
import com.supaspeed.pro.ui.theme.VyroText
import com.supaspeed.pro.ui.theme.VyroWarning

/**
 * Home (design 05): VYRO logo top-left, premium + bell top-right, search
 * bar (taps to Explore), hero card with Download button, Trending Now
 * grid. The grid auto-loads YouTube's real Trending feed on launch —
 * it never sits empty by design. Every video shown comes from a real
 * yt-dlp call — no demo video is ever seeded.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    onOpenPlayer: (VideoItem) -> Unit,
    onOpenDetails: (VideoItem) -> Unit = {},
    onOpenExplore: () -> Unit = {},
    onOpenNotifications: () -> Unit = {},
    onOpenProfile: () -> Unit = {},
    onDownloadRequested: (VideoItem) -> Unit = {},
    onDownloadEnqueue: (VideoItem, AudioFormat, VideoQualityOption, Boolean) -> Unit =
        { video, _, _, _ -> onDownloadRequested(video) },
    // Real download progress, video id -> 0f..1f, from the Room task flow
    // in MainActivity. A video in this map is downloading right now: its
    // grid card shows an animated spinner + a long red progress line.
    downloadingProgress: Map<String, Float> = emptyMap(),
    viewModel: HomeViewModel = viewModel(),
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    var selectedVideo by remember { mutableStateOf<VideoItem?>(null) }
    var selectedChip by remember { mutableStateOf("For you") }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    // Detect a video link on the clipboard once when the screen appears,
    // and auto-load the Trending feed so the grid is never empty.
    LaunchedEffect(Unit) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val text = clipboard?.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        if (HomeViewModel.looksLikeUrl(text)) viewModel.onClipboardLinkDetected(text)
        if (!state.hasSearched) viewModel.loadTrending()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(VyroBackground)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        // Top bar: logo left, premium + bell right.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(
                painter = painterResource(R.drawable.vyro_logo),
                contentDescription = "VYRO",
                // Logo is a WIDE banner (120dp x 36dp, aspect 10:3). A square
                // Modifier.size() squashes it — keep the aspect with width+height.
                modifier = Modifier.width(96.dp).height(29.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "VYRO",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Black,
                color = VyroText,
            )
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onOpenProfile, modifier = Modifier.size(48.dp)) {
                Icon(
                    Icons.Filled.WorkspacePremium,
                    contentDescription = "Profile",
                    tint = VyroWarning,
                    modifier = Modifier.size(26.dp),
                )
            }
            IconButton(onClick = onOpenNotifications, modifier = Modifier.size(48.dp)) {
                Icon(
                    painterResource(R.drawable.ic_vyro_bell),
                    contentDescription = "Notifications",
                    tint = VyroText,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))

        // Search bar — taps through to Explore.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .background(VyroSurface)
                .clickable { onOpenExplore() }
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Search, contentDescription = null, tint = VyroMuted)
                Spacer(Modifier.width(12.dp))
                Text(
                    "Search videos or paste a URL…",
                    style = MaterialTheme.typography.bodyLarge,
                    color = VyroMuted,
                )
            }
        }

        state.clipboardLink?.let { link ->
            Spacer(Modifier.height(8.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = VyroSurface),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().clickable {
                    viewModel.dismissClipboardLink()
                    viewModel.onQueryChange(link)
                    viewModel.search(link)
                },
            ) {
                // The old text promised "tap to download" but the tap only
                // resolved the link — the label now says what the tap does
                // (open the video), and the X dismisses the banner.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Link found on clipboard — tap to open",
                        modifier = Modifier.weight(1f).padding(12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = VyroRed,
                    )
                    IconButton(
                        onClick = { viewModel.dismissClipboardLink() },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Dismiss", tint = VyroMuted)
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("For you", "Shorts", "YT Music", "Podcasts").forEach { chip ->
                val selected = chip == selectedChip
                AssistChip(
                    onClick = {
                        selectedChip = chip
                        if (chip != "For you" && state.query.isBlank()) viewModel.search(chip)
                    },
                    label = { Text(chip) },
                    colors = AssistChipDefaults.assistChipColors(
                        containerColor = if (selected) VyroRed else VyroSurface,
                        labelColor = if (selected) Color.White else VyroText,
                    ),
                    border = null,
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        when {
            state.isLoading -> LoadingState(if (state.isTrendingFeed) "Loading trending…" else "Searching…")
            state.error != null -> {
                ErrorState("Couldn't load videos", state.error ?: "", onRetry = { viewModel.retry() })
                Spacer(Modifier.height(8.dp))
                SectionHeader("Trending searches")
                Spacer(Modifier.height(8.dp))
                TrendingSearchChips(viewModel)
            }
            !state.hasSearched -> {
                SectionHeader("Trending searches")
                Spacer(Modifier.height(8.dp))
                TrendingSearchChips(viewModel)
                Spacer(Modifier.height(16.dp))
                EmptyState(
                    "Search anything",
                    "Search YouTube, or paste a video link to download it. No videos are shown until you search.",
                )
            }
            state.videos.isEmpty() -> EmptyState("No results", "Try a different search or check the link and try again.")
            else -> {
                val hero = state.videos.first()
                val rest = state.videos.drop(1)
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    // Hero card: top result, big thumbnail + Download button.
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = VyroSurface),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth().clickable { onOpenDetails(hero) },
                        ) {
                            Box {
                                AsyncImage(
                                    model = hero.thumbnailUrl,
                                    contentDescription = hero.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(200.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(VyroElevated),
                                )
                                // Bottom scrim: the title sits over the
                                // photo, so without it white text on a
                                // bright thumbnail is unreadable.
                                Box(
                                    modifier = Modifier
                                        .matchParentSize()
                                        .background(
                                            Brush.verticalGradient(
                                                colors = listOf(
                                                    Color.Transparent,
                                                    Color.Black.copy(alpha = 0.8f),
                                                ),
                                            ),
                                        ),
                                )
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(12.dp),
                                ) {
                                    Text(
                                        hero.title,
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        listOf(hero.channel, hero.views, formatDuration(hero.durationSec))
                                            .filter { it.isNotBlank() }.joinToString(" • "),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color.White.copy(alpha = 0.85f),
                                    )
                                }
                                val heroProgress = downloadingProgress[hero.id]
                                IconButton(
                                    onClick = { selectedVideo = hero },
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(12.dp)
                                        .size(48.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .background(VyroRed, CircleShape)
                                            .border(1.5.dp, Color.White.copy(alpha = 0.6f), CircleShape),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (heroProgress != null) {
                                            CircularProgressIndicator(
                                                color = Color.White,
                                                strokeWidth = 2.dp,
                                                modifier = Modifier.size(22.dp),
                                            )
                                        } else {
                                            Icon(Icons.Filled.Download, contentDescription = "Download", tint = Color.White)
                                        }
                                    }
                                }
                                // Long red progress line while this video downloads.
                                if (heroProgress != null) {
                                    LinearProgressIndicator(
                                        progress = { heroProgress.coerceIn(0f, 1f) },
                                        color = VyroRed,
                                        trackColor = Color.White.copy(alpha = 0.35f),
                                        modifier = Modifier
                                            .align(Alignment.BottomCenter)
                                            .fillMaxWidth()
                                            .height(4.dp),
                                    )
                                }
                            }
                        }
                    }
                    item {
                        Spacer(Modifier.height(4.dp))
                        SectionHeader("Trending Now")
                    }
                    if (rest.isEmpty()) {
                        item {
                            VideoCard(
                                video = hero,
                                onClick = onOpenDetails,
                                onDownloadClick = { selectedVideo = it },
                            )
                        }
                    } else {
                        item {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(2),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    // Card height: 144dp thumbnail + ~88dp title/meta.
                                    .height(((rest.size + 1) / 2 * 232).dp),
                                userScrollEnabled = false,
                            ) {
                                items(rest, key = { it.id }) { video ->
                                    TrendingGridCard(
                                        video = video,
                                        onClick = { onOpenDetails(video) },
                                        onDownloadClick = { selectedVideo = video },
                                        downloadProgress = downloadingProgress[video.id],
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    selectedVideo?.let { video ->
        ModalBottomSheet(
            onDismissRequest = { selectedVideo = null },
            sheetState = sheetState,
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
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrendingSearchChips(viewModel: HomeViewModel) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        viewModel.trendingSearches.forEach { term ->
            AssistChip(
                onClick = { viewModel.search(term) },
                label = { Text(term) },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = VyroSurface,
                    labelColor = VyroText,
                ),
                border = null,
            )
        }
    }
}

@Composable
private fun TrendingGridCard(
    video: VideoItem,
    onClick: () -> Unit,
    onDownloadClick: () -> Unit,
    // Non-null while this video downloads: animated spinner in the
    // download icon + a long red progress line under the thumbnail.
    downloadProgress: Float? = null,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = VyroSurface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().clickable { onClick() },
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(144.dp)
                    .background(VyroElevated),
            ) {
                AsyncImage(
                    model = video.thumbnailUrl,
                    contentDescription = video.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
                val duration = formatDuration(video.durationSec)
                if (duration.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                            .background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(duration, color = Color.White, style = MaterialTheme.typography.labelSmall)
                    }
                }
                IconButton(
                    onClick = onDownloadClick,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp)
                        .size(40.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .background(VyroRed, CircleShape)
                            .border(1.5.dp, Color.White.copy(alpha = 0.6f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (downloadProgress != null) {
                            CircularProgressIndicator(
                                color = Color.White,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp),
                            )
                        } else {
                            Icon(Icons.Filled.Download, contentDescription = "Download", tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                    }
                }
                // Long red line moving forward while downloading.
                if (downloadProgress != null) {
                    LinearProgressIndicator(
                        progress = { downloadProgress.coerceIn(0f, 1f) },
                        color = VyroRed,
                        trackColor = Color.White.copy(alpha = 0.35f),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(4.dp),
                    )
                }
            }
            Column(Modifier.padding(10.dp)) {
                Text(
                    video.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = VyroText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    listOf(video.channel, video.views).filter { it.isNotBlank() }.joinToString(" • "),
                    style = MaterialTheme.typography.bodySmall,
                    color = VyroMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
