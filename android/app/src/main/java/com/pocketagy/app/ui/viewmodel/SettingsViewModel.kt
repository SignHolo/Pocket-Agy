package com.pocketagy.app.ui.viewmodel

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketagy.app.core.media.WallpaperStorage
import com.pocketagy.app.core.model.ConnectionConfig
import com.pocketagy.app.core.model.HostProfile
import com.pocketagy.app.core.model.PermissionMode
import com.pocketagy.app.core.network.ConnectionProfile
import com.pocketagy.app.core.network.validateRemoteHttpsUrl
import com.pocketagy.app.core.storage.AppSettings
import com.pocketagy.app.core.storage.SettingsStore
import com.pocketagy.app.data.PocketAgyRepository
import com.pocketagy.app.ui.theme.AppearanceConfig
import com.pocketagy.app.ui.theme.ThemeMode
import com.pocketagy.app.ui.theme.WallpaperKind
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsStore: SettingsStore,
    private val repository: PocketAgyRepository,
) : ViewModel() {

    private val appearanceMutex = Mutex()
    private var appearanceSaveJob: Job? = null
    private val _pendingAppearance = MutableStateFlow<AppearanceConfig?>(null)

    private val _profileError = MutableStateFlow<String?>(null)
    val profileError: StateFlow<String?> = _profileError.asStateFlow()

    private val _appearanceMessage = MutableStateFlow<String?>(null)
    val appearanceMessage: StateFlow<String?> = _appearanceMessage.asStateFlow()

    val isSettingsHydrated: StateFlow<Boolean> = settingsStore.isHydrated

    val settings: StateFlow<AppSettings> = combine(
        settingsStore.settings,
        _pendingAppearance,
    ) { persisted, pending ->
        if (pending != null) persisted.copy(appearance = pending) else persisted
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = settingsStore.currentSettingsOrNull() ?: AppSettings(),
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

    val hostProfiles: StateFlow<List<HostProfile>> = repository.hostProfiles
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList(),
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

    fun updateAppearance(transform: (AppearanceConfig) -> AppearanceConfig) {
        val base = _pendingAppearance.value ?: settings.value.appearance
        val next = transform(base).normalized()
        _pendingAppearance.value = next

        appearanceSaveJob?.cancel()
        appearanceSaveJob = viewModelScope.launch {
            delay(APPEARANCE_DEBOUNCE_MS)
            val toPersist = _pendingAppearance.value ?: return@launch
            appearanceMutex.withLock {
                settingsStore.updateAppearance(toPersist)
            }
            if (_pendingAppearance.value == toPersist) {
                _pendingAppearance.value = null
            }
        }
    }

    fun importCustomWallpaper(context: Context, uri: Uri) {
        viewModelScope.launch {
            val result = WallpaperStorage.importFromUri(context.applicationContext, uri)
            result.fold(
                onSuccess = { savedPath ->
                    val current = _pendingAppearance.value ?: settingsStore.settings.first().appearance
                    val updated = current.copy(
                        wallpaperKind = WallpaperKind.CUSTOM_PHOTO,
                        customWallpaperPath = savedPath,
                    ).normalized()
                    _pendingAppearance.value = updated
                    appearanceSaveJob?.cancel()
                    appearanceMutex.withLock {
                        settingsStore.updateAppearance(updated)
                    }
                    if (_pendingAppearance.value == updated) {
                        _pendingAppearance.value = null
                    }
                    _appearanceMessage.value = "Custom wallpaper applied."
                },
                onFailure = { err ->
                    _appearanceMessage.value = err.message ?: "Could not load selected image."
                },
            )
        }
    }

    fun resetAppearance() {
        appearanceSaveJob?.cancel()
        _pendingAppearance.value = AppearanceConfig.Default
        viewModelScope.launch {
            appearanceMutex.withLock {
                settingsStore.resetAppearance()
            }
            if (_pendingAppearance.value == AppearanceConfig.Default) {
                _pendingAppearance.value = null
            }
            _appearanceMessage.value = "Appearance reset to defaults."
        }
    }

    fun clearAppearanceMessage() {
        _appearanceMessage.value = null
    }

    fun setBackgroundMonitorEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.setBackgroundMonitorEnabled(enabled)
        }
    }

    fun setScrollToOpenKeyboard(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.setScrollToOpenKeyboard(enabled)
        }
    }

    fun setDefaultPermissionMode(mode: PermissionMode) {
        viewModelScope.launch {
            settingsStore.setDefaultPermissionMode(mode)
        }
    }

    fun switchHostProfile(profileId: String) {
        viewModelScope.launch {
            repository.switchHostProfile(profileId)
        }
    }

    fun renameHostProfile(profileId: String, label: String) {
        viewModelScope.launch {
            repository.renameHostProfile(profileId, label)
        }
    }

    fun removeHostProfile(profileId: String) {
        viewModelScope.launch {
            repository.removeHostProfile(profileId)
        }
    }

    fun selectConnectionProfile(
        profile: ConnectionProfile,
        onSwitched: () -> Unit = {},
    ) {
        viewModelScope.launch {
            val current = settingsStore.settings.first()
            val activeHost = hostProfiles.value.firstOrNull { it.id == connection.value.activeProfileId }
            when (profile) {
                ConnectionProfile.LAN -> {
                    _profileError.value = null
                    settingsStore.setActiveProfile(ConnectionProfile.LAN)
                    if (activeHost != null) {
                        repository.updateProfileEndpoints(activeHost.id, useRemoteEndpoint = false)
                    } else {
                        val targetUrl = current.lanUrl.ifBlank { ConnectionConfig.DEFAULT_BRIDGE_URL }
                        repository.switchBaseUrl(targetUrl)
                    }
                    onSwitched()
                }

                ConnectionProfile.REMOTE -> {
                    val candidateRemote = activeHost?.remoteUrl?.takeIf { it.isNotBlank() } ?: current.remoteUrl
                    val validated = validateRemoteHttpsUrl(candidateRemote)
                    validated.fold(
                        onSuccess = { normalized ->
                            _profileError.value = null
                            settingsStore.setRemoteUrl(normalized)
                            settingsStore.setActiveProfile(ConnectionProfile.REMOTE)
                            if (activeHost != null) {
                                repository.updateProfileEndpoints(
                                    profileId = activeHost.id,
                                    remoteUrl = normalized,
                                    useRemoteEndpoint = true,
                                )
                            } else {
                                repository.switchBaseUrl(normalized)
                            }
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
                    val activeHost = hostProfiles.value.firstOrNull { it.id == connection.value.activeProfileId }
                    if (activeHost != null) {
                        repository.updateProfileEndpoints(
                            profileId = activeHost.id,
                            remoteUrl = normalized,
                        )
                    } else if (settingsStore.settings.first().activeProfile == ConnectionProfile.REMOTE) {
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
        const val APPEARANCE_DEBOUNCE_MS = 120L
    }
}
