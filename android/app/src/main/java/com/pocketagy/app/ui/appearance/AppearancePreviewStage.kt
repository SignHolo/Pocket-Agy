package com.pocketagy.app.ui.appearance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.pocketagy.app.core.model.TranscriptStep
import com.pocketagy.app.ui.chat.components.TranscriptStepItem
import com.pocketagy.app.ui.components.WallpaperBackdrop
import com.pocketagy.app.ui.theme.AppearanceConfig
import com.pocketagy.app.ui.theme.PocketAgyTheme
import com.pocketagy.app.ui.theme.ThemeMode

private val PreviewUserStep = TranscriptStep(
    stepIndex = 0,
    role = "user",
    type = "message",
    status = "completed",
    createdAt = "2026-01-01T00:00:00Z",
    content = "Polish the reconnect loop and summarize the key changes.",
)

private val PreviewAssistantStep = TranscriptStep(
    stepIndex = 1,
    role = "assistant",
    type = "message",
    status = "completed",
    createdAt = "2026-01-01T00:00:02Z",
    content = """
        ## Reconnect Policy Updated

        > [!TIP]
        > Exponential backoff caps at **12s** with jitter for smoother LAN recovery.

        - [x] Clamp retry delay cleanly
        - [ ] Add latency telemetry hook

        | Stage | Delay | State |
        | :--- | :---: | ---: |
        | Initial | 500ms | Ready |
        | Backoff | 1.5s | Active |

        ```kotlin
        @Composable
        fun ReconnectPill(delayMs: Long = 1500L) {
            // Live syntax theme preview
            val status = "Retry in ${'$'}{delayMs}ms"
        }
        ```
    """.trimIndent(),
)

/**
 * Interactive scrollable live preview stage rendering the exact production WallpaperBackdrop,
 * TranscriptStepItem, MarkdownText, and CodeBlockCard with the user's current AppearanceConfig.
 */
@Composable
fun AppearancePreviewStage(
    themeMode: ThemeMode,
    dynamicColor: Boolean,
    appearance: AppearanceConfig,
    modifier: Modifier = Modifier,
) {
    val scrollState = rememberScrollState()
    val steps = remember { listOf(PreviewUserStep, PreviewAssistantStep) }

    PocketAgyTheme(
        themeMode = themeMode,
        dynamicColor = dynamicColor,
        appearance = appearance,
    ) {
        val frameShape = RoundedCornerShape(20.dp)
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(252.dp)
                .clip(frameShape)
                .border(1.dp, MaterialTheme.colorScheme.outline, frameShape),
        ) {
            WallpaperBackdrop(
                appearance = appearance,
                modifier = Modifier.fillMaxSize(),
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(start = 14.dp, end = 14.dp, top = 44.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(appearance.messageDensity.stepSpacingDp.dp),
            ) {
                steps.forEach { step ->
                    TranscriptStepItem(
                        step = step,
                        isStreaming = false,
                        onOpenArtifact = {},
                    )
                }
            }

            // Compact live badge in top-start corner
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.82f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(12.dp),
                    )
                    Text(
                        text = "Live Preview · Scroll",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            // Subtle accent pill indicator in bottom-end showing active composer feel
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(10.dp)
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}
