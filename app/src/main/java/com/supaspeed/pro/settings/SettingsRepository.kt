package com.supaspeed.pro.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import java.security.MessageDigest

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "supaspeed_settings")

enum class ThemeMode { LIGHT, DARK, SYSTEM }

data class AppSettings(
    val preferredQuality: String = "Best available",
    val preferredFormat: String = "MP4",
    val downloadPath: String = "/Download/VYRO",
    val maxTasksWifi: Int = 4,
    val maxTasksMobile: Int = 2,
    val speedLimitUnlimited: Boolean = true,
    val downloadViaMobileData: Boolean = true,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val downloadSubtitles: Boolean = false,
    val autoShowCaptions: Boolean = false,
    val privateVaultEnabled: Boolean = false,
    val vaultPinHash: String = "",
    val notificationsEnabled: Boolean = true,
    val statusSaverEnabled: Boolean = false,
    val crashReportsEnabled: Boolean = true,
    val dnsProtectionEnabled: Boolean = true,
    /** Default playback speed for the in-app player. */
    val playbackSpeed: Float = 1f,
    /** Keep playing audio when the app goes to background. */
    val backgroundAudioDefault: Boolean = false,
)

/**
 * Single source of truth for user preferences, backed by DataStore.
 * The vault PIN is stored only as a SHA-256 hash — the plain PIN is never
 * persisted, logged, or returned by any API here.
 */
class SettingsRepository(private val context: Context) {

    private object Keys {
        val PREFERRED_QUALITY = stringPreferencesKey("preferredQuality")
        val PREFERRED_FORMAT = stringPreferencesKey("preferredFormat")
        val DOWNLOAD_PATH = stringPreferencesKey("downloadPath")
        val MAX_TASKS_WIFI = intPreferencesKey("maxTasksWifi")
        val MAX_TASKS_MOBILE = intPreferencesKey("maxTasksMobile")
        val SPEED_LIMIT_UNLIMITED = booleanPreferencesKey("speedLimitUnlimited")
        val DOWNLOAD_VIA_MOBILE_DATA = booleanPreferencesKey("downloadViaMobileData")
        val THEME = stringPreferencesKey("theme")
        val DOWNLOAD_SUBTITLES = booleanPreferencesKey("downloadSubtitles")
        val AUTO_SHOW_CAPTIONS = booleanPreferencesKey("autoShowCaptions")
        val PRIVATE_VAULT_ENABLED = booleanPreferencesKey("privateVaultEnabled")
        val VAULT_PIN_HASH = stringPreferencesKey("vaultPinHash")
        val NOTIFICATIONS_ENABLED = booleanPreferencesKey("notificationsEnabled")
        val STATUS_SAVER_ENABLED = booleanPreferencesKey("statusSaverEnabled")
        val CRASH_REPORTS_ENABLED = booleanPreferencesKey("crashReportsEnabled")
        val DNS_PROTECTION_ENABLED = booleanPreferencesKey("dnsProtectionEnabled")
        val PLAYBACK_SPEED = floatPreferencesKey("playbackSpeed")
        val BACKGROUND_AUDIO_DEFAULT = booleanPreferencesKey("backgroundAudioDefault")
    }

    val settings: Flow<AppSettings> = context.settingsDataStore.data
        // A corrupt / unreadable DataStore file must not crash the
        // settings flow: fall back to emitting defaults (empty prefs).
        // Only IO failures are swallowed — anything else still throws.
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { prefs ->
        AppSettings(
            preferredQuality = prefs[Keys.PREFERRED_QUALITY] ?: "Best available",
            preferredFormat = prefs[Keys.PREFERRED_FORMAT] ?: "MP4",
            downloadPath = prefs[Keys.DOWNLOAD_PATH] ?: "/Download/VYRO",
            maxTasksWifi = prefs[Keys.MAX_TASKS_WIFI] ?: 4,
            maxTasksMobile = prefs[Keys.MAX_TASKS_MOBILE] ?: 2,
            speedLimitUnlimited = prefs[Keys.SPEED_LIMIT_UNLIMITED] ?: true,
            downloadViaMobileData = prefs[Keys.DOWNLOAD_VIA_MOBILE_DATA] ?: true,
            theme = runCatching { ThemeMode.valueOf(prefs[Keys.THEME] ?: "SYSTEM") }.getOrDefault(ThemeMode.SYSTEM),
            downloadSubtitles = prefs[Keys.DOWNLOAD_SUBTITLES] ?: false,
            autoShowCaptions = prefs[Keys.AUTO_SHOW_CAPTIONS] ?: false,
            privateVaultEnabled = prefs[Keys.PRIVATE_VAULT_ENABLED] ?: false,
            vaultPinHash = prefs[Keys.VAULT_PIN_HASH] ?: "",
            notificationsEnabled = prefs[Keys.NOTIFICATIONS_ENABLED] ?: true,
            statusSaverEnabled = prefs[Keys.STATUS_SAVER_ENABLED] ?: false,
            crashReportsEnabled = prefs[Keys.CRASH_REPORTS_ENABLED] ?: true,
            dnsProtectionEnabled = prefs[Keys.DNS_PROTECTION_ENABLED] ?: true,
            playbackSpeed = prefs[Keys.PLAYBACK_SPEED] ?: 1f,
            backgroundAudioDefault = prefs[Keys.BACKGROUND_AUDIO_DEFAULT] ?: false,
        )
    }

