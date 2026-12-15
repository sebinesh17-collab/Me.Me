package com.example.modules.engine

import com.example.modules.aiprovider.AIProviderClient
import com.example.modules.aiprovider.ChatPromptMessage
import com.example.modules.aiprovider.NativeToolCall
import com.example.modules.aiprovider.ProviderToolSpec
import com.example.modules.aiprovider.StreamChunk
import com.example.modules.core.database.AIModelEntity
import com.example.modules.core.database.AIProviderDao
import com.example.modules.core.database.AIProviderEntity
import com.example.modules.core.database.APIUsageEntity
import com.example.modules.core.database.AgentEntity
import com.example.modules.core.database.ExecutionTaskEntity
import com.example.modules.core.database.UserSettingsEntity
import com.example.modules.modelrouter.ChatMode
import com.example.modules.modelrouter.ModelRouter
import com.example.modules.modelrouter.RoutingRequest
import kotlinx.coroutines.flow.collect
import java.util.UUID

data class CyclePromptContext(
    val cycleNumber: Int,
    val phase: String,
    val rootRequest: String,
    val architectureSummary: String,
    val activeAgent: AgentEntity,
    val activeTask: ExecutionTaskEntity?,
    val previousOperationSummary: String,
    val toolResultsSummary: String,
    val currentProjectState: String,
    val remainingTasks: List<ExecutionTaskEntity>,
    val errorsAndWarnings: String,
    val nextRecommendedAction: String
)

data class ModelExecutionResponse(
    val rawText: String,
    val nativeToolCalls: List<NativeToolCall>,
    val providerUsed: AIProviderEntity,
    val modelUsed: AIModelEntity,
    val promptTokens: Int,
    val completionTokens: Int,
    val latencyMs: Long,
    val finishReason: String?,
    val error: String?,
    val costUsd: Double
)

