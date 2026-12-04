package com.supaspeed.pro.ui.explore

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.item
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.supaspeed.pro.ui.browser.SUPPORTED_SITES
import com.supaspeed.pro.ui.components.AudioFormat
import com.supaspeed.pro.ui.components.EmptyState
import com.supaspeed.pro.ui.components.LoadingState
import com.supaspeed.pro.ui.components.SectionHeader
import com.supaspeed.pro.ui.components.SupaspeedSearchBar
import com.supaspeed.pro.ui.components.VideoCard
import com.supaspeed.pro.ui.components.VideoItem
import com.supaspeed.pro.ui.components.VideoQualityOption
import com.supaspeed.pro.ui.downloads.FormatSheet
import com.supaspeed.pro.ui.home.HomeViewModel
import com.supaspeed.pro.ui.theme.VyroBackground
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroSurface
import com.supaspeed.pro.ui.theme.VyroText

/**
 * Explore (design 06): search field, category chips, trending searches,
 * results list with thumbnails / title / channel / views / duration /
 * download button, plus the supported-sites grid. Tapping a site opens
 * it in the existing in-app browser route. All results are real yt-dlp
 * searches — nothing is seeded.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ExploreScreen(
    onOpenSite: (url: String) -> Unit,
    onOpenPlayer: (VideoItem) -> Unit,
    onOpenDetails: (VideoItem) -> Unit = {},
    onDownloadEnqueue: (VideoItem, AudioFormat, VideoQualityOption, Boolean) -> Unit,
    viewModel: HomeViewModel = viewModel(),
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    var selectedVideo by remember { mutableStateOf<VideoItem?>(null) }
    var selectedCategory by remember { mutableStateOf("All") }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(VyroBackground)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            "Explore",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = VyroText,
        )
        Spacer(Modifier.height(12.dp))
        SupaspeedSearchBar(
            query = state.query,
            onQueryChange = viewModel::onQueryChange,
            onSearch = { viewModel.search(it) },
            onPasteClick = {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                    as? android.content.ClipboardManager
                val text = clipboard?.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                if (text.isNotBlank()) {
                    viewModel.onQueryChange(text)
                    viewModel.search(text)
                }
            },
        )
        Spacer(Modifier.height(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("All", "Music", "Videos", "Shorts", "Podcasts").forEach { chip ->
                val selected = chip == selectedCategory
                AssistChip(
                    onClick = {
                        selectedCategory = chip
                        if (chip != "All" && state.query.isBlank()) viewModel.search(chip)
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
            state.isLoading -> LoadingState("Searching…")
            state.error != null -> EmptyState("Search failed", state.error ?: "")
            state.hasSearched && state.videos.isEmpty() ->
                EmptyState("No results", "Try a different search or check the link and try again.")
            state.hasSearched -> {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(state.videos, key = { it.id }) { video ->
                        VideoCard(
                            video = video,
                            onClick = onOpenDetails,
                            onDownloadClick = { selectedVideo = it },
                        )
                    }
                }
            }
            else -> {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    item {
                        SectionHeader("Trending searches")
                        Spacer(Modifier.height(8.dp))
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
                    item {
                        Spacer(Modifier.height(8.dp))
                        SectionHeader("Browse sites")
                        Spacer(Modifier.height(12.dp))
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(4),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height((((SUPPORTED_SITES.size + 3) / 4) * 92).dp),
                            userScrollEnabled = false,
                        ) {
                            items(SUPPORTED_SITES) { site ->
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.clickable { onOpenSite(site.url) },
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(56.dp)
                                            .background(VyroSurface, CircleShape),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            site.name.take(1),
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = VyroRed,
                                        )
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        site.name,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = VyroText,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Sign in on a site to download its videos with your session.",
                            style = MaterialTheme.typography.bodySmall,
                            color = VyroMuted,
                        )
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
