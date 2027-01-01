package com.pocketagy.app.ui.chat.composer

import androidx.compose.runtime.Immutable

@Immutable
data class ModelChoice(
    val id: String,
    val displayName: String,
    val family: String? = null,
    val effort: String? = null,
    val provider: String? = null,
    val availableOnLiveAgy2: Boolean = true,
    val availableOnAcp: Boolean = true,
) {
    val resolvedDisplayName: String
        get() = ModelDisplayFormatter.cleanDisplayName(id, displayName)

    val resolvedFamily: String
        get() = family?.takeIf { it.isNotBlank() }
            ?: ModelDisplayFormatter.extractFamilyAndEffort(id, resolvedDisplayName).first

    val resolvedEffort: String?
        get() = ModelDisplayFormatter.normalizeEffortWire(effort)
            ?: ModelDisplayFormatter.extractFamilyAndEffort(id, resolvedDisplayName).second

    val resolvedProvider: String?
        get() = provider?.takeIf { it.isNotBlank() }
            ?: ModelDisplayFormatter.inferProvider(resolvedFamily)
}

@Immutable
data class ModelFamilyGroup(
    val familyName: String,
    val provider: String?,
    val variants: List<ModelChoice>,
) {
    val hasEffortVariants: Boolean
        get() = variants.size >= 2 && variants.all { it.resolvedEffort != null }

    fun defaultVariant(): ModelChoice =
        variants.firstOrNull { it.resolvedEffort == "high" }
            ?: variants.firstOrNull { it.resolvedEffort == "medium" }
            ?: variants.first()
}

