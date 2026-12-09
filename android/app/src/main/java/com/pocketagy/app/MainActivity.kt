package com.pocketagy.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketagy.app.ui.navigation.PocketAgyRoot
import com.pocketagy.app.ui.theme.PocketAgyTheme
import com.pocketagy.app.ui.theme.ThemeMode
import com.pocketagy.app.ui.viewmodel.SettingsViewModel
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private var pendingDeepLink by mutableStateOf<Pair<String, String>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        if (savedInstanceState == null) {
            pendingDeepLink = extractPairingDeepLink(intent)
        }

        setContent {
            val settingsViewModel: SettingsViewModel = hiltViewModel()
            val settings by settingsViewModel.settings.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val isDarkTheme = when (settings.themeMode) {
                ThemeMode.OBSIDIAN, ThemeMode.OLED -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> systemDark
            }

            LaunchedEffect(isDarkTheme) {
                val barStyle = if (isDarkTheme) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
            }

            PocketAgyTheme(
                themeMode = settings.themeMode,
                dynamicColor = settings.dynamicColor,
                appearance = settings.appearance,
            ) {
                PocketAgyRoot(
                    pendingDeepLink = pendingDeepLink,
                    onDeepLinkConsumed = { pendingDeepLink = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractPairingDeepLink(intent)?.let { pair ->
            pendingDeepLink = pair
        }
    }

    private fun extractPairingDeepLink(intent: Intent?): Pair<String, String>? {
        if (intent?.action != Intent.ACTION_VIEW) return null
        val uri = intent.data ?: return null
        if (!uri.scheme.equals("pocketagy", ignoreCase = true)) return null
        if (!uri.host.equals("pair", ignoreCase = true)) return null

        val host = uri.getQueryParameter("host")?.trim().orEmpty()
        val pin = uri.getQueryParameter("pin")?.trim().orEmpty()
        if (host.isBlank() && pin.isBlank()) return null
        return host to pin
    }
}
