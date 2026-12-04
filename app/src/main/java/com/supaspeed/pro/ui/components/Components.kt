package com.supaspeed.pro.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.supaspeed.pro.ui.theme.VyroBackground
import com.supaspeed.pro.ui.theme.VyroBorder
import com.supaspeed.pro.ui.theme.VyroElevated
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroSurface
import com.supaspeed.pro.ui.theme.VyroText

/**
 * Shared VYRO components — dark Netflix-style theme.
 *
 * Colours come from the foundation theme (ui.theme.Vyro*). The old
 * Supaspeed* aliases are kept only so BrowserScreen (owned by another
 * workstream, left untouched) still compiles.
 */
val SupaspeedPink: Color = VyroRed
val SupaspeedPurple: Color = Color(0xFF873BFA)
val SupaspeedBackground: Color = VyroBackground

/** One video result / feed item. All fields come from a real search or a real
 *  downloaded file's metadata — never seeded demo data. */
data class VideoItem(
    val id: String,
    val title: String,
    val channel: String,
    val views: String,
    val age: String,
    val durationSec: Long,
    val thumbnailUrl: String,
    val videoUrl: String,
    val site: String = "YouTube",
)

data class AudioFormat(
    val id: String,
    val label: String,
    val note: String,
    val sizeEstimate: String,
)

data class VideoQualityOption(
    val label: String,
    val height: Int,
    val formatId: String,
    val sizeEstimate: String,
)

/** Audio formats offered by the quality sheet. The engine merges the best
 *  audio stream with video-only streams, so these are always real choices. */
val AUDIO_FORMATS: List<AudioFormat> = listOf(
    AudioFormat("m4a-48", "M4A 48K", "LITE", "~2 MB"),
    AudioFormat("opus-50", "Opus 50K", "", "~2 MB"),
    AudioFormat("m4a-128", "M4A 128K", "FAST", "~4 MB"),
    AudioFormat("mp3-320", "MP3 320K", "BEST", "~9 MB"),
)

/** Video qualities offered by the quality sheet (design screen 08).
 *  4K/1080p/720p/480p/360p — every one is delivered WITH audio by the engine
 *  (video-only stream + audio stream merged), so no quality on this list
 *  can produce a silent file. */
val VIDEO_QUALITIES: List<VideoQualityOption> = listOf(
    VideoQualityOption("4K", 2160, "2160", "~280 MB"),
    VideoQualityOption("1080p", 1080, "1080", "~120 MB"),
    VideoQualityOption("720p", 720, "720", "~60 MB"),
    VideoQualityOption("480p", 480, "480", "~35 MB"),
    VideoQualityOption("360p", 360, "360", "~25 MB"),
)

fun formatDuration(seconds: Long): String {
    if (seconds <= 0) return ""
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

@Composable
fun VideoCard(
    video: VideoItem,
    onClick: (VideoItem) -> Unit,
    onDownloadClick: (VideoItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onClick(video) },
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = VyroSurface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(width = 132.dp, height = 78.dp)
                    .clip(RoundedCornerShape(12.dp))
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
                            .padding(4.dp)
                            .background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(duration, color = Color.White, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = video.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = VyroText,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = listOf(video.channel, video.views, video.age)
                        .filter { it.isNotBlank() }.joinToString(" • "),
                    style = MaterialTheme.typography.bodySmall,
                    color = VyroMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = { onDownloadClick(video) }, modifier = Modifier.size(48.dp)) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(VyroRed, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Download, contentDescription = "Download", tint = Color.White)
                }
            }
        }
    }
}

/** Solid red VYRO button (kept for existing call sites; new code should
 *  prefer the foundation VyroPrimaryButton). */
@Composable
fun PremiumButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    androidx.compose.material3.Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp),
        shape = RoundedCornerShape(26.dp),
        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
            containerColor = VyroRed,
            contentColor = Color.White,
            disabledContainerColor = VyroElevated,
            disabledContentColor = VyroMuted,
        ),
    ) {
        Text(text, style = MaterialTheme.typography.titleMedium, color = Color.White)
    }
}

@Composable
fun SupaspeedSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onSearch: (String) -> Unit,
    onPasteClick: () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Search or paste a video link",
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier.fillMaxWidth(),
        placeholder = { Text(placeholder, color = VyroMuted) },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "Search", tint = VyroMuted) },
        trailingIcon = {
            IconButton(onClick = onPasteClick) {
                Icon(Icons.Filled.ContentPaste, contentDescription = "Paste link", tint = VyroRed)
            }
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch(query) }),
        shape = RoundedCornerShape(28.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = VyroSurface,
            unfocusedContainerColor = VyroSurface,
            focusedBorderColor = VyroRed,
            unfocusedBorderColor = VyroBorder,
            focusedTextColor = VyroText,
            unfocusedTextColor = VyroText,
            cursorColor = VyroRed,
        ),
    )
}