    suspend fun current(): AppSettings = settings.first()

    suspend fun setPreferredQuality(value: String) = edit { it[Keys.PREFERRED_QUALITY] = value }
    suspend fun setPreferredFormat(value: String) = edit { it[Keys.PREFERRED_FORMAT] = value }
    suspend fun setDownloadPath(value: String) = edit { it[Keys.DOWNLOAD_PATH] = value }
    suspend fun setMaxTasksWifi(value: Int) = edit { it[Keys.MAX_TASKS_WIFI] = value.coerceIn(1, 8) }
    suspend fun setMaxTasksMobile(value: Int) = edit { it[Keys.MAX_TASKS_MOBILE] = value.coerceIn(1, 4) }
    suspend fun setSpeedLimitUnlimited(value: Boolean) = edit { it[Keys.SPEED_LIMIT_UNLIMITED] = value }
    suspend fun setDownloadViaMobileData(value: Boolean) = edit { it[Keys.DOWNLOAD_VIA_MOBILE_DATA] = value }
    suspend fun setTheme(value: ThemeMode) = edit { it[Keys.THEME] = value.name }
    suspend fun setDownloadSubtitles(value: Boolean) = edit { it[Keys.DOWNLOAD_SUBTITLES] = value }
    suspend fun setAutoShowCaptions(value: Boolean) = edit { it[Keys.AUTO_SHOW_CAPTIONS] = value }
    suspend fun setNotificationsEnabled(value: Boolean) = edit { it[Keys.NOTIFICATIONS_ENABLED] = value }
    suspend fun setStatusSaverEnabled(value: Boolean) = edit { it[Keys.STATUS_SAVER_ENABLED] = value }
    suspend fun setCrashReportsEnabled(value: Boolean) = edit { it[Keys.CRASH_REPORTS_ENABLED] = value }
    suspend fun setDnsProtectionEnabled(value: Boolean) = edit { it[Keys.DNS_PROTECTION_ENABLED] = value }
    suspend fun setPlaybackSpeed(value: Float) = edit { it[Keys.PLAYBACK_SPEED] = value.coerceIn(0.5f, 2f) }
    suspend fun setBackgroundAudioDefault(value: Boolean) = edit { it[Keys.BACKGROUND_AUDIO_DEFAULT] = value }

    /** Stores only the SHA-256 hash of the PIN and enables the vault. Returns false for a PIN shorter than 4 digits. */
    suspend fun setVaultPin(pin: String): Boolean {
        if (pin.length < 4) return false
        val hash = sha256(pin)
        edit {
            it[Keys.VAULT_PIN_HASH] = hash
            it[Keys.PRIVATE_VAULT_ENABLED] = true
        }
        return true
    }

    suspend fun verifyVaultPin(pin: String): Boolean {
        val stored = current().vaultPinHash
        if (stored.isEmpty()) return false
        return MessageDigest.isEqual(sha256(pin).toByteArray(), stored.toByteArray())
    }

    suspend fun disableVault() = edit {
        it[Keys.PRIVATE_VAULT_ENABLED] = false
        it[Keys.VAULT_PIN_HASH] = ""
    }

    suspend fun setPrivateVaultEnabled(value: Boolean) = edit { it[Keys.PRIVATE_VAULT_ENABLED] = value }

    private suspend fun edit(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        context.settingsDataStore.edit(block)
    }

    companion object {
        fun sha256(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
