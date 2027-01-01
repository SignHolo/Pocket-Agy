package com.pocketagy.app.ui.timers

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pocketagy.app.core.akagi.AkagiTimerLogic
import com.pocketagy.app.core.model.AkagiRoomInfo
import com.pocketagy.app.core.model.AkagiRoomsSnapshot
import com.pocketagy.app.core.model.AkagiTimer
import com.pocketagy.app.ui.theme.AcpBadgeAccent
import com.pocketagy.app.ui.theme.StatusBackgroundTask
import com.pocketagy.app.ui.theme.StatusError
import com.pocketagy.app.ui.theme.StatusRunning
import com.pocketagy.app.ui.theme.StatusWarning
import com.pocketagy.app.ui.viewmodel.AkagiTimersUiState
import kotlinx.coroutines.delay

/**
 * Durable timer inspection, rooms overview, and manual 1-click quota-cooldown recovery.
 * Respects Akagi's ownership: never auto-creates or re-arms timers on her behalf.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AkagiTimersScreen(
    state: AkagiTimersUiState,
    onRefresh: () -> Unit,
    onRecoverTimer: (String) -> Unit,
    onOpenRoom: (String) -> Unit,
    onMessageShown: () -> Unit,
    onBack: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(state.timers) {
        while (true) {
            nowMillis = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    LaunchedEffect(state.message) {
        val msg = state.message
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            onMessageShown()
        }
    }

    val roomNamesById = remember(state.rooms) {
        buildMap {
            for (room in state.rooms.rooms) {
                put(room.id, room.name)
                room.conversationId?.takeIf { it.isNotBlank() }?.let { put(it, room.name) }
            }
        }
    }
    val openResolvedRoom: (String) -> Unit = remember(state.rooms, onOpenRoom) {
        { rawRoomId -> onOpenRoom(state.rooms.resolveConversationId(rawRoomId)) }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                title = {
                    Column {
                        Text(
                            text = "Timers & Rooms",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = "Persistent phone store · Akagi owns schedules",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh, enabled = !state.isRefreshing) {
                        if (state.isRefreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Sync timers",
                            )
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. Interrupted by 5h Quota Cooldown -> Prominent Manual 1-Click Recover Section
            if (state.interruptedTimers.isNotEmpty()) {
                item(key = "hdr_interrupted") {
                    SectionTitle(
                        icon = Icons.Rounded.WarningAmber,
                        title = "Interrupted — Manual Recover (${state.interruptedTimers.size})",
                        tint = StatusWarning,
                    )
                }
                items(
                    items = state.interruptedTimers,
                    key = { "int:${it.id}" },
                ) { timer ->
                    InterruptedTimerRecoverCard(
                        timer = timer,
                        roomName = roomNamesById[timer.roomId] ?: timer.roomId.take(12),
                        nowMillis = nowMillis,
                        isRecovering = state.recoveringTimerId == timer.id,
                        onRecover = { onRecoverTimer(timer.id) },
                        onOpenRoom = { openResolvedRoom(timer.roomId) },
                    )
                }
            }

            // 2. Heartbeat Card
            item(key = "hdr_heartbeat") {
                SectionTitle(
                    icon = Icons.Rounded.Favorite,
                    title = "Heartbeat",
                    tint = AcpBadgeAccent,
                )
            }
            item(key = "heartbeat_card") {
                HeartbeatCard(
                    heartbeat = state.activeHeartbeat,
                    rooms = state.rooms,
                    roomNamesById = roomNamesById,
                    nowMillis = nowMillis,
                    onOpenRoom = openResolvedRoom,
                )
            }

            // 3. Pending Alarms
            item(key = "hdr_alarms") {
                SectionTitle(
                    icon = Icons.Rounded.Alarm,
                    title = "Pending Alarms (${state.pendingAlarms.size})",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            if (state.pendingAlarms.isEmpty()) {
                item(key = "empty_alarms") {
                    Text(
                        text = "No pending alarms armed right now.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(
                    items = state.pendingAlarms,
                    key = { "alarm:${it.id}" },
                ) { alarm ->
                    AlarmCard(
                        timer = alarm,
                        roomName = roomNamesById[alarm.roomId] ?: alarm.roomId.take(12),
                        nowMillis = nowMillis,
                        onOpenRoom = { openResolvedRoom(alarm.roomId) },
                    )
                }
            }

            // 4. Registered Rooms
            item(key = "hdr_rooms") {
                SectionTitle(
                    icon = Icons.Rounded.MeetingRoom,
                    title = "Rooms (${state.rooms.rooms.size})",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            if (state.rooms.rooms.isEmpty()) {
                item(key = "empty_rooms") {
                    Text(
                        text = "No rooms registered in state/rooms.json yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(
                    items = state.rooms.rooms,
                    key = { "room:${it.id}" },
                ) { room ->
                    RoomInfoCard(
                        room = room,
                        isHeartbeatRoom = room.id == state.rooms.heartbeatRoomId ||
                            room.resolvedConversationId == state.rooms.heartbeatRoomId,
                        isCurrentRoom = room.id == state.rooms.currentRoomId ||
                            room.resolvedConversationId == state.rooms.currentRoomId,
                        onClick = { onOpenRoom(room.resolvedConversationId) },
                    )
                }
            }

            // 5. 7-Day History
            if (state.historyTimers.isNotEmpty()) {
                item(key = "hdr_history") {
                    SectionTitle(
                        icon = Icons.Rounded.History,
                        title = "Recent History (${state.historyTimers.size})",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items(
                    items = state.historyTimers.take(25),
                    key = { "hist:${it.id}:${it.fireAt}" },
                ) { hist ->
                    HistoryTimerRow(
                        timer = hist,
                        roomName = roomNamesById[hist.roomId] ?: hist.roomId.take(12),
                    )
                }
            }

            item(key = "bottom_spacer") {
                Spacer(modifier = Modifier.height(18.dp))
            }
        }
    }
}

@Composable
private fun SectionTitle(
    icon: ImageVector,
    title: String,
    tint: Color,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = 4.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
}

@Composable
private fun InterruptedTimerRecoverCard(
    timer: AkagiTimer,
    roomName: String,
    nowMillis: Long,
    isRecovering: Boolean,
    onRecover: () -> Unit,
    onOpenRoom: () -> Unit,
) {
    val resetCountdown = remember(timer.resetAt, nowMillis) {
        formatResetCountdown(timer.resetAt, nowMillis)
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = StatusWarning.copy(alpha = 0.13f),
        border = BorderStroke(1.dp, StatusWarning.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (timer.kind == "heartbeat") "Heartbeat" else timer.label.ifBlank { "Alarm" },
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Room: $roomName",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable(onClick = onOpenRoom),
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = StatusWarning.copy(alpha = 0.22f),
                ) {
                    Text(
                        text = "5h Cooldown",
                        style = MaterialTheme.typography.labelSmall,
                        color = StatusWarning,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }

            Text(
                text = buildString {
                    append("Scheduled: ${timer.fireAt}")
                    if (!resetCountdown.isNullOrBlank()) {
                        append(" · $resetCountdown")
                    }
                },
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text(
                text = timer.prompt,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )

            Button(
                onClick = onRecover,
                enabled = !isRecovering,
                shape = RoundedCornerShape(11.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = StatusWarning,
                    contentColor = Color.Black,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (isRecovering) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = Color.Black,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Replay,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp),
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text("Recover & Resend Now", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun HeartbeatCard(
    heartbeat: AkagiTimer?,
    rooms: AkagiRoomsSnapshot,
    roomNamesById: Map<String, String>,
    nowMillis: Long,
    onOpenRoom: (String) -> Unit,
) {
    val targetRoomId = heartbeat?.roomId ?: rooms.heartbeatRoomId
    val roomName = targetRoomId?.let { roomNamesById[it] ?: it.take(12) } ?: "Not assigned"
    val countdown = remember(heartbeat?.fireAt, nowMillis) {
        heartbeat?.let { formatTimerCountdown(it.fireAt, nowMillis) }
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            1.dp,
            if (heartbeat != null) AcpBadgeAccent.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outline,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .then(if (targetRoomId != null) Modifier.clickable { onOpenRoom(targetRoomId) } else Modifier),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = roomName,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                val (badgeLabel, badgeColor) = when (heartbeat?.status) {
                    "pending" -> "Armed" to StatusRunning
                    "interrupted" -> "Paused (5h)" to StatusWarning
                    else -> "Paused" to MaterialTheme.colorScheme.onSurfaceVariant
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = badgeColor.copy(alpha = 0.16f),
                ) {
                    Text(
                        text = badgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
            if (heartbeat != null) {
                Text(
                    text = "${countdown ?: "Pending"} · ${heartbeat.fireAt}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = if (heartbeat.status == "interrupted") StatusWarning else StatusBackgroundTask,
                )
            } else {
                Text(
                    text = "Akagi has not armed a next heartbeat (deliberate pause).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AlarmCard(
    timer: AkagiTimer,
    roomName: String,
    nowMillis: Long,
    onOpenRoom: () -> Unit,
) {
    val countdown = remember(timer.fireAt, nowMillis) {
        formatTimerCountdown(timer.fireAt, nowMillis)
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onOpenRoom),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = timer.label.ifBlank { timer.id },
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = countdown ?: "Due",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = StatusBackgroundTask,
                )
            }
            val policy = if (timer.onLate == "skip" && timer.maxLateMinutes != null) {
                "skip after ${timer.maxLateMinutes}m"
            } else {
                "deliver when back"
            }
            Text(
                text = "$roomName · ${timer.fireAt} · $policy",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = timer.prompt,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun RoomInfoCard(
    room: AkagiRoomInfo,
    isHeartbeatRoom: Boolean,
    isCurrentRoom: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            1.dp,
            if (isHeartbeatRoom) AcpBadgeAccent.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.7f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = room.name,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isHeartbeatRoom) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(AcpBadgeAccent),
                        )
                    }
                    if (isCurrentRoom) {
                        Text(
                            text = "current",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                if (room.purpose.isNotBlank()) {
                    Text(
                        text = room.purpose,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (room.brief.isNotBlank()) {
                    Text(
                        text = room.brief,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = "Open room",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun HistoryTimerRow(
    timer: AkagiTimer,
    roomName: String,
) {
    val badgeColor = when (timer.status) {
        "delivered" -> StatusRunning
        "skipped" -> StatusWarning
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = if (timer.kind == "heartbeat") "Heartbeat" else timer.label.ifBlank { timer.id },
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val details = buildList {
                    add(roomName)
                    timer.lateByMinutes?.takeIf { it > 0 }?.let { add("late ${it}m") }
                    timer.skipReason?.takeIf { it.isNotBlank() }?.let { add(it) }
                }.joinToString(" · ")
                Text(
                    text = details,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = timer.status,
                style = MaterialTheme.typography.labelSmall,
                color = badgeColor,
            )
        }
    }
}

private fun formatTimerCountdown(fireAtIso: String, nowMillis: Long): String? {
    val targetMs = AkagiTimerLogic.parseIsoEpochMs(fireAtIso) ?: return null
    val diffSec = (targetMs - nowMillis) / 1000L
    if (diffSec <= 0L) return "Due now"
    val hours = diffSec / 3600L
    val mins = (diffSec % 3600L) / 60L
    return when {
        hours > 0L -> "in ${hours}h ${mins}m"
        mins > 0L -> "in ${mins}m"
        else -> "in ${diffSec}s"
    }
}

private fun formatResetCountdown(resetAtIso: String?, nowMillis: Long): String? {
    val resetMs = AkagiTimerLogic.parseIsoEpochMs(resetAtIso) ?: return null
    val diffSec = (resetMs - nowMillis) / 1000L
    if (diffSec <= 0L) return "5h limit reset — ready to recover"
    val hours = diffSec / 3600L
    val mins = (diffSec % 3600L) / 60L
    return if (hours > 0L) "resets in ${hours}h ${mins}m" else "resets in ${mins}m"
}
