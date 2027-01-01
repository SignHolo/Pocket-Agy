package com.pocketagy.app.core.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pocketagy.app.core.model.ConnectionConfig
import com.pocketagy.app.core.model.PermissionMode
import com.pocketagy.app.core.network.ConnectionProfile
import com.pocketagy.app.ui.theme.AccentPreset
import com.pocketagy.app.ui.theme.AppFontFamily
import com.pocketagy.app.ui.theme.AppearanceConfig
import com.pocketagy.app.ui.theme.BubbleStyle
import com.pocketagy.app.ui.theme.CodeThemePreset
import com.pocketagy.app.ui.theme.MessageDensity
import com.pocketagy.app.ui.theme.ThemeMode
import com.pocketagy.app.ui.theme.WallpaperKind
import com.pocketagy.app.ui.theme.WallpaperPreset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "pocket_agy_settings",
)

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.OBSIDIAN,
    val dynamicColor: Boolean = false,
    val appearance: AppearanceConfig = AppearanceConfig.Default,
    val selectedModelId: String? = null,
    val effort: String? = null,
    val backgroundMonitorEnabled: Boolean = false,
    val scrollToOpenKeyboard: Boolean = false,
    val defaultPermissionMode: PermissionMode = PermissionMode.REQUEST_REVIEW,
    val lanUrl: String = ConnectionConfig.DEFAULT_BRIDGE_URL,
    val remoteUrl: String = "",
    val activeProfile: ConnectionProfile = ConnectionProfile.LAN,
)

/**
 * Persists user appearance, composer, and connection profile preferences in DataStore Preferences.
 */
