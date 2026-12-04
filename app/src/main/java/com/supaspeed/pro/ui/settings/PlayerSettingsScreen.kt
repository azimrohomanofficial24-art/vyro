package com.supaspeed.pro.ui.settings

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.supaspeed.pro.settings.SettingsRepository
import com.supaspeed.pro.ui.components.VyroPickerSheet
import com.supaspeed.pro.ui.theme.VyroBackground
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroSurface
import com.supaspeed.pro.ui.theme.VyroText

/**
 * Player settings: default playback speed, captions, and background audio.
 * Every value is persisted to DataStore and read by the player. The speed
 * picker is a VyroPickerSheet bottom sheet — no system AlertDialog.
 */
@Composable
fun PlayerSettingsScreen(
    viewModel: SettingsViewModel = run {
        val ctx = LocalContext.current
        val repo = remember { SettingsRepository(ctx.applicationContext) }
        viewModel(factory = object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                SettingsViewModel(repo) as T
        })
    },
) {
    val settings by viewModel.settings.collectAsState()
    var showSpeedPicker by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize().background(VyroBackground)
            .verticalScroll(rememberScrollState()).padding(16.dp),
    ) {
        Text("Player", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = VyroText)
        Spacer(Modifier.height(16.dp))

        Card(
            colors = CardDefaults.cardColors(containerColor = VyroSurface),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                .clickable { showSpeedPicker = true },
        ) {
            Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Speed, contentDescription = null, tint = VyroRed)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Default playback speed", style = MaterialTheme.typography.titleSmall, color = VyroText)
                    Text(
                        "${settings.playbackSpeed}x",
                        style = MaterialTheme.typography.bodySmall, color = VyroMuted,
                    )
                }
                Text("Change", color = VyroRed, style = MaterialTheme.typography.bodyMedium)
            }
        }

        SettingsToggleRow(
            icon = Icons.Filled.MusicNote,
            title = "Background audio",
            subtitle = "Keep playing audio when the app goes to background",
            checked = settings.backgroundAudioDefault,
            onCheckedChange = viewModel::setBackgroundAudioDefault,
        )
        SettingsToggleRow(
            icon = Icons.Filled.Speed,
            title = "Download subtitles",
            subtitle = "Save subtitles with videos when available",
            checked = settings.downloadSubtitles,
            onCheckedChange = viewModel::setDownloadSubtitles,
        )
        SettingsToggleRow(
            icon = Icons.Filled.Speed,
            title = "Auto-show captions",
            subtitle = "Show captions automatically during playback",
            checked = settings.autoShowCaptions,
            onCheckedChange = viewModel::setAutoShowCaptions,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "Speed, captions and background audio also work inside the player itself — these are just the defaults.",
            style = MaterialTheme.typography.bodySmall, color = VyroMuted,
        )
    }

    if (showSpeedPicker) {
        val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
        VyroPickerSheet(
            title = "Default playback speed",
            options = speeds.map { "${it}x" },
            selected = "${settings.playbackSpeed}x",
            onSelect = { label ->
                label.removeSuffix("x").toFloatOrNull()?.let { viewModel.setPlaybackSpeed(it) }
                showSpeedPicker = false
            },
            onDismiss = { showSpeedPicker = false },
        )
    }
}
