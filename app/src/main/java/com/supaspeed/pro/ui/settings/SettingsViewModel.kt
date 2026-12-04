package com.supaspeed.pro.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.supaspeed.pro.settings.AppSettings
import com.supaspeed.pro.settings.SettingsRepository
import com.supaspeed.pro.settings.ThemeMode
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(private val repository: SettingsRepository) : ViewModel() {

    val settings: StateFlow<AppSettings> = repository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AppSettings(),
    )

    fun setTheme(mode: ThemeMode) = viewModelScope.launch { repository.setTheme(mode) }
    fun setDownloadSubtitles(enabled: Boolean) = viewModelScope.launch { repository.setDownloadSubtitles(enabled) }
    fun setAutoShowCaptions(enabled: Boolean) = viewModelScope.launch { repository.setAutoShowCaptions(enabled) }
    fun setNotificationsEnabled(enabled: Boolean) = viewModelScope.launch { repository.setNotificationsEnabled(enabled) }
    fun setPlaybackSpeed(speed: Float) = viewModelScope.launch { repository.setPlaybackSpeed(speed) }
    fun setBackgroundAudioDefault(enabled: Boolean) = viewModelScope.launch { repository.setBackgroundAudioDefault(enabled) }
    fun setStatusSaverEnabled(enabled: Boolean) = viewModelScope.launch { repository.setStatusSaverEnabled(enabled) }
    fun setCrashReportsEnabled(enabled: Boolean) = viewModelScope.launch { repository.setCrashReportsEnabled(enabled) }
    fun setDnsProtectionEnabled(enabled: Boolean) = viewModelScope.launch { repository.setDnsProtectionEnabled(enabled) }

    fun setPreferredQuality(value: String) = viewModelScope.launch { repository.setPreferredQuality(value) }
    fun setPreferredFormat(value: String) = viewModelScope.launch { repository.setPreferredFormat(value) }
    fun setDownloadPath(value: String) = viewModelScope.launch { repository.setDownloadPath(value) }
    fun setMaxTasksWifi(value: Int) = viewModelScope.launch { repository.setMaxTasksWifi(value) }
    fun setMaxTasksMobile(value: Int) = viewModelScope.launch { repository.setMaxTasksMobile(value) }
    fun setSpeedLimitUnlimited(value: Boolean) = viewModelScope.launch { repository.setSpeedLimitUnlimited(value) }
    fun setDownloadViaMobileData(value: Boolean) = viewModelScope.launch { repository.setDownloadViaMobileData(value) }

    /** Returns true when the PIN was accepted (4+ digits) and the vault enabled. */
    suspend fun setVaultPin(pin: String): Boolean = repository.setVaultPin(pin)

    suspend fun verifyVaultPin(pin: String): Boolean = repository.verifyVaultPin(pin)

    fun disableVault() = viewModelScope.launch { repository.disableVault() }

    fun setPrivateVaultEnabled(enabled: Boolean) = viewModelScope.launch { repository.setPrivateVaultEnabled(enabled) }
}
