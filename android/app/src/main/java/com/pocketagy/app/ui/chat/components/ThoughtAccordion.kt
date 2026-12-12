package com.pocketagy.app.ui.chat.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.pocketagy.app.ui.common.HapticCue
import com.pocketagy.app.ui.common.performPocketHaptic
import kotlinx.coroutines.delay

@Composable
fun ThoughtAccordion(
    thinking: String,
    isStreaming: Boolean,
    isActivelyThinking: Boolean = isStreaming,
    stepKey: String = "",
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    var userToggled by rememberSaveable(stepKey) { mutableStateOf(false) }
    var expanded by rememberSaveable(stepKey) { mutableStateOf(isActivelyThinking) }
    var elapsedSeconds by rememberSaveable(stepKey) { mutableIntStateOf(0) }

    // Auto-expand while actively thinking, auto-collapse the instant prose/tools begin
    LaunchedEffect(isActivelyThinking) {
        if (!userToggled) {
            expanded = isActivelyThinking
        }
    }

    // Live elapsed timer while actively thinking
    LaunchedEffect(isActivelyThinking) {
        if (isActivelyThinking) {
            while (true) {
                delay(1_000L)
                elapsedSeconds += 1
            }
        }
    }

    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "thoughtChevronRotation",
    )

    val labelText = when {
        isActivelyThinking && elapsedSeconds > 0 -> "Thinking… ${elapsedSeconds}s"
        isActivelyThinking -> "Thinking…"
        elapsedSeconds > 0 -> "Thought for ${elapsedSeconds}s"
        else -> "Thought process"
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (expanded) {
            MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)
        } else {
            MaterialTheme.colorScheme.surface.copy(alpha = 0.55f)
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (isActivelyThinking) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
            } else {
                MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)
            },
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable {
                        userToggled = true
                        expanded = !expanded
                        view.performPocketHaptic(HapticCue.TICK)
                    }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThinkingIcon(isActivelyThinking = isActivelyThinking)
                Text(
                    text = labelText,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFeatureSettings = "tnum",
                    ),
                    color = if (isActivelyThinking) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Spacer(modifier = Modifier.weight(1f))
                Icon(
                    imageVector = Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Collapse thought process" else "Expand thought process",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(18.dp)
                        .rotate(chevronRotation),
                )
            }

            AnimatedVisibility(visible = expanded) {
                val scrollState = rememberScrollState()
                LaunchedEffect(thinking.length, isActivelyThinking) {
                    if (isActivelyThinking && scrollState.maxValue > 0) {
                        scrollState.scrollTo(scrollState.maxValue)
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (isActivelyThinking) {
                                Modifier.heightIn(max = 220.dp)
                            } else {
                                Modifier.heightIn(max = 420.dp)
                            },
                        )
                        .verticalScroll(scrollState)
                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                ) {
                    Text(
                        text = thinking.trim(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun ThinkingIcon(isActivelyThinking: Boolean) {
    val pulseModifier = if (isActivelyThinking) {
        val transition = rememberInfiniteTransition(label = "thinkingPulse")
        val alpha by transition.animateFloat(
            initialValue = 0.45f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 850),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "thinkingIconAlpha",
        )
        Modifier.graphicsLayer { this.alpha = alpha }
    } else {
        Modifier
    }

    Icon(
        imageVector = Icons.Rounded.Psychology,
        contentDescription = null,
        tint = if (isActivelyThinking) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        modifier = Modifier
            .size(16.dp)
            .then(pulseModifier),
    )
}
