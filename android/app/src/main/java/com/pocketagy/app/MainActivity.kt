package com.pocketagy.app

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.pocketagy.app.ui.navigation.PocketAgyRoot
import com.pocketagy.app.ui.theme.PocketAgyTheme
import com.pocketagy.app.ui.theme.ThemeMode
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        setContent {
            var themeMode by rememberSaveable { mutableStateOf(ThemeMode.OBSIDIAN) }
            var dynamicColor by rememberSaveable { mutableStateOf(false) }

            PocketAgyTheme(
                themeMode = themeMode,
                dynamicColor = dynamicColor,
            ) {
                PocketAgyRoot(
                    themeMode = themeMode,
                    dynamicColor = dynamicColor,
                    onThemeModeChange = { themeMode = it },
                    onDynamicColorChange = { dynamicColor = it },
                )
            }
        }
    }
}
