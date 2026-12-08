package com.pocketagy.app.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketagy.app.core.model.ConnectionConfig
import com.pocketagy.app.core.storage.AppSettings
import com.pocketagy.app.core.storage.SettingsStore
import com.pocketagy.app.data.PocketAgyRepository
import com.pocketagy.app.ui.theme.ThemeMode
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsStore: SettingsStore,
    private val repository: PocketAgyRepository,
) : ViewModel() {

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

    fun unpair() {
        viewModelScope.launch {
            repository.logout()
        }
    }

    private companion object {
        const val REDACTED_TOKEN = "__redacted__"
    }
}
