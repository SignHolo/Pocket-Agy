package com.pocketagy.app.ui.drawer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pocketagy.app.ui.common.HapticCue
import com.pocketagy.app.ui.common.formatRelativeTime
import com.pocketagy.app.ui.common.performPocketHaptic
import com.pocketagy.app.ui.theme.StatusWarning

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectActionsSheet(
    group: DrawerProjectGroup,
    nowMillis: Long,
    onDismiss: () -> Unit,
    onAction: (ProjectAction) -> Unit,
) {
    val view = LocalView.current
    val chatCountLabel = when (val count = group.conversations.size) {
        0 -> "No chats yet"
        1 -> "1 chat"
        else -> "$count chats"
    }
    val relativeActivity = formatRelativeTime(group.latestActivityIso, nowMillis)
    val subtitle = if (relativeActivity.isNotEmpty()) {
        "$chatCountLabel · Active $relativeActivity ago"
    } else {
        chatCountLabel
    }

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
            Row(
                modifier = Modifier.padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Folder,
                    contentDescription = null,
                    tint = when {
                        group.pinned -> MaterialTheme.colorScheme.primary
                        group.starred -> StatusWarning
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = group.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Spacer(modifier = Modifier.height(6.dp))

            ProjectSheetActionRow(
                icon = Icons.Rounded.Add,
                label = "New conversation in ${group.name}",
                tint = MaterialTheme.colorScheme.primary,
                onClick = {
                    view.performPocketHaptic(HapticCue.TICK)
                    onAction(ProjectAction.NEW_CHAT)
                    onDismiss()
                },
            )

            if (!group.isVirtual) {
                ProjectSheetActionRow(
                    icon = Icons.Rounded.PushPin,
                    label = if (group.pinned) "Unpin project" else "Pin project to top",
                    tint = if (group.pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    onClick = {
                        view.performPocketHaptic(HapticCue.TICK)
                        onAction(if (group.pinned) ProjectAction.UNPIN else ProjectAction.PIN)
                        onDismiss()
                    },
                )

                ProjectSheetActionRow(
                    icon = if (group.starred) Icons.Rounded.StarBorder else Icons.Rounded.Star,
                    label = if (group.starred) "Remove star" else "Star project",
                    tint = if (group.starred) MaterialTheme.colorScheme.onSurface else StatusWarning,
                    onClick = {
                        view.performPocketHaptic(HapticCue.TICK)
                        onAction(if (group.starred) ProjectAction.UNSTAR else ProjectAction.STAR)
                        onDismiss()
                    },
                )
            }
        }
    }
}

@Composable
private fun ProjectSheetActionRow(
    icon: ImageVector,
    label: String,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