class SettingsStore(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _isHydrated = MutableStateFlow(false)
    val isHydrated: StateFlow<Boolean> = _isHydrated.asStateFlow()

    val settings: SharedFlow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        val rawTheme = prefs[KEY_THEME_MODE]
        val themeMode = rawTheme?.let { name ->
            ThemeMode.entries.firstOrNull { it.name == name }
        } ?: ThemeMode.OBSIDIAN

        val rawProfile = prefs[KEY_ACTIVE_PROFILE]
        val activeProfile = rawProfile?.let { name ->
            ConnectionProfile.entries.firstOrNull { it.name == name }
        } ?: ConnectionProfile.LAN

        val defaults = AppearanceConfig.Default
        val appearance = AppearanceConfig(
            wallpaperKind = prefs[KEY_WALLPAPER_KIND]?.let { name ->
                WallpaperKind.entries.firstOrNull { it.name == name }
            } ?: defaults.wallpaperKind,
            wallpaperPreset = WallpaperPreset.fromId(prefs[KEY_WALLPAPER_PRESET]),
            customWallpaperPath = prefs[KEY_CUSTOM_WALLPAPER_PATH]?.takeIf { it.isNotBlank() },
            wallpaperBlurDp = prefs[KEY_WALLPAPER_BLUR] ?: defaults.wallpaperBlurDp,
            wallpaperBrightness = prefs[KEY_WALLPAPER_BRIGHTNESS] ?: defaults.wallpaperBrightness,
            accentPreset = prefs[KEY_ACCENT_PRESET]?.let { name ->
                AccentPreset.entries.firstOrNull { it.name == name }
            } ?: defaults.accentPreset,
            bubbleStyle = prefs[KEY_BUBBLE_STYLE]?.let { name ->
                BubbleStyle.entries.firstOrNull { it.name == name }
            } ?: defaults.bubbleStyle,
            bubbleOpacity = prefs[KEY_BUBBLE_OPACITY] ?: defaults.bubbleOpacity,
            bubbleCornerRadiusDp = prefs[KEY_BUBBLE_RADIUS] ?: defaults.bubbleCornerRadiusDp,
            assistantBubbleEnabled = prefs[KEY_ASSISTANT_BUBBLE] ?: defaults.assistantBubbleEnabled,
            messageDensity = prefs[KEY_MESSAGE_DENSITY]?.let { name ->
                MessageDensity.entries.firstOrNull { it.name == name }
            } ?: defaults.messageDensity,
            fontFamily = prefs[KEY_FONT_FAMILY]?.let { name ->
                AppFontFamily.entries.firstOrNull { it.name == name }
            } ?: defaults.fontFamily,
            fontScale = prefs[KEY_FONT_SCALE] ?: defaults.fontScale,
            lineHeightMultiplier = prefs[KEY_LINE_HEIGHT] ?: defaults.lineHeightMultiplier,
            codeTheme = prefs[KEY_CODE_THEME]?.let { name ->
                CodeThemePreset.entries.firstOrNull { it.name == name }
            } ?: defaults.codeTheme,
            showCodeLineNumbers = prefs[KEY_CODE_LINE_NUMBERS] ?: defaults.showCodeLineNumbers,
            wrapCodeLines = prefs[KEY_CODE_WRAP] ?: defaults.wrapCodeLines,
        ).normalized()

        AppSettings(
            themeMode = themeMode,
            dynamicColor = prefs[KEY_DYNAMIC_COLOR] ?: false,
            appearance = appearance,
            selectedModelId = prefs[KEY_SELECTED_MODEL_ID],
            effort = prefs[KEY_EFFORT],
            backgroundMonitorEnabled = prefs[KEY_BACKGROUND_MONITOR] ?: false,
            scrollToOpenKeyboard = prefs[KEY_SCROLL_TO_OPEN_KEYBOARD] ?: false,
            defaultPermissionMode = PermissionMode.fromWireValue(prefs[KEY_DEFAULT_PERMISSION_MODE]),
            lanUrl = prefs[KEY_LAN_URL]?.takeIf { it.isNotBlank() } ?: ConnectionConfig.DEFAULT_BRIDGE_URL,
            remoteUrl = prefs[KEY_REMOTE_URL] ?: "",
            activeProfile = activeProfile,
        )
    }
        .distinctUntilChanged()
        .onEach { _isHydrated.value = true }
        .flowOn(Dispatchers.IO)
        .shareIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            replay = 1,
        )

    val cachedModelsJson: Flow<String?> = context.settingsDataStore.data
        .map { prefs -> prefs[KEY_CACHED_MODELS_JSON] }
        .distinctUntilChanged()
        .flowOn(Dispatchers.IO)

    fun currentSettingsOrNull(): AppSettings? = settings.replayCache.firstOrNull()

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

    suspend fun updateAppearance(config: AppearanceConfig) {
        val normalized = config.normalized()
        context.settingsDataStore.edit { prefs ->
            prefs[KEY_WALLPAPER_KIND] = normalized.wallpaperKind.name
            prefs[KEY_WALLPAPER_PRESET] = normalized.wallpaperPreset.id
            if (normalized.customWallpaperPath.isNullOrBlank()) {
                prefs.remove(KEY_CUSTOM_WALLPAPER_PATH)
            } else {
                prefs[KEY_CUSTOM_WALLPAPER_PATH] = normalized.customWallpaperPath
            }
            prefs[KEY_WALLPAPER_BLUR] = normalized.wallpaperBlurDp
            prefs[KEY_WALLPAPER_BRIGHTNESS] = normalized.wallpaperBrightness
            prefs[KEY_ACCENT_PRESET] = normalized.accentPreset.name
            prefs[KEY_BUBBLE_STYLE] = normalized.bubbleStyle.name
            prefs[KEY_BUBBLE_OPACITY] = normalized.bubbleOpacity
            prefs[KEY_BUBBLE_RADIUS] = normalized.bubbleCornerRadiusDp
            prefs[KEY_ASSISTANT_BUBBLE] = normalized.assistantBubbleEnabled
            prefs[KEY_MESSAGE_DENSITY] = normalized.messageDensity.name
            prefs[KEY_FONT_FAMILY] = normalized.fontFamily.name
            prefs[KEY_FONT_SCALE] = normalized.fontScale
            prefs[KEY_LINE_HEIGHT] = normalized.lineHeightMultiplier
            prefs[KEY_CODE_THEME] = normalized.codeTheme.name
            prefs[KEY_CODE_LINE_NUMBERS] = normalized.showCodeLineNumbers
            prefs[KEY_CODE_WRAP] = normalized.wrapCodeLines
        }
    }

    suspend fun resetAppearance() {
        updateAppearance(AppearanceConfig.Default)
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

    suspend fun setScrollToOpenKeyboard(enabled: Boolean) {
        context.settingsDataStore.edit { prefs ->
            prefs[KEY_SCROLL_TO_OPEN_KEYBOARD] = enabled
        }
    }

    suspend fun setDefaultPermissionMode(mode: PermissionMode) {
        context.settingsDataStore.edit { prefs ->
            prefs[KEY_DEFAULT_PERMISSION_MODE] = mode.wireValue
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

    suspend fun setCachedModelsJson(rawJson: String?) {
        context.settingsDataStore.edit { prefs ->
            if (rawJson.isNullOrBlank()) {
                prefs.remove(KEY_CACHED_MODELS_JSON)
            } else {
                prefs[KEY_CACHED_MODELS_JSON] = rawJson
            }
        }
    }

    private companion object {
        val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        val KEY_DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val KEY_SELECTED_MODEL_ID = stringPreferencesKey("selected_model_id")
        val KEY_EFFORT = stringPreferencesKey("effort")
        val KEY_BACKGROUND_MONITOR = booleanPreferencesKey("background_monitor_enabled")
        val KEY_SCROLL_TO_OPEN_KEYBOARD = booleanPreferencesKey("scroll_to_open_keyboard")
        val KEY_DEFAULT_PERMISSION_MODE = stringPreferencesKey("default_permission_mode")
        val KEY_LAN_URL = stringPreferencesKey("lan_url")
        val KEY_REMOTE_URL = stringPreferencesKey("remote_url")
        val KEY_ACTIVE_PROFILE = stringPreferencesKey("active_profile")
        val KEY_CACHED_MODELS_JSON = stringPreferencesKey("cached_models_json")

        // Appearance Studio keys
        val KEY_WALLPAPER_KIND = stringPreferencesKey("appearance_wallpaper_kind")
        val KEY_WALLPAPER_PRESET = stringPreferencesKey("appearance_wallpaper_preset")
        val KEY_CUSTOM_WALLPAPER_PATH = stringPreferencesKey("appearance_custom_wallpaper_path")
        val KEY_WALLPAPER_BLUR = floatPreferencesKey("appearance_wallpaper_blur")
        val KEY_WALLPAPER_BRIGHTNESS = floatPreferencesKey("appearance_wallpaper_brightness")
        val KEY_ACCENT_PRESET = stringPreferencesKey("appearance_accent_preset")
        val KEY_BUBBLE_STYLE = stringPreferencesKey("appearance_bubble_style")
        val KEY_BUBBLE_OPACITY = floatPreferencesKey("appearance_bubble_opacity")
        val KEY_BUBBLE_RADIUS = floatPreferencesKey("appearance_bubble_radius")
        val KEY_ASSISTANT_BUBBLE = booleanPreferencesKey("appearance_assistant_bubble")
        val KEY_MESSAGE_DENSITY = stringPreferencesKey("appearance_message_density")
        val KEY_FONT_FAMILY = stringPreferencesKey("appearance_font_family")
        val KEY_FONT_SCALE = floatPreferencesKey("appearance_font_scale")
        val KEY_LINE_HEIGHT = floatPreferencesKey("appearance_line_height")
        val KEY_CODE_THEME = stringPreferencesKey("appearance_code_theme")
        val KEY_CODE_LINE_NUMBERS = booleanPreferencesKey("appearance_code_line_numbers")
        val KEY_CODE_WRAP = booleanPreferencesKey("appearance_code_wrap")
    }
}
