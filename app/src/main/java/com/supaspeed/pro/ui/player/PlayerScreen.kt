package com.supaspeed.pro.ui.player

import android.app.Activity
import android.content.pm.ActivityInfo
import android.app.PictureInPictureParams
import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Rational
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrightnessMedium
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Loop
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PictureInPicture
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.PlayerView
import com.supaspeed.pro.R
import com.supaspeed.pro.player.PlayerManager
import com.supaspeed.pro.ui.components.formatDuration
import com.supaspeed.pro.ui.theme.VyroBackground
import com.supaspeed.pro.ui.theme.VyroError
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroSurface
import com.supaspeed.pro.ui.theme.VyroText
import kotlinx.coroutines.delay

/**
 * Netflix-style in-app player for VYRO — black full-screen surface, the
 * video filling the screen, title top-left with like/dislike + cast + close
 * up top, a vertical brightness slider on the left edge, a big centre
 * play/pause with -10s/+10s on either side, a red scrub bar with a live
 * frame preview while scrubbing, and the labelled bottom row:
 * Speed, Lock, Episodes, Audio & Subtitles, Next Episode.
 *
 * Never an external player. The timeline is freely scrubbable forward or
 * backward; resume position is restored by [PlayerManager] per video id.
 * Like/dislike is local UI state only — there is no backend for it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    videoId: String,
    videoUri: Uri,
    title: String,
    onClose: () -> Unit,
    // Separate audio stream for DASH videos (ROUND 9): without it the
    // picture plays silent. Null for local files (already merged).
    audioUri: Uri? = null,
) {
    val context = LocalContext.current
    val manager = remember { PlayerManager(context.applicationContext) }
    val state by manager.state.collectAsState()
    var controlsVisible by remember { mutableStateOf(true) }
    var scrubPositionMs by remember { mutableStateOf<Long?>(null) }
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var gestureOverlay by remember { mutableStateOf<String?>(null) }
    var doubleTapFlash by remember { mutableStateOf<String?>(null) }
    var speedMenu by remember { mutableStateOf(false) }
    var sleepMenu by remember { mutableStateOf(false) }
    var audioPanel by remember { mutableStateOf(false) }
    var episodesPanel by remember { mutableStateOf(false) }
    var fitMode by remember { mutableStateOf(true) } // true = Fit, false = Fill
    var locked by remember { mutableStateOf(false) }
    var isFullscreen by remember { mutableStateOf(false) }
    var showUnlock by remember { mutableStateOf(false) }
    var liked by remember { mutableStateOf<Boolean?>(null) } // true = like, false = dislike
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    // Screen brightness, kept in sync with the window attribute so the
    // left-edge slider and the left-half swipe gesture agree.
    var brightness by remember {
        mutableFloatStateOf(
            (context as? Activity)?.window?.attributes?.screenBrightness
                ?.takeIf { it >= 0f } ?: 0.5f,
        )
    }
    fun applyBrightness(value: Float) {
        val next = value.coerceIn(0.05f, 1f)
        brightness = next
        val activity = context as? Activity
        activity?.window?.let { window ->
            val attrs = window.attributes
            attrs.screenBrightness = next
            window.attributes = attrs
        }
    }

    DisposableEffect(videoId) {
        manager.setMediaItem(videoId, videoUri, title, audioUri = audioUri)
        onDispose {
            manager.release()
            previewBitmap?.recycle()
            // Leaving the player always returns the app to portrait,
            // so the rest of the app never stays sideways.
            (context as? Activity)?.let { activity ->
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        }
    }

    // Auto-hide controls after 3s of playback.
    LaunchedEffect(state.isPlaying, controlsVisible) {
        if (controlsVisible && state.isPlaying && !locked) {
            delay(3_000)
            controlsVisible = false
        }
    }
    // Clear the double-tap flash.
    LaunchedEffect(doubleTapFlash) {
        if (doubleTapFlash != null) {
            delay(900)
            doubleTapFlash = null
        }
    }
    // Clear transient overlays (gesture feedback, "no next episode", ...).
    LaunchedEffect(gestureOverlay) {
        if (gestureOverlay != null) {
            delay(1_200)
            gestureOverlay = null
        }
    }
    // Hide the unlock affordance again shortly after it appears.
    LaunchedEffect(showUnlock) {
        if (showUnlock) {
            delay(2_500)
            showUnlock = false
        }
    }
    // Live frame preview while scrubbing (local files only).
    LaunchedEffect(scrubPositionMs) {
        val pos = scrubPositionMs ?: return@LaunchedEffect
        if (videoUri.scheme == "file" || videoUri.scheme == "content") {
            delay(250)
            previewBitmap = runCatching {
                val retriever = MediaMetadataRetriever()
                retriever.setDataSource(context, videoUri)
                val frame = retriever.getFrameAtTime(pos * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                retriever.release()
                frame
            }.getOrNull()
        }
    }

    val duration = state.durationMs.coerceAtLeast(1L)
    val shownPosition = scrubPositionMs ?: state.positionMs
    val scrubFraction = (shownPosition.toFloat() / duration).coerceIn(0f, 1f)
    val bufferedFraction = if (duration > 0) {
        (manager.exoPlayer.bufferedPosition.toFloat() / duration).coerceIn(0f, 1f)
    } else {
        0f
    }

    Box(
        modifier = Modifier.fillMaxSize().background(VyroBackground)
            .pointerInput(locked) {
                if (locked) {
                    // Locked: a tap only reveals the unlock button.
                    detectTapGestures(onTap = { showUnlock = !showUnlock })
                } else {
                    detectTapGestures(
                        onTap = {
                            controlsVisible = !controlsVisible
                            if (controlsVisible) {
                                audioPanel = false
                                episodesPanel = false
                            }
                        },
                        onDoubleTap = { offset ->
                            if (offset.x < size.width / 2) {
                                manager.seekBack10s()
                                doubleTapFlash = "-10s"
                            } else {
                                manager.seekForward10s()
                                doubleTapFlash = "+10s"
                            }
                        },
                    )
                }
            }
            .pointerInput(locked) {
                if (!locked) {
                    detectDragGestures(
                        onDragEnd = { gestureOverlay = null },
                        onDrag = { change, dragAmount ->
                            val isLeftHalf = change.position.x < size.width / 2
                            if (isLeftHalf) {
                                val next = brightness - dragAmount.y / 800f
                                applyBrightness(next)
                                gestureOverlay = "Brightness ${(brightness * 100).toInt()}%"
                            } else {
                                val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                                val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                                val next = (current - dragAmount.y / 800f * max).toInt().coerceIn(0, max)
                                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
                                gestureOverlay = "Volume ${(next * 100 / max)}%"
                            }
                        },
                    )
                }
            },
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = manager.exoPlayer
                    useController = false
                    setResizeMode(androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT)
                }
            },
            update = { view ->
                view.setResizeMode(
                    if (fitMode) androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                    else androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL,
                )
            },
            modifier = Modifier.fillMaxSize(),
        )

        // Buffering spinner.
        if (state.isBuffering) {
            CircularProgressIndicator(
                color = VyroRed,
                modifier = Modifier.align(Alignment.Center).size(48.dp),
            )
        }

        doubleTapFlash?.let { flash ->
            Box(
                modifier = Modifier.align(Alignment.Center)
                    .background(Color.Black.copy(alpha = 0.6f), CircleShape)
                    .padding(20.dp),
            ) {
                Text(flash, color = VyroText, style = MaterialTheme.typography.titleLarge)
            }
        }
        gestureOverlay?.let { text ->
            Box(
                modifier = Modifier.align(Alignment.Center)
                    .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text(text, color = VyroText)
            }
        }

        // ---- Lock mode: only the unlock affordance, nothing else.
        if (locked) {
            if (showUnlock) {
                IconButton(
                    onClick = { locked = false; showUnlock = false; controlsVisible = true },
                    modifier = Modifier.align(Alignment.Center)
                        .size(72.dp)
                        .background(Color.Black.copy(alpha = 0.6f), CircleShape),
                ) {
                    Icon(
                        Icons.Filled.LockOpen,
                        contentDescription = "Unlock player",
                        tint = VyroText,
                        modifier = Modifier.size(36.dp),
                    )
                }
            } else {
                Icon(
                    Icons.Filled.Lock,
                    contentDescription = "Player locked — tap to unlock",
                    tint = VyroText.copy(alpha = 0.7f),
                    modifier = Modifier.align(Alignment.Center).size(28.dp),
                )
            }
        }

        if (controlsVisible && !locked) {
            // ---- Top bar: title top-left, like/dislike + cast + close right.
            Column(
                modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.75f), Color.Transparent),
                        ),
                    )
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f).padding(start = 8.dp, end = 12.dp)) {
                        Text(
                            title,
                            color = VyroText,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                        )
                        Text(
                            "${state.currentQualityLabel} • ${state.playbackSpeed}x",
                            color = VyroText.copy(alpha = 0.75f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                        )
                    }
                    // Like / dislike — local UI state only, mutually exclusive.
                    IconButton(
                        onClick = { liked = if (liked == false) null else false },
                        modifier = Modifier.size(44.dp)
                            .background(Color.White.copy(alpha = 0.18f), CircleShape),
                    ) {
                        Icon(
                            Icons.Filled.ThumbDown,
                            contentDescription = "Dislike",
                            tint = if (liked == false) VyroRed else VyroText,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    IconButton(
                        onClick = { liked = if (liked == true) null else true },
                        modifier = Modifier.size(44.dp)
                            .background(Color.White.copy(alpha = 0.18f), CircleShape),
                    ) {
                        Icon(
                            Icons.Filled.ThumbUp,
                            contentDescription = "Like",
                            tint = if (liked == true) VyroRed else VyroText,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    IconButton(
                        onClick = { gestureOverlay = "Casting isn't available yet" },
                        modifier = Modifier.size(44.dp)
                            .background(Color.White.copy(alpha = 0.18f), CircleShape),
                    ) {
                        Icon(
                            Icons.Filled.Cast,
                            contentDescription = "Cast",
                            tint = VyroText,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.size(44.dp)
                            .background(Color.White.copy(alpha = 0.18f), CircleShape),
                    ) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "Close player",
                            tint = VyroText,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }

            // ---- Left edge: vertical brightness slider.
            Column(
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    Icons.Filled.BrightnessMedium,
                    contentDescription = "Brightness",
                    tint = VyroText.copy(alpha = 0.85f),
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.height(6.dp))
                Box(
                    modifier = Modifier.size(width = 28.dp, height = 150.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Slider(
                        value = brightness,
                        onValueChange = { applyBrightness(it) },
                        modifier = Modifier.width(150.dp).rotate(-90f),
                        colors = SliderDefaults.colors(
                            thumbColor = VyroText,
                            activeTrackColor = VyroText,
                            inactiveTrackColor = VyroText.copy(alpha = 0.35f),
                        ),
                    )
                }
            }

            // ---- Centre: -10s, big play/pause, +10s.
            Row(
                modifier = Modifier.align(Alignment.Center),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { manager.seekBack10s() },
                    modifier = Modifier.size(64.dp)
                        .background(Color.Black.copy(alpha = 0.35f), CircleShape),
                ) {
                    Icon(
                        Icons.Filled.Replay10,
                        contentDescription = "Back 10 seconds",
                        tint = VyroText,
                        modifier = Modifier.size(40.dp),
                    )
                }
                Spacer(Modifier.width(32.dp))
                IconButton(
                    onClick = { manager.togglePlayPause() },
                    modifier = Modifier.size(88.dp)
                        .background(Color.Black.copy(alpha = 0.45f), CircleShape),
                ) {
                    Icon(
                        painter = painterResource(
                            if (state.isPlaying) R.drawable.ic_vyro_pause
                            else R.drawable.ic_vyro_play,
                        ),
                        contentDescription = if (state.isPlaying) "Pause" else "Play",
                        tint = VyroText,
                        modifier = Modifier.size(52.dp),
                    )
                }
                Spacer(Modifier.width(32.dp))
                IconButton(
                    onClick = { manager.seekForward10s() },
                    modifier = Modifier.size(64.dp)
                        .background(Color.Black.copy(alpha = 0.35f), CircleShape),
                ) {
                    Icon(
                        Icons.Filled.Forward10,
                        contentDescription = "Forward 10 seconds",
                        tint = VyroText,
                        modifier = Modifier.size(40.dp),
                    )
                }
            }

            // ---- Bottom controls over a gradient scrim.
            BoxWithConstraints(
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f)),
                        ),
                    ),
            ) {
                val density = LocalDensity.current
                val previewWidthPx = with(density) { 160.dp.toPx() }
                val previewOffsetPx = (scrubFraction * constraints.maxWidth.toFloat() - previewWidthPx / 2f)
                    .coerceIn(0f, (constraints.maxWidth.toFloat() - previewWidthPx).coerceAtLeast(0f))

                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    // Episodes panel — the current video is the only episode
                    // known here; no fake episode list.
                    if (episodesPanel) {
                        Column(
                            modifier = Modifier.fillMaxWidth()
                                .background(VyroSurface, RoundedCornerShape(12.dp))
                                .padding(12.dp),
                        ) {
                            Text("Episodes", color = VyroText, style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.height(8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Filled.PlayArrow,
                                    contentDescription = null,
                                    tint = VyroRed,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    title,
                                    color = VyroText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    "Now playing",
                                    color = VyroRed,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "More episodes will appear here when available.",
                                color = VyroMuted,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                    }

                    // Audio & Subtitles panel — audio track, captions toggle, quality.
                    if (audioPanel) {
                        Column(
                            modifier = Modifier.fillMaxWidth()
                                .background(VyroSurface, RoundedCornerShape(12.dp))
                                .padding(12.dp),
                        ) {
                            Text("Audio & Subtitles", color = VyroText, style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Audio", color = VyroText, style = MaterialTheme.typography.bodyMedium)
                                Text("Default", color = VyroMuted, style = MaterialTheme.typography.bodyMedium)
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable {
                                    manager.toggleSubtitles(!state.subtitlesEnabled)
                                },
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Subtitles", color = VyroText, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    if (state.subtitlesEnabled) "English (CC)" else "Off",
                                    color = if (state.subtitlesEnabled) VyroRed else VyroMuted,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            Text("Quality", color = VyroText, style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("Auto" to 0, "144p" to 144, "360p" to 360, "720p" to 720, "1080p" to 1080, "4K" to 2160)
                                    .forEach { (label, height) ->
                                        val selected = state.currentQualityLabel == label
                                        Box(
                                            modifier = Modifier
                                                .background(
                                                    if (selected) VyroRed else Color.White.copy(alpha = 0.12f),
                                                    RoundedCornerShape(8.dp),
                                                )
                                                .clickable { manager.setQuality(height, label) }
                                                .padding(horizontal = 10.dp, vertical = 6.dp),
                                        ) {
                                            Text(label, color = VyroText, style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }

                    // Scrub preview thumbnail + time bubble, tracking the thumb.
                    if (scrubPositionMs != null) {
                        Column(
                            modifier = Modifier.offset { IntOffset(previewOffsetPx.toInt(), 0) },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            previewBitmap?.let { bitmap ->
                                androidx.compose.foundation.Image(
                                    bitmap = bitmap.asImageBitmap(),
                                    contentDescription = "Preview at ${formatDuration(shownPosition / 1000)}",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(width = 160.dp, height = 90.dp)
                                        .background(Color.Black, RoundedCornerShape(8.dp)),
                                )
                                Spacer(Modifier.height(6.dp))
                            }
                            Text(
                                formatDuration(shownPosition / 1000),
                                color = VyroText,
                                modifier = Modifier.background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                            Spacer(Modifier.height(8.dp))
                        }
                    }

                    // Time row: current left, total right (as in the reference).
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            formatDuration(shownPosition / 1000),
                            color = VyroText,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            formatDuration(duration / 1000),
                            color = VyroText.copy(alpha = 0.85f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }

                    // Scrub bar — red progress over a grey buffered track,
                    // freely scrubbable forward or backward.
                    Box(
                        modifier = Modifier.fillMaxWidth().height(28.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(4.dp)
                                .background(Color.White.copy(alpha = 0.35f), RoundedCornerShape(2.dp)),
                        )
                        Box(
                            modifier = Modifier.fillMaxWidth(bufferedFraction).height(4.dp)
                                .background(Color.White.copy(alpha = 0.55f), RoundedCornerShape(2.dp))
                                .align(Alignment.CenterStart),
                        )
                        Box(
                            modifier = Modifier.fillMaxWidth(scrubFraction).height(4.dp)
                                .background(VyroRed, RoundedCornerShape(2.dp))
                                .align(Alignment.CenterStart),
                        )
                        Slider(
                            value = scrubFraction,
                            onValueChange = { fraction ->
                                scrubPositionMs = (fraction * duration).toLong()
                            },
                            onValueChangeFinished = {
                                scrubPositionMs?.let { manager.seekTo(it) }
                                scrubPositionMs = null
                            },
                            modifier = Modifier.fillMaxWidth().height(28.dp),
                            colors = SliderDefaults.colors(
                                thumbColor = VyroRed,
                                activeTrackColor = Color.Transparent,
                                inactiveTrackColor = Color.Transparent,
                            ),
                            thumb = {
                                Box(
                                    modifier = Modifier.size(18.dp).background(VyroRed, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(Modifier.size(7.dp).background(VyroText, CircleShape))
                                }
                            },
                        )
                    }

                    // Bottom row: Speed, Lock, Episodes, Audio & Subtitles,
                    // Next Episode — labelled buttons, as in the reference.
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box {
                            BottomAction(
                                icon = Icons.Filled.Speed,
                                label = "Speed (${state.playbackSpeed}x)",
                                onClick = { speedMenu = true },
                            )
                            DropdownMenu(expanded = speedMenu, onDismissRequest = { speedMenu = false }) {
                                listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).forEach { speed ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                "${speed}x" +
                                                    if (speed == state.playbackSpeed) " ✓" else "",
                                            )
                                        },
                                        onClick = { manager.setPlaybackSpeed(speed); speedMenu = false },
                                    )
                                }
                            }
                        }
                        BottomAction(
                            icon = Icons.Filled.Lock,
                            label = "Lock",
                            onClick = { locked = true; controlsVisible = false },
                        )
                        BottomAction(
                            icon = Icons.Filled.VideoLibrary,
                            label = "Episodes",
                            onClick = { episodesPanel = !episodesPanel; audioPanel = false },
                        )
                        BottomAction(
                            icon = Icons.Filled.Subtitles,
                            label = "Audio & Subtitles",
                            onClick = { audioPanel = !audioPanel; episodesPanel = false },
                            tint = if (state.subtitlesEnabled) VyroRed else VyroText,
                        )
                        BottomAction(
                            icon = Icons.Filled.SkipNext,
                            label = "Next Episode",
                            onClick = { gestureOverlay = "No next episode" },
                        )
                    }

                    // Secondary row: the remaining playback controls.
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { manager.toggleSubtitles(!state.subtitlesEnabled) }) {
                            Icon(
                                Icons.Filled.ClosedCaption,
                                contentDescription = "Captions",
                                tint = if (state.subtitlesEnabled) VyroRed else VyroText,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        IconButton(onClick = {
                            val activity = context as? Activity
                            activity?.enterPictureInPictureMode(
                                PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build(),
                            )
                        }) {
                            Icon(
                                Icons.Filled.PictureInPicture,
                                contentDescription = "Picture in picture",
                                tint = VyroText,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        IconButton(onClick = { manager.setBackgroundAudioEnabled(!manager.backgroundAudioEnabled) }) {
                            Icon(
                                Icons.Filled.MusicNote,
                                contentDescription = "Background audio",
                                tint = if (manager.backgroundAudioEnabled) VyroRed else VyroText,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        IconButton(onClick = { manager.setLooping(!state.isLooping) }) {
                            Icon(
                                Icons.Filled.Loop,
                                contentDescription = "Loop",
                                tint = if (state.isLooping) VyroRed else VyroText,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        // Rotate / fullscreen (ROUND 9): the player had no
                        // way to go landscape at all. Toggles the activity
                        // orientation; leaving the player restores portrait.
                        IconButton(onClick = {
                            val activity = context as? Activity
                            activity?.let {
                                isFullscreen = !isFullscreen
                                it.requestedOrientation = if (isFullscreen) {
                                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                } else {
                                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                                }
                            }
                        }) {
                            Icon(
                                if (isFullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                                contentDescription = "Fullscreen",
                                tint = if (isFullscreen) VyroRed else VyroText,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Box {
                            IconButton(onClick = { sleepMenu = true }) {
                                Icon(
                                    Icons.Filled.Timer,
                                    contentDescription = "Sleep timer",
                                    tint = VyroText,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            DropdownMenu(expanded = sleepMenu, onDismissRequest = { sleepMenu = false }) {
                                listOf("Off" to 0, "15 min" to 15, "30 min" to 30, "60 min" to 60)
                                    .forEach { (label, minutes) ->
                                        DropdownMenuItem(
                                            text = { Text(label) },
                                            onClick = { manager.setSleepTimer(minutes); sleepMenu = false },
                                        )
                                    }
                            }
                        }
                        IconButton(onClick = { fitMode = !fitMode }) {
                            Text(
                                if (fitMode) "Fit" else "Fill",
                                color = VyroText,
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }
        }

        if (state.error != null) {
            Box(
                modifier = Modifier.align(Alignment.TopCenter).padding(16.dp)
                    .background(VyroError, RoundedCornerShape(8.dp))
                    .padding(12.dp),
            ) {
                Text(state.error ?: "Playback error", color = VyroText)
            }
        }
    }
}

/** One labelled bottom-row action (icon above its label), Netflix style. */
@Composable
private fun BottomAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    tint: Color = VyroText,
) {
    Column(
        modifier = Modifier.clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(2.dp))
        Text(label, color = tint, style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}