class ModelRequestManager(
    private val aiClient: AIProviderClient,
    private val modelRouter: ModelRouter,
    private val providerDao: AIProviderDao
) {
    fun buildCyclePromptMessage(ctx: CyclePromptContext): String = buildString {
        append("[AUTONOMOUS EXECUTION CYCLE #${ctx.cycleNumber} · PHASE: ${ctx.phase}]\n")
        append("Root Goal: ${ctx.rootRequest.take(500)}\n")
        if (ctx.architectureSummary.isNotBlank()) {
            append("Architecture Plan: ${ctx.architectureSummary.take(400)}\n")
        }
        append("\n1. PREVIOUS OPERATION SUMMARY:\n")
        append(ctx.previousOperationSummary.ifBlank { "Session initialized; starting execution." })
        append("\n\n2. TOOL RESULTS (ACTUAL OUTPUTS):\n")
        append(ctx.toolResultsSummary.ifBlank { "No tool results from prior cycle yet." })
        append("\n\n3. CURRENT PROJECT STATE:\n")
        append(ctx.currentProjectState.ifBlank { "Workspace initialized." })
        append("\n\n4. REMAINING TASKS (${ctx.remainingTasks.size} remaining):\n")
        if (ctx.remainingTasks.isEmpty()) {
            append("- All planned tasks completed; verify deliverables and run final diagnostics.\n")
        } else {
            ctx.remainingTasks.take(12).forEach { t ->
                append("- [${t.status}] #${t.sequenceOrder + 1} ${t.title} (Agent: ${t.assignedAgentName})\n")
            }
            if (ctx.remainingTasks.size > 12) {
                append("- ... plus ${ctx.remainingTasks.size - 12} more queued task(s).\n")
            }
        }
        append("\n5. AGENT STATUS:\n")
        append("Active Agent: ${ctx.activeAgent.name} (${ctx.activeAgent.role}) | Permissions: ${ctx.activeAgent.filePermissions}\n")
        if (ctx.activeTask != null) {
            append("Assigned Task: ${ctx.activeTask.title} (Retry ${ctx.activeTask.retryCount}/${ctx.activeTask.maxRetries})\n")
            append("Task Instructions: ${ctx.activeTask.description}\n")
        }
        append("\n6. ERRORS & WARNINGS:\n")
        append(ctx.errorsAndWarnings.ifBlank { "None." })
        append("\n\n7. NEXT RECOMMENDED ACTION:\n")
        append(ctx.nextRecommendedAction)
        append("\n\n8. DIRECTIVE:\n")
        append("Execute concrete workspace tool calls (`tool_call` or native function call) to complete the active task cleanly without placeholders. ")
        append("Do NOT claim completion while any task remains unfinished or static diagnostics show errors.")
    }

    suspend fun selectCandidateChain(
        primaryProvider: AIProviderEntity,
        primaryModel: AIModelEntity,
        settings: UserSettingsEntity?
    ): List<Pair<AIProviderEntity, AIModelEntity>> {
        val allProviders = providerDao.getProvidersOnce()
        val allModels = providerDao.getModelsOnce()
        val routed = modelRouter.selectModelChain(
            RoutingRequest(
                mode = ChatMode.AGENT,
                estimatedContextTokens = 6144,
                requiresTools = true
            ),
            allProviders,
            allModels,
            settings
        ).mapNotNull { dec ->
            val p = dec.provider
            val m = dec.model
            if (p != null && m != null && (p.id != primaryProvider.id || m.id != primaryModel.id)) {
                p to m
            } else null
        }
        return (listOf(primaryProvider to primaryModel) + routed).distinctBy { "${it.first.id}:${it.second.id}" }
    }

    suspend fun executeWithFallbackChain(
        chain: List<Pair<AIProviderEntity, AIModelEntity>>,
        messages: List<ChatPromptMessage>,
        tools: List<ProviderToolSpec>,
        maxTokens: Int = 8192,
        onStreamingDelta: (String, AIModelEntity) -> Unit
    ): ModelExecutionResponse {
        var lastError: String? = "No configured AI providers available"
        var lastProvider = chain.first().first
        var lastModel = chain.first().second

        for ((candProvider, candModel) in chain) {
            lastProvider = candProvider
            lastModel = candModel
            val sb = StringBuilder()
            var streamErr: String? = null
            var promptTokens = 0
            var completionTokens = 0
            var latencyMs = 0L
            var rateLimitRemaining: Int? = null
            var nativeCalls = emptyList<NativeToolCall>()
            var finishReason: String? = null

            val effectiveMaxTokens = maxOf(
                maxTokens,
                candProvider.defaultMaxTokens,
                candModel.maxOutputTokens.coerceAtMost(32768)
            ).coerceAtLeast(8192)

            aiClient.streamCompletion(
                provider = candProvider,
                model = candModel,
                messages = messages,
                maxTokens = effectiveMaxTokens,
                tools = if (candProvider.supportsTools && candModel.supportsTools) tools else emptyList()
            ).collect { chunk ->
                when (chunk) {
                    is StreamChunk.Delta -> {
                        sb.append(chunk.text)
                        onStreamingDelta(sb.toString(), candModel)
                    }
                    is StreamChunk.Completed -> {
                        if (sb.isEmpty() && chunk.fullText.isNotEmpty()) {
                            sb.append(chunk.fullText)
                        }
                        promptTokens = chunk.promptTokens
                        completionTokens = chunk.completionTokens
                        latencyMs = chunk.latencyMs
                        rateLimitRemaining = chunk.rateLimitRemaining
                        nativeCalls = chunk.nativeToolCalls
                        finishReason = chunk.finishReason
                    }
                    is StreamChunk.Error -> {
                        streamErr = chunk.message
                    }
                }
            }

            val cost = (promptTokens / 1000.0) * candModel.inputCostPer1kUsd +
                (completionTokens / 1000.0) * candModel.outputCostPer1kUsd

            runCatching {
                providerDao.insertUsage(
                    APIUsageEntity(
                        id = UUID.randomUUID().toString(),
                        providerId = candProvider.id,
                        modelId = candModel.id,
                        promptTokens = promptTokens,
                        completionTokens = completionTokens,
                        estimatedCostUsd = cost,
                        latencyMs = latencyMs,
                        success = streamErr == null || sb.isNotEmpty() || nativeCalls.isNotEmpty(),
                        errorMessage = streamErr
                    )
                )
                providerDao.upsert(
                    candProvider.copy(
                        rateLimitRemaining = rateLimitRemaining ?: candProvider.rateLimitRemaining,
                        lastError = streamErr
                    )
                )
            }

            if (sb.isNotEmpty() || nativeCalls.isNotEmpty()) {
                return ModelExecutionResponse(
                    rawText = sb.toString(),
                    nativeToolCalls = nativeCalls,
                    providerUsed = candProvider,
                    modelUsed = candModel,
                    promptTokens = promptTokens,
                    completionTokens = completionTokens,
                    latencyMs = latencyMs,
                    finishReason = finishReason,
                    error = streamErr,
                    costUsd = cost
                )
            }
            lastError = streamErr ?: "Empty response from ${candProvider.name}"
        }

        return ModelExecutionResponse(
            rawText = "",
            nativeToolCalls = emptyList(),
            providerUsed = lastProvider,
            modelUsed = lastModel,
            promptTokens = 0,
            completionTokens = 0,
            latencyMs = 0L,
            finishReason = "error",
            error = lastError,
            costUsd = 0.0
        )
    }

    fun compactHistoryIfNeeded(
        pinnedSystem: ChatPromptMessage,
        pinnedGoal: ChatPromptMessage?,
        history: MutableList<ChatPromptMessage>,
        completedSummary: String,
        maxMessages: Int = 14
    ) {
        if (history.size <= maxMessages) return
        val tail = history.takeLast(6)
        history.clear()
        history.add(pinnedSystem)
        if (pinnedGoal != null) history.add(pinnedGoal)
        if (completedSummary.isNotBlank()) {
            history.add(
                ChatPromptMessage(
                    role = "user",
                    content = "[ROLLING CONTEXT DIGEST]\n$completedSummary"
                )
            )
        }
        history.addAll(tail)
    }
}
