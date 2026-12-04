package com.supaspeed.pro.player

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class PlayerState(
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1f,
    val isLooping: Boolean = false,
    val subtitlesEnabled: Boolean = false,
    val currentQualityLabel: String = "Auto",
    val isBuffering: Boolean = false,
    val error: String? = null,
)

/**
 * Media3 ExoPlayer wrapper. One instance per playback session; the caller
 * (PlayerScreen) owns its lifecycle and calls [release] when leaving.
 *
 * Resume positions are saved per video id in SharedPreferences so playback
 * continues where the user left off. Sleep timer pauses via a Handler.
 * Background audio works because the player keeps playing when the activity
 * is backgrounded; a foreground-service notification is the app shell's job
 * (not in this file's scope) — [backgroundAudioEnabled] only records the
 * user's choice and keeps playWhenReady true on pause.
 */
class PlayerManager(context: Context) {

    private val appContext: Context = context.applicationContext
    private val positions: SharedPreferences =
        appContext.getSharedPreferences("supaspeed_player_positions", Context.MODE_PRIVATE)

    private val trackSelector = DefaultTrackSelector(appContext)
    private val player: ExoPlayer = ExoPlayer.Builder(appContext)
        .setTrackSelector(trackSelector)
        .build()

    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    private val sleepHandler = Handler(Looper.getMainLooper())
    private var sleepRunnable: Runnable? = null
    private var currentVideoId: String? = null
    private var _backgroundAudioEnabled: Boolean = false
    val backgroundAudioEnabled: Boolean get() = _backgroundAudioEnabled

    private val positionHandler = Handler(Looper.getMainLooper())
    private val positionRunnable = object : Runnable {
        override fun run() {
            _state.value = _state.value.copy(
                positionMs = player.currentPosition,
                durationMs = player.duration.coerceAtLeast(0L),
                isPlaying = player.isPlaying,
                isBuffering = player.playbackState == Player.STATE_BUFFERING,
            )
            positionHandler.postDelayed(this, 250)
        }
    }

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.value = _state.value.copy(isPlaying = isPlaying)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                _state.value = _state.value.copy(
                    isBuffering = playbackState == Player.STATE_BUFFERING,
                    durationMs = player.duration.coerceAtLeast(0L),
                )
            }

            override fun onPlayerError(error: PlaybackException) {
                _state.value = _state.value.copy(error = error.message ?: "Playback error")
            }
        })
        positionHandler.post(positionRunnable)
    }

    val exoPlayer: ExoPlayer get() = player

    /** Loads a local file or a direct (already-resolved) URL. DRM-protected or
     *  paywalled streams are not supported and will surface as a player error.
     *
     *  ROUND 9 (2026-12-05): [audioUri] is the separate audio stream for
     *  DASH videos. YouTube 720p+ streams are video-ONLY — the old code
     *  played the best video URL alone, so the picture played with NO
     *  SOUND at all ("ভিডিওর সাউন্ড নেই"). When an audio URL is given,
     *  the video and audio are played together via a MergingMediaSource,
     *  so 1080p keeps its picture AND its sound. Local files (already
     *  merged) pass no audio URL and play as before. */
    fun setMediaItem(
        videoId: String,
        uri: Uri,
        title: String,
        subtitleUri: Uri? = null,
        audioUri: Uri? = null,
    ) {
        currentVideoId = videoId
        val builder = MediaItem.Builder().setUri(uri).setMediaMetadata(
            androidx.media3.common.MediaMetadata.Builder().setTitle(title).build(),
        )
        if (subtitleUri != null) {
            builder.setSubtitleConfigurations(
                listOf(
                    MediaItem.SubtitleConfiguration.Builder(subtitleUri)
                        .setMimeType(MimeTypes.APPLICATION_SUBRIP)
                        .setLanguage("en")
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build(),
                ),
            )
        }
        val mediaItem = builder.build()
        if (audioUri != null) {
            // DefaultDataSource handles both https streams and local files.
            val factory = ProgressiveMediaSource.Factory(DefaultDataSource.Factory(appContext))
            player.setMediaSource(
                MergingMediaSource(
                    factory.createMediaSource(mediaItem),
                    factory.createMediaSource(MediaItem.fromUri(audioUri)),
                ),
            )
        } else {
            player.setMediaItem(mediaItem)
        }
        val resumeAt = getResumePosition(videoId)
        player.prepare()
        if (resumeAt > 0) player.seekTo(resumeAt)
        player.playWhenReady = true
    }

    fun play() { player.play() }
    fun pause() {
        saveResumePosition()
        player.pause()
    }

    fun togglePlayPause() { if (player.isPlaying) pause() else play() }

    fun seekTo(positionMs: Long) { player.seekTo(positionMs.coerceIn(0, player.duration.coerceAtLeast(0))) }
    fun seekBy(deltaMs: Long) { seekTo(player.currentPosition + deltaMs) }
    fun seekForward10s() = seekBy(10_000)
    fun seekBack10s() = seekBy(-10_000)
    fun seekForward30s() = seekBy(30_000)
    fun seekBack30s() = seekBy(-30_000)

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        player.setPlaybackSpeed(clamped)
        _state.value = _state.value.copy(playbackSpeed = clamped)
    }

    /** Selects a max video height (e.g. 720 for 720p); 0 = Auto. */
    fun setQuality(maxHeight: Int, label: String) {
        val params: DefaultTrackSelector.Parameters = if (maxHeight <= 0) {
            trackSelector.parameters.buildUpon().setMaxVideoSizeSd().clearVideoSizeConstraints().build()
        } else {
            trackSelector.parameters.buildUpon().setMaxVideoSize(Int.MAX_VALUE, maxHeight).build()
        }
        trackSelector.parameters = params
        _state.value = _state.value.copy(currentQualityLabel = label)
    }

    fun toggleSubtitles(enabled: Boolean) {
        val params = trackSelector.parameters.buildUpon()
            .setPreferredTextLanguage(if (enabled) "en" else null)
            .build()
        trackSelector.parameters = params
        _state.value = _state.value.copy(subtitlesEnabled = enabled)
    }

    fun setLooping(loop: Boolean) {
        player.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        _state.value = _state.value.copy(isLooping = loop)
    }

    fun setBackgroundAudioEnabled(enabled: Boolean) {
        _backgroundAudioEnabled = enabled
        // Keep playing when the app goes to background; the shell's foreground
        // service (outside this file) shows the playback notification.
        if (enabled) player.playWhenReady = true
    }

    /** Schedules a pause after [minutes]; 0 cancels the timer. */
    fun setSleepTimer(minutes: Int) {
        sleepRunnable?.let { sleepHandler.removeCallbacks(it) }
        sleepRunnable = null
        if (minutes <= 0) return
        val runnable = Runnable { pause() }
        sleepRunnable = runnable
        sleepHandler.postDelayed(runnable, minutes * 60_000L)
    }

    fun getResumePosition(videoId: String): Long = positions.getLong(videoId, 0L)

    fun saveResumePosition() {
        val id = currentVideoId ?: return
        val pos = player.currentPosition
        val dur = player.duration
        if (dur > 0 && pos >= dur - 2_000) {
            positions.edit().remove(id).apply()
        } else if (pos > 5_000) {
            positions.edit().putLong(id, pos).apply()
        }
    }

    fun clearError() { _state.value = _state.value.copy(error = null) }

    fun release() {
        saveResumePosition()
        positionHandler.removeCallbacks(positionRunnable)
        sleepRunnable?.let { sleepHandler.removeCallbacks(it) }
        player.release()
    }
}