@Composable
fun SectionHeader(title: String, onSeeAll: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = VyroText)
        if (onSeeAll != null) {
            Text(
                "See all",
                style = MaterialTheme.typography.bodyMedium,
                color = VyroRed,
                modifier = Modifier.clickable { onSeeAll() },
            )
        }
    }
}

@Composable
fun EmptyState(title: String, message: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = VyroText, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = VyroMuted,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Error state with a Retry button. The message must already be a short
 * friendly line (see YtDlpBridge.friendlyError) — a raw traceback is
 * never shown to the user anywhere in the app.
 */
@Composable
fun ErrorState(title: String, message: String, onRetry: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = VyroText, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = VyroMuted,
            textAlign = TextAlign.Center,
        )
        if (onRetry != null) {
            Spacer(Modifier.height(16.dp))
            VyroPrimaryButton(text = "Retry", onClick = onRetry, modifier = Modifier.fillMaxWidth(0.6f))
        }
    }
}

@Composable
fun LoadingState(message: String = "Loading…", modifier: Modifier = Modifier) {
    // Premium loading, used everywhere (Home / Explore / Details):
    // a gently pulsing VYRO logo above the red spinner. Short and
    // consistent — the same animation on every screen.
    val logoAlpha by rememberInfiniteTransition(label = "loadingLogo").animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "logoAlpha",
    )
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(
            painter = painterResource(com.supaspeed.pro.R.drawable.vyro_mark),
            contentDescription = "VYRO",
            modifier = Modifier.size(64.dp).alpha(logoAlpha),
        )
        Spacer(Modifier.height(16.dp))
        CircularProgressIndicator(color = VyroRed)
        Spacer(Modifier.height(12.dp))
        Text(message, style = MaterialTheme.typography.bodyMedium, color = VyroMuted)
    }
}

/**
 * Shimmer-style skeleton of the Home grid (ROUND 9): the old loading
 * state was only a centred logo + spinner, so the grid looked dead
 * while trending loaded ("গ্রিডের লোডিং এনিমেশন নেই"). This mirrors
 * the real grid — one 200dp hero placeholder + 2-column cards with a
 * 144dp thumbnail and two text lines — all gently pulsing, so the
 * user sees the grid taking shape while it loads.
 */
@Composable
fun VideoGridSkeleton() {
    val pulse by rememberInfiniteTransition(label = "gridSkeleton").animateFloat(
        initialValue = 0.35f,
        targetValue = 0.9f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 800),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "skeletonPulse",
    )
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(200.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(VyroElevated)
                .alpha(pulse),
        )
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth().height((3 * 232).dp),
            userScrollEnabled = false,
        ) {
            items(6) {
                Column {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(144.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(VyroElevated)
                            .alpha(pulse),
                    )
                    Spacer(Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.9f)
                            .height(14.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(VyroElevated)
                            .alpha(pulse),
                    )
                    Spacer(Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.6f)
                            .height(12.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(VyroElevated)
                            .alpha(pulse),
                    )
                }
            }
        }
    }
}

@Composable
fun FormatRow(
    format: AudioFormat,
    selected: Boolean,
    onSelect: (AudioFormat) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onSelect(format) }
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (selected) Icons.Filled.RadioButtonChecked else Icons.Filled.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (selected) VyroRed else VyroMuted,
        )
        Spacer(Modifier.width(12.dp))
        Text(format.label, style = MaterialTheme.typography.bodyLarge, color = VyroText, modifier = Modifier.weight(1f))
        if (format.note.isNotEmpty()) {
            Text(
                format.note,
                style = MaterialTheme.typography.labelSmall,
                color = VyroRed,
                modifier = Modifier
                    .background(VyroRed.copy(alpha = 0.15f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(format.sizeEstimate, style = MaterialTheme.typography.bodySmall, color = VyroMuted)
    }
}

/**
 * Single-choice option picker as a dark bottom sheet (NOT a system
 * AlertDialog). Used by Settings / Download settings / Player settings for
 * theme, quality, format, task counts, language and playback speed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VyroPickerSheet(
    title: String,
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = VyroSurface,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = VyroText)
            Spacer(Modifier.height(12.dp))
            options.forEach { option ->
                val isSelected = option == selected
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelect(option) }
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        option,
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (isSelected) VyroRed else VyroText,
                        modifier = Modifier.weight(1f),
                    )
                    if (isSelected) {
                        Icon(Icons.Filled.Check, contentDescription = null, tint = VyroRed)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
