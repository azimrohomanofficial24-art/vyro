package com.supaspeed.pro.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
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
import com.supaspeed.pro.settings.SettingsRepository
import com.supaspeed.pro.ui.components.VyroPickerSheet
import com.supaspeed.pro.ui.theme.VyroBackground
import com.supaspeed.pro.ui.theme.VyroElevated
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroSuccess
import com.supaspeed.pro.ui.theme.VyroSurface
import com.supaspeed.pro.ui.theme.VyroText

/**
 * Download settings. Every value is persisted to DataStore and read back by
 * the download queue (the engine's DownloadRepository reads maxTasksWifi /
 * maxTasksMobile / speedLimitUnlimited / downloadViaMobileData from the same
 * [SettingsRepository] — changing a value here changes real behaviour).
 * All former AlertDialog pickers are now VyroPickerSheet bottom sheets.
 */
@Composable
fun DownloadSettingsScreen(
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
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    var showQualityPicker by remember { mutableStateOf(false) }
    var showFormatPicker by remember { mutableStateOf(false) }
    var showWifiTasks by remember { mutableStateOf(false) }
    var showMobileTasks by remember { mutableStateOf(false) }
    val allFilesAccess = Environment.isExternalStorageManager()

    Column(
        modifier = Modifier.fillMaxSize().background(VyroBackground)
            .verticalScroll(rememberScrollState()).padding(16.dp),
    ) {
        Text("Download settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = VyroText)
        Spacer(Modifier.height(16.dp))

        DownloadSettingRow(
            title = "Preferred quality",
            value = settings.preferredQuality,
            onClick = { showQualityPicker = true },
        )
        DownloadSettingRow(
            title = "Preferred format",
            value = settings.preferredFormat,
            onClick = { showFormatPicker = true },
        )
        DownloadSettingRow(
            title = "Download path",
            value = settings.downloadPath,
            onClick = {
                // Opens the system Downloads folder so the user can see where files land.
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    data = Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload%2FVYRO")
                }
                runCatching { context.startActivity(intent) }
            },
        )
        Card(
            colors = CardDefaults.cardColors(containerColor = VyroSurface),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable {
                if (!allFilesAccess) {
                    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                        data = Uri.parse("package:${context.packageName}")
                    }
                    runCatching { context.startActivity(intent) }
                }
            },
        ) {
            Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Folder, contentDescription = null, tint = VyroRed)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("All files access", style = MaterialTheme.typography.titleSmall, color = VyroText)
                    Text(
                        if (allFilesAccess) "Granted" else "Not granted — tap to open system settings",
                        style = MaterialTheme.typography.bodySmall, color = VyroMuted,
                    )
                }
                if (allFilesAccess) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = VyroSuccess)
                }
            }
        }
        DownloadSettingRow(
            title = "Max download tasks (Wi-Fi)",
            value = settings.maxTasksWifi.toString(),
            onClick = { showWifiTasks = true },
        )
        DownloadSettingRow(
            title = "Max download tasks (Mobile)",
            value = settings.maxTasksMobile.toString(),
            onClick = { showMobileTasks = true },
        )
        Card(
            colors = CardDefaults.cardColors(containerColor = VyroSurface),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        ) {
            Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Speed, contentDescription = null, tint = VyroRed)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Download speed limit", style = MaterialTheme.typography.titleSmall, color = VyroText)
                    Text(
                        if (settings.speedLimitUnlimited) "Unlimited" else "Limited",
                        style = MaterialTheme.typography.bodySmall, color = VyroMuted,
                    )
                }
                Switch(
                    checked = settings.speedLimitUnlimited,
                    onCheckedChange = viewModel::setSpeedLimitUnlimited,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = VyroRed,
                        uncheckedThumbColor = VyroMuted,
                        uncheckedTrackColor = VyroElevated,
                    ),
                )
            }
        }
        Card(
            colors = CardDefaults.cardColors(containerColor = VyroSurface),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        ) {
            Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Speed, contentDescription = null, tint = VyroRed)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Download via mobile data", style = MaterialTheme.typography.titleSmall, color = VyroText)
                    Text(
                        if (settings.downloadViaMobileData) "ON — downloads continue on mobile data" else "OFF — Wi-Fi only",
                        style = MaterialTheme.typography.bodySmall, color = VyroMuted,
                    )
                }
                Switch(
                    checked = settings.downloadViaMobileData,
                    onCheckedChange = viewModel::setDownloadViaMobileData,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = VyroRed,
                        uncheckedThumbColor = VyroMuted,
                        uncheckedTrackColor = VyroElevated,
                    ),
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "Max tasks and the mobile-data switch are read by the download queue for every new download. Speed limit applies to the engine downloader when it is active.",
            style = MaterialTheme.typography.bodySmall, color = VyroMuted,
        )
    }

    if (showQualityPicker) {
        VyroPickerSheet(
            title = "Preferred quality",
            options = listOf("Best available", "4K", "1080p", "720p", "480p", "360p", "Audio only"),
            selected = settings.preferredQuality,
            onSelect = { viewModel.setPreferredQuality(it); showQualityPicker = false },
            onDismiss = { showQualityPicker = false },
        )
    }
    if (showFormatPicker) {
        VyroPickerSheet(
            title = "Preferred format",
            options = listOf("MP4", "MKV", "WEBM", "MP3", "M4A"),
            selected = settings.preferredFormat,
            onSelect = { viewModel.setPreferredFormat(it); showFormatPicker = false },
            onDismiss = { showFormatPicker = false },
        )
    }
    if (showWifiTasks) {
        VyroPickerSheet(
            title = "Max download tasks (Wi-Fi)",
            options = listOf("1", "2", "3", "4", "6", "8"),
            selected = settings.maxTasksWifi.toString(),
            onSelect = { viewModel.setMaxTasksWifi(it.toInt()); showWifiTasks = false },
            onDismiss = { showWifiTasks = false },
        )
    }
    if (showMobileTasks) {
        VyroPickerSheet(
            title = "Max download tasks (Mobile)",
            options = listOf("1", "2", "3", "4"),
            selected = settings.maxTasksMobile.toString(),
            onSelect = { viewModel.setMaxTasksMobile(it.toInt()); showMobileTasks = false },
            onDismiss = { showMobileTasks = false },
        )
    }
}

@Composable
private fun DownloadSettingRow(title: String, value: String, onClick: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = VyroSurface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { onClick() },
    ) {
        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = VyroText)
                Text(value, style = MaterialTheme.typography.bodySmall, color = VyroMuted)
            }
            Text("Change", color = VyroRed, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
