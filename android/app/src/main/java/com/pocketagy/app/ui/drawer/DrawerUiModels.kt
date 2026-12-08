package com.pocketagy.app.ui.drawer

import com.pocketagy.app.core.model.EngineKind

data class DrawerConversationItem(
    val id: String,
    val title: String,
    val engine: EngineKind = EngineKind.LIVE_AGY2,
    val isRunning: Boolean = false,
    val pinned: Boolean = false,
    val starred: Boolean = false,
    val updatedAt: String? = null,
)

data class DrawerProjectGroup(
    val projectId: String,
    val name: String,
    val conversations: List<DrawerConversationItem>,
)

data class QuotaUi(
    val fiveHourRemaining: Float? = null,
    val weeklyRemaining: Float? = null,
)

enum class ConversationAction {
    PIN,
    UNPIN,
    STAR,
    UNSTAR,
    RENAME,
    ARCHIVE,
    DELETE,
}
