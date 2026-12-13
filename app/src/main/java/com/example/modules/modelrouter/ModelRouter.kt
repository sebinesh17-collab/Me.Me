package com.example.modules.modelrouter

import com.example.modules.core.database.AIModelEntity
import com.example.modules.core.database.AIProviderEntity
import com.example.modules.core.database.UserSettingsEntity

enum class ChatMode(val label: String, val systemDirective: String) {
    NORMAL("Normal", "Respond clearly and concisely."),
    DEVELOPER("Developer", "Act as a senior software engineer. Provide production-grade code and concise technical reasoning."),
    RESEARCH("Research", "Synthesize technical facts carefully, compare trade-offs, and highlight uncertainties."),
    CODING("Coding", "Return clean, idiomatic code with minimal prose unless asked for explanations."),
    PROJECT("Project", "Reason within the active project's files, architecture, and constraints."),
    AGENT("Agent", "Decompose the goal into verifiable steps, invoke tools safely, and inspect outputs before finishing."),
    PLANNING("Planning", "Produce a structured step-by-step architecture and verification plan before execution."),
    DOCUMENT("Document", "Analyze attached documents faithfully, citing exact sections and avoiding speculation."),
    ANALYSIS("Analysis", "Perform root-cause, complexity, and edge-case analysis systematically."),
    MULTI_MODEL("Multi-Model", "Respond independently so the owner can compare outputs across models.")
}

data class RoutingRequest(
    val mode: ChatMode,
    val estimatedContextTokens: Int,
    val requiresVision: Boolean = false,
    val requiresTools: Boolean = false,
    val explicitProviderId: String? = null,
    val explicitModelId: String? = null
)

data class RoutingDecision(
    val provider: AIProviderEntity?,
    val model: AIModelEntity?,
    val reason: String,
    val isManualOverride: Boolean
)

class ModelRouter {
    fun selectModel(
        request: RoutingRequest,
        providers: List<AIProviderEntity>,
        models: List<AIModelEntity>,
        settings: UserSettingsEntity?
    ): RoutingDecision {
        val enabledProviders = providers.filter { it.isEnabled }.associateBy { it.id }
        val enabledModels = models.filter { it.isEnabled && enabledProviders.containsKey(it.providerId) }

        if (enabledModels.isEmpty()) {
            return RoutingDecision(null, null, "No enabled AI provider/model configured.", false)
        }

        // Respect explicit manual override first
        val overrideModelId = request.explicitModelId
        if (!overrideModelId.isNullOrBlank()) {
            val manual = enabledModels.firstOrNull { it.id == overrideModelId || it.modelIdentifier == overrideModelId }
            if (manual != null) {
                val prov = enabledProviders[manual.providerId]
                return RoutingDecision(prov, manual, "Owner manual override: ${manual.displayName}", true)
            }
        }

        // If auto-routing disabled, use global active model
        if (settings != null && !settings.autoModelRouting && !settings.activeModelId.isNullOrBlank()) {
            val pinned = enabledModels.firstOrNull { it.id == settings.activeModelId }
            if (pinned != null) {
                return RoutingDecision(enabledProviders[pinned.providerId], pinned, "Pinned default model", true)
            }
        }

        // Score candidate models
        val desiredTier = when (request.mode) {
            ChatMode.CODING, ChatMode.DEVELOPER, ChatMode.AGENT, ChatMode.PROJECT -> "CODING"
            ChatMode.RESEARCH, ChatMode.PLANNING, ChatMode.ANALYSIS -> "REASONING"
            ChatMode.NORMAL, ChatMode.DOCUMENT -> "FAST"
            ChatMode.MULTI_MODEL -> "BALANCED"
        }

        val scored = enabledModels.mapNotNull { model ->
            val provider = enabledProviders[model.providerId] ?: return@mapNotNull null
            if (request.requiresVision && !model.supportsVision) return@mapNotNull null
            if (request.requiresTools && !model.supportsTools) return@mapNotNull null
            if (model.contextWindow < request.estimatedContextTokens) return@mapNotNull null

            var score = 100
            if (model.tier == desiredTier) score += 40
            if (provider.lastError == null) score += 20 else score -= 25
            if ((provider.rateLimitRemaining ?: 10) <= 0) score -= 50
            if (settings != null && settings.maxMonthlyBudgetUsd > 0 && model.outputCostPer1kUsd > 0.01) {
                score -= 10
            }
            Triple(provider, model, score)
        }.maxByOrNull { it.third }

        if (scored != null) {
            return RoutingDecision(
                provider = scored.first,
                model = scored.second,
                reason = "Auto-routed for ${request.mode.label} (${scored.second.tier} tier, ${scored.first.name})",
                isManualOverride = false
            )
        }

        // Fallback to first enabled model
        val fallback = enabledModels.first()
        return RoutingDecision(
            provider = enabledProviders[fallback.providerId],
            model = fallback,
            reason = "Fallback to available model ${fallback.displayName}",
            isManualOverride = false
        )
    }
}