@Immutable
data class ModelProviderSection(
    val providerLabel: String?,
    val families: List<ModelFamilyGroup>,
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

@Immutable
data class SlashCommand(
    val name: String,
    val description: String,
)

enum class AttachmentUploadStatus {
    UPLOADING,
    READY,
    FAILED,
}

@Immutable
data class DraftAttachment(
    val localId: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long = 0L,
    val status: AttachmentUploadStatus = AttachmentUploadStatus.UPLOADING,
    val uploadId: String? = null,
    val errorMessage: String? = null,
    val previewUri: String? = null,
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
    SlashCommand("akagi", "Summon Akagi into this Interactive ACP room"),
    SlashCommand("boost", "Enable deep multi-perspective analysis and verification"),
)

/**
 * Pure, model-agnostic formatter and grouper for dynamically discovered `agy` models.
 * Never hardcodes model IDs and guarantees raw slugs are never surfaced in UI chrome.
 */
object ModelDisplayFormatter {
    private val PAREN_SUFFIX_REGEX = Regex("""^(.*?)\s*\(([^()]+)\)\s*$""")
    private val DIGITS_REGEX = Regex("""^\d+$""")
    private val NUMERIC_VERSION_REGEX = Regex("""^\d+(\.\d+)?$""")

    private val EFFORT_ORDER = mapOf(
        "low" to 0,
        "medium" to 1,
        "high" to 2,
        "xhigh" to 3,
        "max" to 4,
    )

    private val KNOWN_PROVIDERS = mapOf(
        "gemini" to "Gemini",
        "claude" to "Claude",
        "gpt" to "GPT",
        "openai" to "OpenAI",
        "orchestrator" to "Orchestrator",
    )

    fun normalizeEffortWire(raw: String?): String? {
        val cleaned = raw?.trim()?.lowercase() ?: return null
        return when (cleaned) {
            "low" -> "low"
            "medium", "med" -> "medium"
            "high" -> "high"
            "xhigh", "extra", "extra high" -> "xhigh"
            "max" -> "max"
            else -> null
        }
    }

    fun effortShortLabel(effortWire: String): String = when (normalizeEffortWire(effortWire)) {
        "low" -> "Low"
        "medium" -> "Med"
        "high" -> "High"
        "xhigh" -> "XHigh"
        "max" -> "Max"
        else -> effortWire.replaceFirstChar { it.uppercase() }
    }

    fun effortFullLabel(effortWire: String): String = when (normalizeEffortWire(effortWire)) {
        "low" -> "Low"
        "medium" -> "Medium"
        "high" -> "High"
        "xhigh" -> "XHigh"
        "max" -> "Max"
        else -> effortWire.replaceFirstChar { it.uppercase() }
    }

    fun cleanDisplayName(id: String, rawDisplayName: String?): String {
        val trimmed = rawDisplayName?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return humanizeModelSlug(id)
        }
        if (trimmed.equals(id.trim(), ignoreCase = true) && (trimmed.contains('-') || trimmed.contains('_'))) {
            return humanizeModelSlug(trimmed)
        }
        return trimmed
    }

    fun humanizeModelSlug(rawId: String): String {
        val cleaned = rawId
            .trim()
            .removePrefix("models/")
            .removePrefix("MODEL_PLACEHOLDER_")
            .substringAfterLast('/')
        if (cleaned.isBlank()) return rawId.trim()

        // If already has spaces and mixed case, preserve as-is
        if (cleaned.contains(' ') && !cleaned.contains('_')) {
            return cleaned
        }

        val tokens = cleaned.split('-', '_').filter { it.isNotBlank() }.toMutableList()
        if (tokens.isEmpty()) return cleaned

        var effort: String? = null
        if (tokens.size >= 2) {
            val maybeEffort = normalizeEffortWire(tokens.last())
            if (maybeEffort != null) {
                effort = maybeEffort
                tokens.removeAt(tokens.lastIndex)
            }
        }

        val formatted = ArrayList<String>(tokens.size)
        var i = 0
        while (i < tokens.size) {
            val tok = tokens[i]
            val next = tokens.getOrNull(i + 1)
            if (i > 0 && DIGITS_REGEX.matches(tok) && next != null && DIGITS_REGEX.matches(next)) {
                formatted.add("$tok.$next")
                i += 2
                continue
            }
            val lower = tok.lowercase()
            when {
                lower == "gpt" -> formatted.add("GPT")
                lower == "ai" -> formatted.add("AI")
                NUMERIC_VERSION_REGEX.matches(tok) -> formatted.add(tok)
                else -> formatted.add(lower.replaceFirstChar { it.uppercase() })
            }
            i += 1
        }

        val base = formatted.joinToString(" ")
        return if (effort != null) {
            "$base (${effortFullLabel(effort)})"
        } else {
            base
        }
    }

    fun extractFamilyAndEffort(id: String, displayName: String): Pair<String, String?> {
        var family = displayName.trim()
        var effort: String? = null
        val match = PAREN_SUFFIX_REGEX.matchEntire(family)
        if (match != null) {
            val parsed = normalizeEffortWire(match.groupValues[2])
            if (parsed != null) {
                family = match.groupValues[1].trim()
                effort = parsed
            }
        }
        if (effort == null) {
            val parts = id.trim().split('-')
            if (parts.size >= 2) {
                effort = normalizeEffortWire(parts.last())
            }
        }
        return family to effort
    }

    fun inferProvider(familyName: String): String? {
        val head = familyName.trim().substringBefore(' ').lowercase()
        return KNOWN_PROVIDERS[head]
    }

    fun resolveModelDisplayName(
        rawModelId: String?,
        models: List<ModelChoice>,
    ): String? {
        val cleaned = rawModelId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val matched = models.firstOrNull { it.id.equals(cleaned, ignoreCase = true) }
        if (matched != null) {
            return matched.resolvedDisplayName
        }
        return humanizeModelSlug(cleaned)
    }

    fun formatComposerModelLabel(
        models: List<ModelChoice>,
        selectedModelId: String?,
        selectedEffort: EffortLevel?,
    ): String {
        if (selectedModelId.isNullOrBlank()) {
            return if (selectedEffort != null) {
                "Auto · ${selectedEffort.label}"
            } else {
                "Auto"
            }
        }

        val matched = models.firstOrNull { it.id.equals(selectedModelId, ignoreCase = true) }
        if (matched != null) {
            val embeddedEffort = matched.resolvedEffort
            return when {
                embeddedEffort != null -> "${matched.resolvedFamily} · ${effortShortLabel(embeddedEffort)}"
                selectedEffort != null -> "${matched.resolvedDisplayName} · ${selectedEffort.label}"
                else -> matched.resolvedDisplayName
            }
        }

        val fallbackDisplay = humanizeModelSlug(selectedModelId)
        val (fallbackFamily, fallbackEffort) = extractFamilyAndEffort(selectedModelId, fallbackDisplay)
        return when {
            fallbackEffort != null -> "$fallbackFamily · ${effortShortLabel(fallbackEffort)}"
            selectedEffort != null -> "$fallbackDisplay · ${selectedEffort.label}"
            else -> fallbackDisplay
        }
    }

    fun groupModelsForPicker(models: List<ModelChoice>): List<ModelProviderSection> {
        if (models.isEmpty()) return emptyList()

        // Preserve first-seen family order from `agy models`
        val familyOrder = LinkedHashMap<String, MutableList<ModelChoice>>()
        for (choice in models) {
            val key = choice.resolvedFamily
            familyOrder.getOrPut(key) { mutableListOf() }.add(choice)
        }

        val familyGroups = familyOrder.map { (familyName, variants) ->
            val sortedVariants = variants.sortedBy { variant ->
                EFFORT_ORDER[variant.resolvedEffort] ?: Int.MAX_VALUE
            }
            ModelFamilyGroup(
                familyName = familyName,
                provider = sortedVariants.firstOrNull()?.resolvedProvider,
                variants = sortedVariants,
            )
        }

        val distinctProviders = familyGroups.mapNotNull { it.provider }.distinct()
        if (distinctProviders.size < 2) {
            return listOf(ModelProviderSection(providerLabel = null, families = familyGroups))
        }

        val byProvider = LinkedHashMap<String, MutableList<ModelFamilyGroup>>()
        for (group in familyGroups) {
            val sectionKey = group.provider ?: "Other"
            byProvider.getOrPut(sectionKey) { mutableListOf() }.add(group)
        }
        return byProvider.map { (label, groups) ->
            ModelProviderSection(providerLabel = label, families = groups)
        }
    }
}
