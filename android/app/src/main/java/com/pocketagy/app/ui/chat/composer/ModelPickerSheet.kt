package com.pocketagy.app.ui.chat.composer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pocketagy.app.core.model.EngineKind
import com.pocketagy.app.ui.common.HapticCue
import com.pocketagy.app.ui.common.performPocketHaptic

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ModelPickerSheet(
    models: List<ModelChoice>,
    selectedModelId: String?,
    effort: EffortLevel?,
    onSelectModel: (ModelChoice?) -> Unit,
    onSelectEffort: (EffortLevel?) -> Unit,
    onDismiss: () -> Unit,
    engine: EngineKind = EngineKind.LIVE_AGY2,
    isRefreshingModels: Boolean = false,
    onRefreshModels: (Boolean) -> Unit = {},
) {
    val view = LocalView.current

    // Auto-sync live account models when opened if list is currently empty
    LaunchedEffect(Unit) {
        if (models.isEmpty() && !isRefreshingModels) {
            onRefreshModels(false)
        }
    }

    val visibleModels = remember(models, engine) {
        val filtered = models.filter { choice ->
            when (engine) {
                EngineKind.LIVE_AGY2 -> choice.availableOnLiveAgy2
                EngineKind.ACP -> choice.availableOnAcp
            }
        }
        filtered.ifEmpty { models }
    }

    val sections = remember(visibleModels) {
        ModelDisplayFormatter.groupModelsForPicker(visibleModels)
    }

    val selectedChoice = remember(visibleModels, selectedModelId) {
        visibleModels.firstOrNull { it.id.equals(selectedModelId, ignoreCase = true) }
    }

    // Only show a standalone Thinking Effort bar when on ACP and the selected option does not
    // already carry an account-provided effort variant (e.g. Auto or non-tiered model).
    val showStandaloneEffort = engine == EngineKind.ACP &&
        (selectedChoice == null || selectedChoice.resolvedEffort == null)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
        ) {
            // Header with live Agy account sync indicator & manual refresh
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Model",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = when {
                            isRefreshingModels -> "Syncing with your Agy account…"
                            visibleModels.isNotEmpty() -> "Synced with Agy account · ${visibleModels.size} available"
                            else -> "Connect host to sync Agy account models"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                IconButton(
                    onClick = {
                        view.performPocketHaptic(HapticCue.TICK)
                        onRefreshModels(true)
                    },
                    enabled = !isRefreshingModels,
                    modifier = Modifier.size(36.dp),
                ) {
                    if (isRefreshingModels) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Sync models with Agy account",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "model_auto", contentType = "auto") {
                    AutoModelRow(
                        selected = selectedModelId == null,
                        onClick = {
                            view.performPocketHaptic(HapticCue.TICK)
                            onSelectModel(null)
                            onDismiss()
                        },
                    )
                }

                if (sections.isEmpty()) {
                    item(key = "models_empty", contentType = "empty") {
                        Text(
                            text = if (isRefreshingModels) {
                                "Fetching models available on your Antigravity account…"
                            } else {
                                "No host models synced yet. Tap refresh above to sync with your Agy account."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 14.dp),
                        )
                    }
                } else {
                    sections.forEachIndexed { sectionIndex, section ->
                        if (!section.providerLabel.isNullOrBlank()) {
                            item(
                                key = "provider_${section.providerLabel}_$sectionIndex",
                                contentType = "provider_header",
                            ) {
                                Text(
                                    text = section.providerLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(
                                        start = 6.dp,
                                        end = 6.dp,
                                        top = if (sectionIndex == 0) 4.dp else 8.dp,
                                        bottom = 2.dp,
                                    ),
                                )
                            }
                        }

                        items(
                            items = section.families,
                            key = { "family_${it.familyName}" },
                            contentType = { if (it.hasEffortVariants) "family_group" else "single_model" },
                        ) { family ->
                            if (family.hasEffortVariants) {
                                ModelFamilyCard(
                                    family = family,
                                    selectedModelId = selectedModelId,
                                    onSelectVariant = { variant ->
                                        view.performPocketHaptic(HapticCue.TICK)
                                        onSelectModel(variant)
                                        onDismiss()
                                    },
                                )
                            } else {
                                val single = family.variants.first()
                                SingleModelRow(
                                    title = single.resolvedDisplayName,
                                    selected = selectedModelId.equals(single.id, ignoreCase = true),
                                    onClick = {
                                        view.performPocketHaptic(HapticCue.TICK)
                                        onSelectModel(single)
                                        onDismiss()
                                    },
                                )
                            }
                        }
                    }
                }
            }

            if (showStandaloneEffort) {
                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = "Thinking Effort (ACP)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                Spacer(modifier = Modifier.height(6.dp))

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = effort == null,
                        onClick = {
                            view.performPocketHaptic(HapticCue.TICK)
                            onSelectEffort(null)
                        },
                        label = { Text("Default") },
                    )
                    listOf(
                        EffortLevel.LOW,
                        EffortLevel.MEDIUM,
                        EffortLevel.HIGH,
                        EffortLevel.XHIGH,
                    ).forEach { level ->
                        FilterChip(
                            selected = effort == level,
                            onClick = {
                                view.performPocketHaptic(HapticCue.TICK)
                                onSelectEffort(level)
                            },
                            label = { Text(level.label) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AutoModelRow(
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.outline.copy(alpha = 0.65f)
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Auto",
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Uses your Antigravity host default",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun ModelFamilyCard(
    family: ModelFamilyGroup,
    selectedModelId: String?,
    onSelectVariant: (ModelChoice) -> Unit,
) {
    val activeVariant = remember(family, selectedModelId) {
        family.variants.firstOrNull { it.id.equals(selectedModelId, ignoreCase = true) }
    }
    val isFamilySelected = activeVariant != null

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (isFamilySelected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (isFamilySelected) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
            } else {
                MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable {
                onSelectVariant(activeVariant ?: family.defaultVariant())
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = family.familyName,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = if (isFamilySelected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (isFamilySelected) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "Selected",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                family.variants.forEach { variant ->
                    val effortWire = variant.resolvedEffort.orEmpty()
                    val isVariantSelected = selectedModelId.equals(variant.id, ignoreCase = true)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(
                                if (isVariantSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.surface
                                },
                            )
                            .clickable { onSelectVariant(variant) }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = ModelDisplayFormatter.effortShortLabel(effortWire),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (isVariantSelected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = if (isVariantSelected) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SingleModelRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
            } else {
                MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
