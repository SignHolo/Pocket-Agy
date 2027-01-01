package com.pocketagy.app.core.monitor

import com.pocketagy.app.core.model.ActivityPhase
import com.pocketagy.app.core.model.ConversationSummary
import com.pocketagy.app.core.model.RunState
import com.pocketagy.app.core.model.ServerFrame

sealed interface MonitorAlert {
    val conversationId: String
    val title: String

    data class AgentFinished(
        override val conversationId: String,
        override val title: String,
    ) : MonitorAlert

    data class AwaitingDesktopConfirmation(
        override val conversationId: String,
        override val title: String,
    ) : MonitorAlert

    data class PermissionRequested(
        override val conversationId: String,
        override val title: String,
        val toolName: String,
    ) : MonitorAlert

    data class QuestionRequested(
        override val conversationId: String,
        override val title: String,
    ) : MonitorAlert
}

/**
 * Pure state-transition tracker that detects RUNNING -> IDLE completions
 * and desktop confirmation pauses without emitting false alerts on initial load.
 */
class AgentMonitorTracker {

    private data class TrackedState(
        val runState: RunState,
        val activityPhase: ActivityPhase? = null,
        val activeBackgroundTaskCount: Int = 0,
        val title: String,
        val awaitingDesktopInput: Boolean = false,
    ) {
        val isActive: Boolean
            get() = runState == RunState.RUNNING ||
                runState == RunState.CANCELLING ||
                activityPhase == ActivityPhase.BACKGROUND_ONLY ||
                activeBackgroundTaskCount > 0
    }

    private var seeded: Boolean = false
    private val tracked = mutableMapOf<String, TrackedState>()

    fun onConversationsSnapshot(conversations: List<ConversationSummary>): List<MonitorAlert> {
        val alerts = mutableListOf<MonitorAlert>()
        val incomingIds = HashSet<String>(conversations.size)

        for (convo in conversations) {
            incomingIds.add(convo.id)
            val previous = tracked[convo.id]
            val resolvedTitle = convo.title.ifBlank { previous?.title ?: "Antigravity Session" }

            if (seeded && previous != null) {
                if (previous.runState == RunState.RUNNING && convo.runState == RunState.IDLE) {
                    alerts.add(
                        MonitorAlert.AgentFinished(
                            conversationId = convo.id,
                            title = resolvedTitle,
                        ),
                    )
                }
            }

            tracked[convo.id] = TrackedState(
                runState = convo.runState,
                activityPhase = convo.activityPhase,
                activeBackgroundTaskCount = convo.activeBackgroundTaskCount,
                title = resolvedTitle,
                awaitingDesktopInput = if (convo.runState == RunState.IDLE) {
                    false
                } else {
                    previous?.awaitingDesktopInput ?: false
                },
            )
        }

        val iterator = tracked.keys.iterator()
        while (iterator.hasNext()) {
            val id = iterator.next()
            if (id !in incomingIds) {
                iterator.remove()
            }
        }

        seeded = true
        return alerts
    }

    fun onConversationStateFrame(
        frame: ServerFrame.ConversationStateFrame,
        fallbackTitle: String = "Antigravity Session",
    ): List<MonitorAlert> {
        val alerts = mutableListOf<MonitorAlert>()
        val previous = tracked[frame.conversationId]
        val resolvedTitle = frame.title?.takeIf { it.isNotBlank() }
            ?: previous?.title
            ?: fallbackTitle

        if (previous != null) {
            if (previous.runState == RunState.RUNNING && frame.runState == RunState.IDLE) {
                alerts.add(
                    MonitorAlert.AgentFinished(
                        conversationId = frame.conversationId,
                        title = resolvedTitle,
                    ),
                )
            }
            if (!previous.awaitingDesktopInput && frame.awaitingDesktopInput) {
                alerts.add(
                    MonitorAlert.AwaitingDesktopConfirmation(
                        conversationId = frame.conversationId,
                        title = resolvedTitle,
                    ),
                )
            }
        } else if (frame.awaitingDesktopInput) {
            alerts.add(
                MonitorAlert.AwaitingDesktopConfirmation(
                    conversationId = frame.conversationId,
                    title = resolvedTitle,
                ),
            )
        }

        tracked[frame.conversationId] = TrackedState(
            runState = frame.runState,
            activityPhase = frame.activityPhase ?: previous?.activityPhase,
            activeBackgroundTaskCount = frame.activeBackgroundTaskCount,
            title = resolvedTitle,
            awaitingDesktopInput = frame.awaitingDesktopInput && frame.runState != RunState.IDLE,
        )
        seeded = true
        return alerts
    }

    fun onAcpInteractiveFrame(frame: ServerFrame): MonitorAlert? = when (frame) {
        is ServerFrame.AcpPermissionRequestFrame -> {
            val title = tracked[frame.conversationId]?.title ?: "Interactive ACP"
            MonitorAlert.PermissionRequested(
                conversationId = frame.conversationId,
                title = title,
                toolName = frame.toolName,
            )
        }

        is ServerFrame.AcpElicitationRequestFrame -> {
            val title = tracked[frame.conversationId]?.title ?: "Interactive ACP"
            MonitorAlert.QuestionRequested(
                conversationId = frame.conversationId,
                title = title,
            )
        }

        else -> null
    }

    fun activeRunningCount(): Int =
        tracked.values.count { it.isActive }

    fun activeRunningTitles(): List<String> =
        tracked.values.filter { it.isActive }.map { it.title }
}
