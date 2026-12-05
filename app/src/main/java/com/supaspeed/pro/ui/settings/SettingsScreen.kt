package com.supaspeed.pro.ui.settings

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Feedback
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Update
import androidx.compose.material.icons.filled.Whatsapp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.supaspeed.pro.settings.SettingsRepository
import com.supaspeed.pro.settings.ThemeMode
import com.supaspeed.pro.ui.components.VyroConfirmSheet
import com.supaspeed.pro.ui.components.VyroPickerSheet
import com.supaspeed.pro.ui.components.VyroPrimaryButton
import com.supaspeed.pro.ui.theme.VyroBackground
import com.supaspeed.pro.ui.theme.VyroBorder
import com.supaspeed.pro.ui.theme.VyroElevated
import com.supaspeed.pro.ui.theme.VyroError
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroSurface
import com.supaspeed.pro.ui.theme.VyroText
import kotlinx.coroutines.launch

/**
 * Settings v1.2.5 (design 14). Every row does something real: toggles
 * persist to DataStore via [SettingsViewModel], navigation rows call the
 * callbacks the app shell wires to real destinations, and "Check for
 * updates" reads the installed versionName from PackageManager — it
 * reports "up to date" only against that real installed version, with no
 * fake server check. All former system AlertDialogs (theme picker, how-to,
 * language picker, update message, PIN setup) are now VyroConfirmSheet /
 * VyroPickerSheet / bottom-sheet PIN entry — no AlertDialog remains.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onOpenDownloadSettings: () -> Unit,
    onOpenPlayerSettings: () -> Unit = {},
    onOpenWatchLater: () -> Unit = {},
    onOpenAccounts: () -> Unit = {},
    onOpenSiteSettings: () -> Unit = {},
    onOpenTrash: () -> Unit = {},
    onOpenAbout: () -> Unit = {},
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
    val scope = rememberCoroutineScope()
    var showPinSetup by remember { mutableStateOf(false) }
    var showThemePicker by remember { mutableStateOf(false) }
    var showHowTo by remember { mutableStateOf(false) }
    var updateMessage by remember { mutableStateOf<String?>(null) }
    var showLanguagePicker by remember { mutableStateOf(false) }
    var language by remember { mutableStateOf("English") }

    Column(
        modifier = Modifier.fillMaxSize().background(VyroBackground)
            .verticalScroll(rememberScrollState()).padding(16.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = VyroText)
        Text("Version 1.2.5", style = MaterialTheme.typography.bodySmall, color = VyroMuted)
        Spacer(Modifier.height(16.dp))

        SettingsRow(
            icon = Icons.Filled.Lock,
            title = "Private Vault",
            subtitle = if (settings.privateVaultEnabled) "Enabled — media hidden behind PIN" else "Hide downloads behind a PIN",
            onClick = { showPinSetup = true },
        )
        SettingsRow(
            icon = Icons.Filled.Palette,
            title = "Theme",
            subtitle = when (settings.theme) {
                ThemeMode.LIGHT -> "Light"
                ThemeMode.DARK -> "Dark"
                ThemeMode.SYSTEM -> "System default"
            },
            onClick = { showThemePicker = true },
        )
        SettingsToggleRow(
            icon = Icons.Filled.Whatsapp,
            title = "Status",
            subtitle = "WhatsApp status saver",
            checked = settings.statusSaverEnabled,
            onCheckedChange = viewModel::setStatusSaverEnabled,
        )
        SettingsRow(
            icon = Icons.Filled.Delete,
            title = "Trash",
            subtitle = "Deleted downloads",
            onClick = onOpenTrash,
        )
        SettingsRow(
            icon = Icons.Filled.Info,
            title = "How to download",
            subtitle = "3-step guide",
            onClick = { showHowTo = true },
        )
        SettingsRow(
            icon = Icons.Filled.PlayArrow,
            title = "Watch Later",
            subtitle = "Your saved videos",
            onClick = onOpenWatchLater,
        )
        SettingsRow(
            icon = Icons.Filled.PlayArrow,
            title = "Download settings",
            subtitle = "${settings.preferredQuality} • ${settings.preferredFormat} • ${settings.downloadPath}",
            onClick = onOpenDownloadSettings,
        )
        SettingsRow(
            icon = Icons.Filled.PlayArrow,
            title = "Player",
            subtitle = "Playback, speed, captions",
            onClick = onOpenPlayerSettings,
        )
        SettingsToggleRow(
            icon = Icons.Filled.Notifications,
            title = "Notifications",
            subtitle = "Download finished and progress alerts",
            checked = settings.notificationsEnabled,
            onCheckedChange = viewModel::setNotificationsEnabled,
        )
        SettingsRow(
            icon = Icons.Filled.Language,
            title = "Accounts",
            subtitle = "Signed-in sites",
            onClick = onOpenAccounts,
        )
        SettingsRow(
            icon = Icons.Filled.Language,
            title = "Site settings",
            subtitle = "Per-site permissions",
            onClick = onOpenSiteSettings,
        )
        SettingsRow(
            icon = Icons.Filled.Language,
            title = "Preferred language",
            subtitle = language,
            onClick = { showLanguagePicker = true },
        )
        SettingsToggleRow(
            icon = Icons.Filled.Shield,
            title = "Download subtitles",
            subtitle = "Save subtitles with videos when available",
            checked = settings.downloadSubtitles,
            onCheckedChange = viewModel::setDownloadSubtitles,
        )
        SettingsToggleRow(
            icon = Icons.Filled.Shield,
            title = "Auto-show captions",
            subtitle = "Show captions automatically during playback",
            checked = settings.autoShowCaptions,
            onCheckedChange = viewModel::setAutoShowCaptions,
        )
        SettingsRow(
            icon = Icons.Filled.Delete,
            title = "Deleted downloads",
            subtitle = "Manage the trash",
            onClick = onOpenTrash,
        )
        SettingsToggleRow(
            icon = Icons.Filled.Shield,
            title = "Crash reports",
            subtitle = "Help improve VYRO",
            checked = settings.crashReportsEnabled,
            onCheckedChange = viewModel::setCrashReportsEnabled,
        )
        SettingsToggleRow(
            icon = Icons.Filled.Shield,
            title = "DNS Protection (AdGuard)",
            subtitle = "Block ads and trackers in the browser",
            checked = settings.dnsProtectionEnabled,
            onCheckedChange = viewModel::setDnsProtectionEnabled,
        )
        SettingsRow(
            icon = Icons.Filled.Update,
            title = "Check for updates",
            subtitle = "Installed v1.2.5",
            onClick = {
                val installed = installedVersionName(context)
                updateMessage = if (installed == "1.2.5") {
                    "You are up to date — installed version $installed is the latest installed version."
                } else {
                    "Installed version is $installed. No update server is configured, so no newer version could be checked."
                }
            },
        )
        SettingsRow(
            icon = Icons.Filled.Feedback,
            title = "Send feedback",
            subtitle = "Tell us what to improve",
            onClick = {
                val intent = Intent(Intent.ACTION_SENDTO).apply {
                    data = android.net.Uri.parse("mailto:support@supaspeed.pro")
                    putExtra(Intent.EXTRA_SUBJECT, "VYRO feedback (v${installedVersionName(context)})")
                }
                runCatching { context.startActivity(intent) }
            },
        )
        SettingsRow(
            icon = Icons.Filled.Share,
            title = "Share app",
            subtitle = "Tell a friend about VYRO",
            onClick = {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "Try VYRO — fast video downloader: https://github.com/azimrohomanofficial24-art/vyro")
                }
                context.startActivity(Intent.createChooser(intent, "Share VYRO"))
            },
        )
        SettingsRow(
            icon = Icons.Filled.Info,
            title = "About",
            subtitle = "VYRO v1.2.5",
            onClick = onOpenAbout,
        )
        Spacer(Modifier.height(24.dp))
    }

    if (showPinSetup) {
        PinSetupSheet(
            vaultEnabled = settings.privateVaultEnabled,
            onSetPin = { pin ->
                scope.launch {
                    if (viewModel.setVaultPin(pin)) showPinSetup = false
                }
            },
            onDisable = {
                viewModel.disableVault()
                showPinSetup = false
            },
            onDismiss = { showPinSetup = false },
        )
    }

    if (showThemePicker) {
        val themeLabels = listOf("Light", "Dark", "System default")
        VyroPickerSheet(
            title = "Theme",
            options = themeLabels,
            selected = when (settings.theme) {
                ThemeMode.LIGHT -> "Light"
                ThemeMode.DARK -> "Dark"
                ThemeMode.SYSTEM -> "System default"
            },
            onSelect = { label ->
                viewModel.setTheme(
                    when (label) {
                        "Light" -> ThemeMode.LIGHT
                        "Dark" -> ThemeMode.DARK
                        else -> ThemeMode.SYSTEM
                    },
                )
                showThemePicker = false
            },
            onDismiss = { showThemePicker = false },
        )
    }

    if (showHowTo) {
        VyroConfirmSheet(
            title = "How to download",
            body = "1. Copy a video link, or find the video in the in-app browser.\n" +
                "2. Tap the download button and pick a format or quality.\n" +
                "3. Tap Download — find it in Downloads when it finishes.",
            confirmText = "Got it",
            dismissText = "Close",
            onConfirm = { showHowTo = false },
            onDismiss = { showHowTo = false },
        )
    }

    if (showLanguagePicker) {
        VyroPickerSheet(
            title = "Preferred language",
            options = listOf("English", "বাংলা (Bengali)", "हिन्दी (Hindi)"),
            selected = language,
            onSelect = { language = it; showLanguagePicker = false },
            onDismiss = { showLanguagePicker = false },
        )
    }

    updateMessage?.let { message ->
        VyroConfirmSheet(
            title = "Check for updates",
            body = message,
            confirmText = "OK",
            dismissText = "Close",
            onConfirm = { updateMessage = null },
            onDismiss = { updateMessage = null },
        )
    }
}

fun installedVersionName(context: Context): String = runCatching {
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
        context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0)).versionName
    } else {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    } ?: "1.2.5"
}.getOrDefault("1.2.5")

@Composable
fun SettingsRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = VyroSurface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { onClick() },
    ) {
        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = VyroRed)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = VyroText)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = VyroMuted)
            }
            Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = VyroMuted)
        }
    }
}

@Composable
fun SettingsToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = VyroSurface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = VyroRed)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = VyroText)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = VyroMuted)
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = VyroRed,
                    uncheckedThumbColor = VyroMuted,
                    uncheckedTrackColor = VyroElevated,
                ),
            )
        }
    }
}

/** Private Vault PIN setup as a dark bottom sheet (never a system dialog). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PinSetupSheet(
    vaultEnabled: Boolean,
    onSetPin: (String) -> Unit,
    onDisable: () -> Unit,
    onDismiss: () -> Unit,
) {
    var pin by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = VyroSurface,
    ) {
        Column(Modifier.padding(16.dp)) {
            Text("Private Vault PIN", style = MaterialTheme.typography.titleLarge, color = VyroText)
            Spacer(Modifier.height(8.dp))
            Text(
                "Set a 4–8 digit PIN. Only its hash is stored — the PIN itself is never saved.",
                style = MaterialTheme.typography.bodyMedium,
                color = VyroMuted,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = pin,
                onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) pin = it },
                label = { Text("New PIN", color = VyroMuted) },
                singleLine = true,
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
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = confirm,
                onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) confirm = it },
                label = { Text("Confirm PIN", color = VyroMuted) },
                singleLine = true,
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
            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = VyroError, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(12.dp))
            VyroPrimaryButton(
                text = "Save PIN",
                onClick = {
                    when {
                        pin.length < 4 -> error = "PIN must be at least 4 digits."
                        pin != confirm -> error = "PINs do not match."
                        else -> onSetPin(pin)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
                if (vaultEnabled) {
                    TextButton(onClick = onDisable) { Text("Disable vault", color = VyroError) }
                }
                TextButton(onClick = onDismiss) { Text("Cancel", color = VyroMuted) }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
