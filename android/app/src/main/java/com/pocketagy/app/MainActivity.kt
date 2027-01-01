package com.pocketagy.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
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
import com.pocketagy.app.core.akagi.AkagiTimerEngine
import com.pocketagy.app.core.monitor.AgentMonitorService
import com.pocketagy.app.core.storage.ConnectionStore
import com.pocketagy.app.core.storage.SettingsStore
import com.pocketagy.app.ui.navigation.PocketAgyRoot
import com.pocketagy.app.ui.theme.PocketAgyTheme
import com.pocketagy.app.ui.theme.ThemeMode
import com.pocketagy.app.ui.viewmodel.SettingsViewModel
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var settingsStore: SettingsStore

    @Inject
    lateinit var connectionStore: ConnectionStore

    @Inject
    lateinit var akagiTimerEngine: AkagiTimerEngine

    private var pendingDeepLink by mutableStateOf<Pair<String, String>?>(null)
    private var pendingConversationId by mutableStateOf<String?>(null)
    private var pendingOpenTimers by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        akagiTimerEngine.start()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        if (savedInstanceState == null) {
            pendingDeepLink = extractPairingDeepLink(intent)
            pendingConversationId = extractConversationDeepLink(intent)
            pendingOpenTimers = extractOpenTimersIntent(intent)
        }

        // Hold first draw briefly (<= 300ms cap) until theme & pairing preferences hydrate
        // so light-theme or unpaired users never see a dark/empty-chat flash on cold launch.
        val contentView: View = findViewById(android.R.id.content)
        val deadlineMs = SystemClock.uptimeMillis() + FIRST_DRAW_HOLD_CAP_MS
        contentView.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    val ready = (settingsStore.isHydrated.value && connectionStore.isHydrated.value) ||
                        SystemClock.uptimeMillis() >= deadlineMs
                    if (ready) {
                        contentView.viewTreeObserver.removeOnPreDrawListener(this)
                    }
                    return ready
                }
            },
        )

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
                    pendingConversationId = pendingConversationId,
                    onConversationDeepLinkConsumed = { pendingConversationId = null },
                    pendingOpenTimers = pendingOpenTimers,
                    onOpenTimersConsumed = { pendingOpenTimers = false },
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
        extractConversationDeepLink(intent)?.let { convId ->
            pendingConversationId = convId
        }
        if (extractOpenTimersIntent(intent)) {
            pendingOpenTimers = true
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

    private fun extractConversationDeepLink(intent: Intent?): String? =
        intent?.getStringExtra(AgentMonitorService.EXTRA_CONVERSATION_ID)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    private fun extractOpenTimersIntent(intent: Intent?): Boolean =
        intent?.getBooleanExtra(AkagiTimerEngine.EXTRA_OPEN_TIMERS, false) == true

    private companion object {
        const val FIRST_DRAW_HOLD_CAP_MS = 300L
    }
}
