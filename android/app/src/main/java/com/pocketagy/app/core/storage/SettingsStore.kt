package com.pocketagy.app.core.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pocketagy.app.core.model.ConnectionConfig
import com.pocketagy.app.core.network.ConnectionProfile
import com.pocketagy.app.ui.theme.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "pocket_agy_settings",
)

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.OBSIDIAN,
    val dynamicColor: Boolean = false,
    val selectedModelId: String? = null,
    val effort: String? = null,
    val backgroundMonitorEnabled: Boolean = false,
    val lanUrl: String = ConnectionConfig.DEFAULT_BRIDGE_URL,
    val remoteUrl: String = "",
    val activeProfile: ConnectionProfile = ConnectionProfile.LAN,
)

/**
 * Persists user appearance, composer, and connection profile preferences in DataStore Preferences.
 */
class SettingsStore(private val context: Context) {

    val settings: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        val rawTheme = prefs[KEY_THEME_MODE]
        val themeMode = rawTheme?.let { name ->
            ThemeMode.entries.firstOrNull { it.name == name }
        } ?: ThemeMode.OBSIDIAN

        val rawProfile = prefs[KEY_ACTIVE_PROFILE]
        val activeProfile = rawProfile?.let { name ->
            ConnectionProfile.entries.firstOrNull { it.name == name }
        } ?: ConnectionProfile.LAN

        AppSettings(
            themeMode = themeMode,
            dynamicColor = prefs[KEY_DYNAMIC_COLOR] ?: false,
            selectedModelId = prefs[KEY_SELECTED_MODEL_ID],
            effort = prefs[KEY_EFFORT],
            backgroundMonitorEnabled = prefs[KEY_BACKGROUND_MONITOR] ?: false,
            lanUrl = prefs[KEY_LAN_URL]?.takeIf { it.isNotBlank() } ?: ConnectionConfig.DEFAULT_BRIDGE_URL,
            remoteUrl = prefs[KEY_REMOTE_URL] ?: "",
            activeProfile = activeProfile,
        )
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.settingsDataStore.edit { prefs ->
            prefs[KEY_THEME_MODE] = mode.name
        }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        context.settingsDataStore.edit { prefs ->
            prefs[KEY_DYNAMIC_COLOR] = enabled
        }
    }

    suspend fun setSelectedModelId(modelId: String?) {
        context.settingsDataStore.edit { prefs ->
            if (modelId.isNullOrBlank()) {
                prefs.remove(KEY_SELECTED_MODEL_ID)
            } else {
                prefs[KEY_SELECTED_MODEL_ID] = modelId
            }
        }
    }

    suspend fun setEffort(effort: String?) {
        context.settingsDataStore.edit { prefs ->
            if (effort.isNullOrBlank()) {
                prefs.remove(KEY_EFFORT)
            } else {
                prefs[KEY_EFFORT] = effort
            }
        }
    }

    suspend fun setBackgroundMonitorEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { prefs ->
            prefs[KEY_BACKGROUND_MONITOR] = enabled
        }
    }

    suspend fun setLanUrl(url: String) {
        context.settingsDataStore.edit { prefs ->
            val cleaned = url.trim().trimEnd('/')
            if (cleaned.isBlank()) {
                prefs.remove(KEY_LAN_URL)
            } else {
                prefs[KEY_LAN_URL] = cleaned
            }
        }
    }

    suspend fun setRemoteUrl(url: String) {
        context.settingsDataStore.edit { prefs ->
            val cleaned = url.trim().trimEnd('/')
            if (cleaned.isBlank()) {
                prefs.remove(KEY_REMOTE_URL)
            } else {
                prefs[KEY_REMOTE_URL] = cleaned
            }
        }
    }

    suspend fun setActiveProfile(profile: ConnectionProfile) {
        context.settingsDataStore.edit { prefs ->
            prefs[KEY_ACTIVE_PROFILE] = profile.name
        }
    }

    private companion object {
        val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        val KEY_DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val KEY_SELECTED_MODEL_ID = stringPreferencesKey("selected_model_id")
        val KEY_EFFORT = stringPreferencesKey("effort")
        val KEY_BACKGROUND_MONITOR = booleanPreferencesKey("background_monitor_enabled")
        val KEY_LAN_URL = stringPreferencesKey("lan_url")
        val KEY_REMOTE_URL = stringPreferencesKey("remote_url")
        val KEY_ACTIVE_PROFILE = stringPreferencesKey("active_profile")
    }
}
