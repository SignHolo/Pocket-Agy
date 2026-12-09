package com.pocketagy.app.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketagy.app.core.model.ConnectionConfig
import com.pocketagy.app.core.network.ConnectionProfile
import com.pocketagy.app.core.network.validateRemoteHttpsUrl
import com.pocketagy.app.core.storage.AppSettings
import com.pocketagy.app.core.storage.SettingsStore
import com.pocketagy.app.data.PocketAgyRepository
import com.pocketagy.app.ui.theme.ThemeMode
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsStore: SettingsStore,
    private val repository: PocketAgyRepository,
) : ViewModel() {

    private val _profileError = MutableStateFlow<String?>(null)
    val profileError: StateFlow<String?> = _profileError.asStateFlow()

    val settings: StateFlow<AppSettings> = settingsStore.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AppSettings(),
    )

    val connection: StateFlow<ConnectionConfig> = repository.connection
        .map { config ->
            config.copy(
                accessToken = if (config.isPaired) REDACTED_TOKEN else null,
            )
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = ConnectionConfig(),
        )

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            settingsStore.setThemeMode(mode)
        }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.setDynamicColor(enabled)
        }
    }

    fun setBackgroundMonitorEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.setBackgroundMonitorEnabled(enabled)
        }
    }

    fun selectConnectionProfile(
        profile: ConnectionProfile,
        onSwitched: () -> Unit = {},
    ) {
        viewModelScope.launch {
            val current = settingsStore.settings.first()
            when (profile) {
                ConnectionProfile.LAN -> {
                    _profileError.value = null
                    settingsStore.setActiveProfile(ConnectionProfile.LAN)
                    val targetUrl = current.lanUrl.ifBlank { ConnectionConfig.DEFAULT_BRIDGE_URL }
                    repository.switchBaseUrl(targetUrl)
                    onSwitched()
                }

                ConnectionProfile.REMOTE -> {
                    val validated = validateRemoteHttpsUrl(current.remoteUrl)
                    validated.fold(
                        onSuccess = { normalized ->
                            _profileError.value = null
                            settingsStore.setRemoteUrl(normalized)
                            settingsStore.setActiveProfile(ConnectionProfile.REMOTE)
                            repository.switchBaseUrl(normalized)
                            onSwitched()
                        },
                        onFailure = { err ->
                            _profileError.value = err.message ?: "Invalid Remote HTTPS URL."
                        },
                    )
                }
            }
        }
    }

    fun saveRemoteUrl(rawUrl: String) {
        viewModelScope.launch {
            val validated = validateRemoteHttpsUrl(rawUrl)
            validated.fold(
                onSuccess = { normalized ->
                    _profileError.value = null
                    settingsStore.setRemoteUrl(normalized)
                    if (settingsStore.settings.first().activeProfile == ConnectionProfile.REMOTE) {
                        repository.switchBaseUrl(normalized)
                    }
                },
                onFailure = { err ->
                    _profileError.value = err.message ?: "Invalid Remote HTTPS URL."
                },
            )
        }
    }

    fun clearProfileError() {
        _profileError.value = null
    }

    fun unpair() {
        viewModelScope.launch {
            repository.logout()
        }
    }

    private companion object {
        const val REDACTED_TOKEN = "__redacted__"
    }
}
