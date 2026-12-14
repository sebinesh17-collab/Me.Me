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
        return selectModelChain(request, providers, models, settings).firstOrNull()
            ?: RoutingDecision(null, null, "No enabled AI provider/model configured.", false)
    }

    /**
     * Returns an ordered candidate chain (primary choice first, followed by fallback providers/models)
     * so callers can fail over seamlessly on HTTP 429/5xx, timeouts, or rate limits.
     */
    fun selectModelChain(
        request: RoutingRequest,
        providers: List<AIProviderEntity>,
        models: List<AIModelEntity>,
        settings: UserSettingsEntity?
    ): List<RoutingDecision> {
        val enabledProviders = providers.filter { it.isEnabled }.associateBy { it.id }
        val enabledModels = models.filter { it.isEnabled && enabledProviders.containsKey(it.providerId) }
        if (enabledModels.isEmpty()) return emptyList()

        val desiredTier = when (request.mode) {
            ChatMode.CODING, ChatMode.DEVELOPER, ChatMode.AGENT, ChatMode.PROJECT -> "CODING"
            ChatMode.RESEARCH, ChatMode.PLANNING, ChatMode.ANALYSIS -> "REASONING"
            ChatMode.NORMAL, ChatMode.DOCUMENT -> "FAST"
            ChatMode.MULTI_MODEL -> "BALANCED"
        }

        val ranked = enabledModels.mapNotNull { model ->
            val provider = enabledProviders[model.providerId] ?: return@mapNotNull null
            var score = 100
            if (!request.explicitModelId.isNullOrBlank() &&
                (model.id == request.explicitModelId || model.modelIdentifier == request.explicitModelId)
            ) {
                score += 1000
            } else if (settings != null && !settings.autoModelRouting && model.id == settings.activeModelId) {
                score += 500
            }
            if (!request.explicitProviderId.isNullOrBlank() && provider.id == request.explicitProviderId) {
                score += 120
            }
            if (request.requiresVision && !model.supportsVision) score -= 200
            if (request.requiresTools && !model.supportsTools) score -= 120
            if (model.contextWindow < request.estimatedContextTokens) score -= 80
            if (model.tier == desiredTier) score += 40
            if (provider.lastError == null) score += 20 else score -= 25
            if ((provider.rateLimitRemaining ?: 10) <= 0) score -= 50
            if (settings != null && settings.maxMonthlyBudgetUsd > 0 && model.outputCostPer1kUsd > 0.01) {
                score -= 10
            }
            Triple(provider, model, score)
        }.sortedByDescending { it.third }

        return ranked.mapIndexed { idx, (provider, model, _) ->
            val isManual = (!request.explicitModelId.isNullOrBlank() &&
                (model.id == request.explicitModelId || model.modelIdentifier == request.explicitModelId)) ||
                (settings != null && !settings.autoModelRouting && model.id == settings.activeModelId)
            val reason = when {
                isManual && idx == 0 -> "Owner manual override: ${model.displayName}"
                idx == 0 -> "Auto-routed for ${request.mode.label} (${model.tier} tier, ${provider.name})"
                else -> "Fallback #${idx} (${provider.name} · ${model.displayName})"
            }
            RoutingDecision(
                provider = provider,
                model = model,
                reason = reason,
                isManualOverride = isManual
            )
        }.distinctBy { "${it.provider?.id}:${it.model?.id}" }
    }
}
