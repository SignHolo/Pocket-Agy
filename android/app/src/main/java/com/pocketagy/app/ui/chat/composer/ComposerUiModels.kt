package com.pocketagy.app.ui.chat.composer

data class ModelChoice(
    val id: String,
    val displayName: String,
)

enum class EffortLevel(
    val wireValue: String,
    val label: String,
) {
    LOW("low", "Low"),
    MEDIUM("medium", "Medium"),
    HIGH("high", "High"),
    XHIGH("xhigh", "XHigh"),
    MAX("max", "Max"),
}

data class SlashCommand(
    val name: String,
    val description: String,
)

enum class AttachmentUploadStatus {
    UPLOADING,
    READY,
    FAILED,
}

data class DraftAttachment(
    val localId: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long = 0L,
    val status: AttachmentUploadStatus = AttachmentUploadStatus.UPLOADING,
    val uploadId: String? = null,
    val errorMessage: String? = null,
)

fun readyUploadIds(attachments: List<DraftAttachment>): List<String> =
    attachments.mapNotNull { item ->
        if (item.status == AttachmentUploadStatus.READY) item.uploadId else null
    }

fun hasPendingUploads(attachments: List<DraftAttachment>): Boolean =
    attachments.any { it.status == AttachmentUploadStatus.UPLOADING }

val DefaultSlashCommands: List<SlashCommand> = listOf(
    SlashCommand("plan", "Draft a step-by-step plan before making edits"),
    SlashCommand("goal", "Run thoroughly until the full goal is achieved"),
    SlashCommand("grill-me", "Stress-test design decisions with targeted questions"),
    SlashCommand("compact", "Summarize conversation context to free token budget"),
    SlashCommand("browser", "Search the web or interact with web pages"),
    SlashCommand("schedule", "Set a one-time timer or recurring cron schedule"),
    SlashCommand("boost", "Enable deep multi-perspective analysis and verification"),
)
