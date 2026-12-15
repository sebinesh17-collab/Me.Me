package com.example.modules.engine

import com.example.modules.aiprovider.ChatPromptMessage
import com.example.modules.chat.AgentLoopLiveProgress
import com.example.modules.chat.AgentToolTrace
import com.example.modules.chat.ParsedToolCall
import com.example.modules.chat.PendingToolApproval
import com.example.modules.core.database.AIModelEntity
import com.example.modules.core.database.AIProviderDao
import com.example.modules.core.database.AIProviderEntity
import com.example.modules.core.database.AgentEntity
import com.example.modules.core.database.ChatDao
import com.example.modules.core.database.ConversationEntity
import com.example.modules.core.database.ExecutionLogEntity
import com.example.modules.core.database.ExecutionSessionEntity
import com.example.modules.core.database.ExecutionTaskEntity
import com.example.modules.core.database.MemoryAndTelemetryDao
import com.example.modules.core.database.MessageEntity
import com.example.modules.core.database.ProjectDao
import com.example.modules.core.database.ProjectEntity
import com.example.modules.core.database.SettingsDao
import com.example.modules.modelrouter.ChatMode
import com.example.modules.modelrouter.ModelRouter
import com.example.modules.modelrouter.RoutingRequest
import com.example.modules.orchestrator.AgentOrchestrator
import com.example.modules.project.ProjectWorkspaceManager
import com.example.modules.resource.ResourcePolicyEngine
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.UUID

class AutonomousExecutionEngine(
    val stateManager: ExecutionStateManager,
    val decompositionEngine: TaskDecompositionEngine,
    val agentSpawner: AgentSpawner,
    val toolExecutionManager: ToolExecutionManager,
    val modelRequestManager: ModelRequestManager,
    val errorRecoveryEngine: ErrorRecoveryEngine,
    val completionVerifier: ProjectCompletionVerifier,
    val executionMonitor: ExecutionMonitor,
    private val chatDao: ChatDao,
    private val providerDao: AIProviderDao,
    private val projectDao: ProjectDao,
    private val settingsDao: SettingsDao,
    private val telemetryDao: MemoryAndTelemetryDao,
    private val projectManager: ProjectWorkspaceManager,
    private val resourcePolicyEngine: ResourcePolicyEngine,
    private val agentOrchestrator: AgentOrchestrator,
    private val modelRouter: ModelRouter
) {
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    suspend fun startNewExecution(
        conversation: ConversationEntity,
        userRequest: String,
        provider: AIProviderEntity,
        model: AIModelEntity,
        projectId: String?,
        initialPromptMessages: List<ChatPromptMessage>,
        maxCycles: Int = 24,
        endlessMode: Boolean = true,
        timeBudgetMs: Long = 600_000L,
        tokenBudget: Int = 256_000,
        requestApproval: (suspend (PendingToolApproval) -> Boolean)? = null,
        onIterationCheckpoint: (suspend (Int, String) -> Unit)? = null,
        onProgress: (AgentLoopLiveProgress) -> Unit = {},
        onStreamingDelta: (String) -> Unit = {}
    ): ExecutionSessionEntity {
        val activeProj = projectId?.let { projectDao.getProject(it) }
        val session = stateManager.createSession(
            conversationId = conversation.id,
            projectId = activeProj?.id ?: projectId,
            rootRequest = userRequest,
            maxCycles = if (endlessMode) 500 else maxCycles.coerceIn(4, 100),
            endlessMode = endlessMode
        )

        val projectSummary = buildWorkspaceStateSummary(activeProj)
        executionMonitor.publish(
            LiveExecutionTelemetry(
                sessionId = session.id,
                conversationId = conversation.id,
                phase = "DECOMPOSE",
                isRunning = true,
                endlessMode = endlessMode,
                currentCycle = 0,
                maxCycles = session.maxCycles,
                startedAtMs = session.createdAt,
                activeAgentId = "agent_architect",
                activeAgentName = "Software Architect Agent",
                activeModelName = model.displayName,
                currentActivity = "Analyzing requirements & decomposing task graph...",
                nextRecommendedAction = "Generate project architecture and task dependencies"
            )
        )
        onProgress(executionMonitor.telemetry.value.toLegacyLiveProgress())

        val decomp = decompositionEngine.decomposeRequest(
            sessionId = session.id,
            userRequest = userRequest,
            projectSummary = projectSummary,
            provider = provider,
            model = model
        )
        val persistedTasks = stateManager.taskQueue.enqueueInitialPlan(session.id, decomp.tasks)
        val updatedSession = session.copy(
            architectureSummary = decomp.architectureSummary,
            currentPhase = "EXECUTE",
            nextRecommendedAction = "Execute #1 ${persistedTasks.firstOrNull()?.title.orEmpty()}"
        )
        stateManager.updateSession(updatedSession)

        stateManager.appendCycleLog(
            sessionId = session.id,
            cycleNumber = 0,
            phase = "DECOMPOSE",
            agentId = "agent_architect",
            agentName = "Software Architect Agent",
            modelName = model.displayName,
            toolName = null,
            actionSummary = "Decomposed request into ${persistedTasks.size} specialized task(s)",
            toolResultSummary = decomp.architectureSummary.take(300),
            errorsAndWarnings = "",
            nextRecommendedAction = updatedSession.nextRecommendedAction,
            status = "SUCCESS",
            durationMs = 0L
        )

        return runSessionLoop(
            initialSession = updatedSession,
            conversation = conversation,
            initialProvider = provider,
            initialModel = model,
            initialPromptMessages = initialPromptMessages,
            timeBudgetMs = timeBudgetMs,
            tokenBudget = tokenBudget,
            requestApproval = requestApproval,
            onIterationCheckpoint = onIterationCheckpoint,
            onProgress = onProgress,
            onStreamingDelta = onStreamingDelta
        )
    }

    suspend fun resumeInterruptedSession(
        sessionId: String,
        timeBudgetMs: Long = 600_000L,
        tokenBudget: Int = 256_000,
        requestApproval: (suspend (PendingToolApproval) -> Boolean)? = null,
        onIterationCheckpoint: (suspend (Int, String) -> Unit)? = null,
        onProgress: (AgentLoopLiveProgress) -> Unit = {},
        onStreamingDelta: (String) -> Unit = {}
    ): ExecutionSessionEntity? {
        val session = stateManager.getSession(sessionId) ?: return null
        if (session.status == "COMPLETED" || session.status == "CANCELLED") return session

        stateManager.taskQueue.requeueInterruptedTasks(session.id)
        val settings = settingsDao.getSettingsOnce()
        val providers = providerDao.getProvidersOnce()
        val models = providerDao.getModelsOnce()
        val conversation = chatDao.getConversation(session.conversationId) ?: ConversationEntity(
            id = session.conversationId,
            title = session.rootRequest.take(40).ifBlank { "Resumed Session" },
            mode = ChatMode.AGENT.name,
            projectId = session.projectId,
            selectedProviderId = settings?.activeProviderId,
            selectedModelId = settings?.activeModelId
        ).also { chatDao.upsertConversation(it) }

        val decision = modelRouter.selectModel(
            RoutingRequest(
                mode = ChatMode.AGENT,
                estimatedContextTokens = 6144,
                requiresTools = true,
                explicitProviderId = conversation.selectedProviderId ?: settings?.activeProviderId,
                explicitModelId = conversation.selectedModelId ?: settings?.activeModelId
            ),
            providers,
            models,
            settings
        )
        val provider = decision.provider ?: return session
        val model = decision.model ?: return session

        val resumed = session.copy(
            status = "ACTIVE",
            currentPhase = "EXECUTE",
            lastCycleSummary = "Resumed from cycle ${session.currentCycle} after interruption",
            nextRecommendedAction = "Continue remaining unfinished tasks"
        )
        stateManager.updateSession(resumed)

        val sysPrompt = buildEngineSystemPrompt(
            project = session.projectId?.let { projectDao.getProject(it) },
            basePrompt = settings?.customSystemPrompt.orEmpty()
        )
        val resumeHistory = listOf(
            ChatPromptMessage("system", sysPrompt),
            ChatPromptMessage(
                "user",
                "Resume autonomous execution for: ${session.rootRequest}\nPrior summary: ${session.lastCycleSummary}"
            )
        )

        return runSessionLoop(
            initialSession = resumed,
            conversation = conversation,
            initialProvider = provider,
            initialModel = model,
            initialPromptMessages = resumeHistory,
            timeBudgetMs = timeBudgetMs,
            tokenBudget = tokenBudget,
            requestApproval = requestApproval,
            onIterationCheckpoint = onIterationCheckpoint,
            onProgress = onProgress,
            onStreamingDelta = onStreamingDelta
        )
    }

    private suspend fun runSessionLoop(
        initialSession: ExecutionSessionEntity,
        conversation: ConversationEntity,
        initialProvider: AIProviderEntity,
        initialModel: AIModelEntity,
        initialPromptMessages: List<ChatPromptMessage>,
        timeBudgetMs: Long,
        tokenBudget: Int,
        requestApproval: (suspend (PendingToolApproval) -> Boolean)?,
        onIterationCheckpoint: (suspend (Int, String) -> Unit)?,
        onProgress: (AgentLoopLiveProgress) -> Unit,
        onStreamingDelta: (String) -> Unit
    ): ExecutionSessionEntity {
        val startedAtMs = System.currentTimeMillis()
        var session = initialSession
        val aggregator = ResultAggregator()
        val callCounts = mutableMapOf<String, Int>()
        val toolSpecs = toolExecutionManager.defaultProviderTools()

        val initialProject = session.projectId?.let { projectDao.getProject(it) }
        val baseSystem = initialPromptMessages.firstOrNull { it.role == "system" }?.content.orEmpty()
        val pinnedSystem = ChatPromptMessage("system", buildEngineSystemPrompt(initialProject, baseSystem))
        val pinnedGoal = ChatPromptMessage("user", session.rootRequest)
        val workingMessages = mutableListOf<ChatPromptMessage>().apply {
            add(pinnedSystem)
            val tailNonSystem = initialPromptMessages.filter { it.role != "system" }.takeLast(6)
            if (tailNonSystem.isEmpty()) add(pinnedGoal) else addAll(tailNonSystem)
        }

        val initialTasks = stateManager.taskQueue.getTasks(session.id)
        val effectiveMaxCycles = if (session.endlessMode) {
            maxOf(session.maxCycles, initialTasks.size * 3 + 25, 250)
        } else {
            maxOf(session.maxCycles, initialTasks.size + 4)
        }
        val effectiveTimeBudget = if (session.endlessMode) Long.MAX_VALUE else timeBudgetMs
        val effectiveTokenBudget = if (session.endlessMode) Int.MAX_VALUE else tokenBudget

        var totalTokens = session.totalTokensUsed
        var totalCost = session.totalCostUsd
        var prevOperationSummary = session.lastCycleSummary.ifBlank { "Plan initialized (${initialTasks.size} tasks queued)." }
        var prevToolResultsSummary = ""
        var prevErrorsWarnings = ""
        var nextRecommendedAction = session.nextRecommendedAction
        var currentProvider = initialProvider
        var currentModel = initialModel
        var consecutiveEmptyFailures = 0

        for (cycle in (session.currentCycle + 1)..effectiveMaxCycles) {
            if (!currentCoroutineContext().isActive || agentOrchestrator.isEmergencyStopped.value) {
                stateManager.pauseSession(session.id, "Paused by stop/cancel signal at cycle ${cycle - 1}")
                break
            }

            val elapsed = System.currentTimeMillis() - startedAtMs
            if (elapsed > effectiveTimeBudget) {
                stateManager.pauseSession(session.id, "Time budget reached at cycle ${cycle - 1}")
                break
            }
            if (totalTokens > effectiveTokenBudget) {
                stateManager.pauseSession(session.id, "Token budget reached at cycle ${cycle - 1}")
                break
            }
            val resourceCheck = resourcePolicyEngine.canScheduleAgent(0)
            if (!resourceCheck.allowed) {
                stateManager.pauseSession(session.id, "Resource Guardian paused: ${resourceCheck.reason}")
                break
            }

            // Pick next executable task from DAG queue
            val allTasksNow = stateManager.taskQueue.getTasks(session.id)
            var currentTask = stateManager.taskQueue.nextExecutableTask(session.id)

            // If no tasks are pending/failed, run independent ProjectCompletionVerifier before finishing!
            val currentProject = resolveActiveProject(session.projectId)
            if (currentTask == null) {
                val verification = completionVerifier.verify(allTasksNow, currentProject)
                if (verification.passed) {
                    val logs = stateManager.getCycleLogs(session.id)
                    val report = aggregator.buildFinalCompletionReport(
                        rootRequest = session.rootRequest,
                        architectureSummary = session.architectureSummary,
                        tasks = allTasksNow,
                        cycleLogs = logs,
                        verification = verification,
                        totalTokens = totalTokens,
                        totalCostUsd = totalCost
                    )
                    stateManager.appendCycleLog(
                        sessionId = session.id,
                        cycleNumber = cycle,
                        phase = "VERIFY",
                        agentId = "agent_tester",
                        agentName = "QA Testing Agent",
                        modelName = currentModel.displayName,
                        toolName = "run_diagnostics",
                        actionSummary = "Verified all ${allTasksNow.size} tasks and 0 static errors",
                        toolResultSummary = verification.reason,
                        errorsAndWarnings = "",
                        nextRecommendedAction = "Deliver final completion report",
                        status = "VERIFIED",
                        durationMs = 0L
                    )
                    stateManager.markSessionCompleted(session.id, report, verification.reason)
                    chatDao.upsertMessage(
                        MessageEntity(
                            id = UUID.randomUUID().toString(),
                            conversationId = conversation.id,
                            role = "ASSISTANT",
                            content = report,
                            modelLabel = "${currentModel.displayName} · Verified Report (${allTasksNow.size} tasks)",
                            tokenCount = totalTokens,
                            costUsd = totalCost
                        )
                    )
                    publishMonitorSnapshot(
                        session = stateManager.getSession(session.id) ?: session.copy(status = "COMPLETED", currentPhase = "REPORT"),
                        tasks = allTasksNow,
                        aggregator = aggregator,
                        isRunning = false,
                        currentActivity = "Verified complete (${allTasksNow.size} tasks)",
                        onProgress = onProgress
                    )
                    onIterationCheckpoint?.invoke(cycle, "Verified complete (${allTasksNow.size} tasks)")
                    break
                } else if (verification.affectedFiles.isNotEmpty()) {
                    // Static errors detected in workspace files -> spawn Debugging Agent fix task automatically!
                    val fixTask = decompositionEngine.buildFixTask(
                        sessionId = session.id,
                        sequenceOrder = allTasksNow.size,
                        title = "Debug & Fix Static Errors (${verification.affectedFiles.take(2).joinToString()})",
                        errorDetail = verification.issues.joinToString("\n"),
                        targetFiles = verification.affectedFiles
                    )
                    currentTask = stateManager.taskQueue.appendDynamicTask(fixTask, allowDuplicateTitle = true)
                    prevErrorsWarnings = verification.issues.joinToString("\n")
                    nextRecommendedAction = verification.recommendedAction
                } else {
                    // Deadlock or non-retryable failure remained -> escalate to Debugging Agent recovery task
                    val blockedOrFailed = allTasksNow.firstOrNull { it.status == "FAILED" || it.status == "BLOCKED" }
                    if (blockedOrFailed != null && blockedOrFailed.retryCount < 4) {
                        val recovered = blockedOrFailed.copy(status = "PENDING", maxRetries = 4, updatedAt = System.currentTimeMillis())
                        stateManager.taskQueue.appendDynamicTask(recovered, allowDuplicateTitle = true)
                        currentTask = stateManager.taskQueue.nextExecutableTask(session.id)
                    } else {
                        stateManager.markSessionFailed(session.id, verification.reason)
                        break
                    }
                }
            }

            if (currentTask != null) {
                currentTask = stateManager.taskQueue.markRunning(currentTask.id) ?: currentTask
            }
            val activeAgent: AgentEntity = if (currentTask != null) {
                agentSpawner.resolveAgentForTask(currentTask, currentProject?.id)
            } else {
                agentSpawner.spawnDynamicSpecialist("Senior Developer", session.rootRequest, currentProject?.id, "agent_senior_dev")
            }

            val phase = inferPhase(currentTask, cycle)
            val cycleStartedAt = System.currentTimeMillis()
            val refreshedTasks = stateManager.taskQueue.getTasks(session.id)
            val summaryBefore = stateManager.taskQueue.summarizeList(refreshedTasks)

            session = session.copy(
                currentCycle = cycle,
                currentPhase = phase,
                activeAgentId = activeAgent.id,
                activeAgentName = activeAgent.name,
                activeModelName = currentModel.displayName,
                activeToolName = null,
                lastCycleSummary = prevOperationSummary,
                nextRecommendedAction = nextRecommendedAction,
                totalTokensUsed = totalTokens,
                totalCostUsd = totalCost
            )
            stateManager.updateSession(session)

            publishMonitorSnapshot(
                session = session,
                tasks = refreshedTasks,
                aggregator = aggregator,
                isRunning = true,
                currentActivity = "Cycle $cycle · ${activeAgent.name} working on '${currentTask?.title ?: "Next Step"}'",
                onProgress = onProgress
            )
            onStreamingDelta("")

            // Build dynamic intelligent cycle prompt with all 8 required sections
            val projectStateText = buildWorkspaceStateSummary(currentProject)
            val remainingList = refreshedTasks.filter { it.status != "COMPLETED" && it.status != "CANCELLED" }
            val dynamicCycleUserPrompt = modelRequestManager.buildCyclePromptMessage(
                CyclePromptContext(
                    cycleNumber = cycle,
                    phase = phase,
                    rootRequest = session.rootRequest,
                    architectureSummary = session.architectureSummary,
                    activeAgent = activeAgent,
                    activeTask = currentTask,
                    previousOperationSummary = prevOperationSummary,
                    toolResultsSummary = prevToolResultsSummary,
                    currentProjectState = projectStateText,
                    remainingTasks = remainingList,
                    errorsAndWarnings = prevErrorsWarnings,
                    nextRecommendedAction = nextRecommendedAction
                )
            )
            workingMessages.add(ChatPromptMessage("user", dynamicCycleUserPrompt))
            modelRequestManager.compactHistoryIfNeeded(
                pinnedSystem = pinnedSystem,
                pinnedGoal = pinnedGoal,
                history = workingMessages,
                completedSummary = aggregator.getRecentCycleDigests()
            )

            // Execute model request with fallback chain + streaming telemetry
            val settings = settingsDao.getSettingsOnce()
            val chain = modelRequestManager.selectCandidateChain(currentProvider, currentModel, settings)
            val modelResp = modelRequestManager.executeWithFallbackChain(
                chain = chain,
                messages = workingMessages,
                tools = toolSpecs,
                maxTokens = activeAgent.maxTokens.coerceAtLeast(8192),
                onStreamingDelta = { deltaFull, streamModel ->
                    onStreamingDelta(deltaFull)
                    if (deltaFull.length % 140 < 12) {
                        executionMonitor.update { cur ->
                            cur.copy(
                                activeModelName = streamModel.displayName,
                                currentThoughtPreview = deltaFull.takeLast(320),
                                currentActivity = "Cycle $cycle · Streaming ${streamModel.displayName} (${activeAgent.name})"
                            )
                        }
                        onProgress(executionMonitor.telemetry.value.toLegacyLiveProgress())
                    }
                }
            )
            currentProvider = modelResp.providerUsed
            currentModel = modelResp.modelUsed
            totalTokens += modelResp.promptTokens + modelResp.completionTokens
            totalCost += modelResp.costUsd

            val normalizedBatch = toolExecutionManager.extractAllToolCalls(modelResp.rawText, modelResp.nativeToolCalls)
            val prematureDone = normalizedBatch.calls.isEmpty() &&
                completionVerifier.isPrematureCompletionClaim(modelResp.rawText)

            // Handle transport/stream error or truncated response
            if (modelResp.error != null && modelResp.rawText.isBlank() && normalizedBatch.calls.isEmpty()) {
                consecutiveEmptyFailures++
                val failCat = errorRecoveryEngine.classifyFailure(
                    errorMessage = modelResp.error,
                    parseWarning = normalizedBatch.parseWarning,
                    finishReason = modelResp.finishReason
                )
                val plan = errorRecoveryEngine.planRecovery(
                    category = failCat,
                    attemptNumber = currentTask?.retryCount ?: 0,
                    maxRetries = currentTask?.maxRetries ?: 3,
                    detail = modelResp.error
                )
                if (currentTask != null) {
                    stateManager.taskQueue.markFailedForRetry(currentTask.id, modelResp.error)
                }
                prevErrorsWarnings = plan.correctiveDirective
                prevOperationSummary = "Provider request failed on cycle $cycle: ${modelResp.error}"
                nextRecommendedAction = if (plan.shouldRetry) "Retry with fallback model (${currentModel.displayName})" else "Escalate recovery"

                stateManager.appendCycleLog(
                    sessionId = session.id,
                    cycleNumber = cycle,
                    phase = "RECOVER",
                    agentId = activeAgent.id,
                    agentName = activeAgent.name,
                    modelName = currentModel.displayName,
                    toolName = null,
                    actionSummary = prevOperationSummary,
                    toolResultSummary = "",
                    errorsAndWarnings = prevErrorsWarnings,
                    nextRecommendedAction = nextRecommendedAction,
                    status = "RECOVERING",
                    durationMs = System.currentTimeMillis() - cycleStartedAt
                )
                if (plan.backoffMs > 0) delay(plan.backoffMs)
                if (consecutiveEmptyFailures >= 5) {
                    val errText = "Execution halted after $consecutiveEmptyFailures consecutive provider failures: ${modelResp.error}"
                    stateManager.markSessionFailed(session.id, errText)
                    chatDao.upsertMessage(
                        MessageEntity(
                            id = UUID.randomUUID().toString(),
                            conversationId = conversation.id,
                            role = "ASSISTANT",
                            content = errText,
                            modelLabel = "${currentModel.displayName} · Cycle $cycle",
                            isError = true
                        )
                    )
                    break
                }
                continue
            }
            consecutiveEmptyFailures = 0

            // Persist any non-empty assistant narrative to chat feed
            if (normalizedBatch.narrativeText.isNotBlank()) {
                chatDao.upsertMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = conversation.id,
                        role = "ASSISTANT",
                        content = normalizedBatch.narrativeText,
                        modelLabel = "${activeAgent.name} · ${currentModel.displayName} · Cycle $cycle",
                        tokenCount = modelResp.promptTokens + modelResp.completionTokens,
                        costUsd = modelResp.costUsd
                    )
                )
            }

            // Execute tool calls safely with loop guard + per-file locking
            val cycleTraces = mutableListOf<AgentToolTrace>()
            val toolObs = StringBuilder()
            var anyToolError = false
            var duplicateSkipped = false
            val mutatingWriteTools = setOf("write_file", "batch_write_files", "patch_file", "delete_file")
            var performedMutatingOrDiagTool = false

            for (call in normalizedBatch.calls) {
                if (!currentCoroutineContext().isActive || agentOrchestrator.isEmergencyStopped.value) break

                val sig = "${call.tool}:${call.args.toString().hashCode()}"
                val seen = (callCounts[sig] ?: 0) + 1
                callCounts[sig] = seen
                if (seen > 2) {
                    duplicateSkipped = true
                    val skipTrace = AgentToolTrace(
                        stepIndex = cycle,
                        toolName = call.tool,
                        argsSummary = "Loop guard",
                        status = "ERROR",
                        outputSummary = "Skipped identical repeated call ($seen times). Adjust approach."
                    )
                    cycleTraces.add(skipTrace)
                    toolObs.append("[Loop Guard] Skipped duplicate ${call.tool}.\n")
                    continue
                }

                executionMonitor.update { cur ->
                    cur.copy(
                        activeToolName = call.tool,
                        currentActivity = "Cycle $cycle · ${activeAgent.name} -> ${call.tool}"
                    )
                }
                onProgress(executionMonitor.telemetry.value.toLegacyLiveProgress())

                val outcome = toolExecutionManager.executeWithGuards(
                    agent = activeAgent,
                    call = call,
                    taskId = currentTask?.id,
                    requestApproval = requestApproval
                )
                if (!outcome.success) anyToolError = true
                if (call.tool.lowercase() in mutatingWriteTools || call.tool.lowercase() in setOf("run_diagnostics", "build_and_verify_app", "save_memory")) {
                    performedMutatingOrDiagTool = true
                }

                val batchPaths = if (call.tool.equals("batch_write_files", true)) {
                    (call.args["files"] as? JsonArray)?.mapNotNull { elem ->
                        ((elem as? JsonObject)?.get("path") as? JsonPrimitive)?.content
                    }.orEmpty()
                } else emptyList()

                val trace = AgentToolTrace(
                    stepIndex = cycle,
                    toolName = outcome.toolName,
                    argsSummary = outcome.argsSummary,
                    status = if (outcome.success) "SUCCESS" else "ERROR",
                    outputSummary = outcome.output,
                    durationMs = outcome.durationMs,
                    projectId = outcome.projectId,
                    filePath = outcome.filePath,
                    agentId = activeAgent.id,
                    taskId = currentTask?.id,
                    workflowId = outcome.workflowId,
                    bundlePath = outcome.bundlePath
                )
                cycleTraces.add(trace)
                aggregator.recordTrace(trace, batchPaths)
                toolObs.append("[${trace.toolName} | ${trace.status}]: ${outcome.output.take(3000)}\n\n")
            }

            if (cycleTraces.isNotEmpty()) {
                chatDao.upsertMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = conversation.id,
                        role = "TOOL",
                        content = cycleTraces.joinToString("\n") {
                            "• ${it.toolName}(${it.argsSummary}) -> ${it.status}: ${it.outputSummary.lines().firstOrNull().orEmpty()}"
                        },
                        modelLabel = "${activeAgent.name} · Tools (Cycle $cycle)",
                        toolCallsJson = json.encodeToString(cycleTraces)
                    )
                )
            }

            // Evaluate task status & recovery for this cycle
            val updatedProject = resolveActiveProject(session.projectId)
            val cycleDuration = System.currentTimeMillis() - cycleStartedAt
            val errorNote = buildString {
                if (!normalizedBatch.parseWarning.isNullOrBlank()) append(normalizedBatch.parseWarning).append(" ")
                if (prematureDone) append("Rejected premature completion claim while ${summaryBefore.remaining} task(s) remain. ")
                if (anyToolError) {
                    append(cycleTraces.filter { it.status == "ERROR" }.joinToString("; ") { "${it.toolName}: ${it.outputSummary.take(160)}" })
                }
                if (duplicateSkipped) append("Duplicate tool loop skipped.")
            }.trim()

            var cycleStatus = "SUCCESS"
            if (!normalizedBatch.parseWarning.isNullOrBlank()) {
                cycleStatus = "RECOVERING"
                val plan = errorRecoveryEngine.planRecovery(
                    FailureCategory.TRUNCATED_JSON,
                    currentTask?.retryCount ?: 0,
                    currentTask?.maxRetries ?: 3,
                    normalizedBatch.parseWarning
                )
                prevErrorsWarnings = plan.correctiveDirective
                nextRecommendedAction = "Re-emit clean, smaller tool_call JSON for '${currentTask?.title.orEmpty()}'"
                if (currentTask != null) {
                    stateManager.taskQueue.markFailedForRetry(currentTask.id, normalizedBatch.parseWarning)
                }
            } else if (prematureDone) {
                cycleStatus = "WARNING"
                val plan = errorRecoveryEngine.planRecovery(
                    FailureCategory.NO_TOOL_CALL_PREMATURE,
                    0,
                    3,
                    "${summaryBefore.remaining} task(s) remaining"
                )
                prevErrorsWarnings = plan.correctiveDirective
                nextRecommendedAction = "Continue executing '${currentTask?.title ?: "remaining tasks"}'"
                // Keep task PENDING (not completed!) so the engine actually performs the work
                if (currentTask != null) {
                    stateManager.taskQueue.markFailedForRetry(currentTask.id, "Premature completion claim rejected")
                }
            } else if (anyToolError) {
                cycleStatus = "RECOVERING"
                val errCat = if (errorNote.contains("ERROR", true) && errorNote.contains("diag", true)) {
                    FailureCategory.STATIC_DIAGNOSTIC_ERROR
                } else FailureCategory.TOOL_ERROR
                val plan = errorRecoveryEngine.planRecovery(
                    errCat,
                    currentTask?.retryCount ?: 0,
                    currentTask?.maxRetries ?: 3,
                    errorNote
                )
                prevErrorsWarnings = plan.correctiveDirective
                if (currentTask != null) {
                    stateManager.taskQueue.markFailedForRetry(currentTask.id, errorNote)
                }
                // If static diagnostics failed on a workspace file, explicitly queue Debugging Agent
                if (plan.assignDebuggingAgent && updatedProject != null) {
                    val v = completionVerifier.verify(refreshedTasks, updatedProject)
                    if (v.affectedFiles.isNotEmpty()) {
                        val fixTask = decompositionEngine.buildFixTask(
                            sessionId = session.id,
                            sequenceOrder = refreshedTasks.size,
                            title = "Fix Errors in ${v.affectedFiles.first()}",
                            errorDetail = v.issues.joinToString("\n"),
                            targetFiles = v.affectedFiles
                        )
                        val insertedFix = stateManager.taskQueue.appendDynamicTask(fixTask)
                        if (currentTask != null) {
                            stateManager.taskQueue.addDependency(currentTask.id, insertedFix.id)
                        }
                        nextRecommendedAction = "Debugging Agent fixes errors in ${v.affectedFiles.first()}"
                    } else {
                        nextRecommendedAction = "Retry '${currentTask?.title.orEmpty()}' with error fix"
                    }
                } else {
                    nextRecommendedAction = "Retry '${currentTask?.title.orEmpty()}' addressing tool error"
                }
            } else if (currentTask != null) {
                // Task succeeded in this cycle (either executed tools cleanly or completed non-mutating reasoning task)
                val taskSummary = if (cycleTraces.isNotEmpty()) {
                    cycleTraces.joinToString("; ") { "${it.toolName}(${it.argsSummary})=${it.status}" }
                } else {
                    normalizedBatch.narrativeText.take(240).ifBlank { "Executed by ${activeAgent.name}" }
                }
                stateManager.taskQueue.markCompleted(
                    taskId = currentTask.id,
                    summary = taskSummary,
                    verificationNote = if (performedMutatingOrDiagTool) "Tool-verified" else "Reasoning completed"
                )
                prevErrorsWarnings = ""
                val nextReady = stateManager.taskQueue.nextExecutableTask(session.id)
                nextRecommendedAction = if (nextReady != null) {
                    "Proceed to #${nextReady.sequenceOrder + 1}: ${nextReady.title}"
                } else {
                    "Run final ProjectCompletionVerifier diagnostics & build check"
                }
            }

            prevOperationSummary = "Cycle $cycle (${activeAgent.name}): ${cycleTraces.size} tool(s) executed; task '${currentTask?.title ?: "General"}'."
            prevToolResultsSummary = toolObs.toString().ifBlank { normalizedBatch.narrativeText.take(600) }
            aggregator.recordCycleSummary(prevOperationSummary)

            stateManager.appendCycleLog(
                sessionId = session.id,
                cycleNumber = cycle,
                phase = phase,
                agentId = activeAgent.id,
                agentName = activeAgent.name,
                modelName = currentModel.displayName,
                toolName = cycleTraces.lastOrNull()?.toolName,
                actionSummary = prevOperationSummary,
                toolResultSummary = prevToolResultsSummary.take(500),
                errorsAndWarnings = errorNote,
                nextRecommendedAction = nextRecommendedAction,
                status = cycleStatus,
                durationMs = cycleDuration
            )

            workingMessages.add(
                ChatPromptMessage(
                    role = "assistant",
                    content = modelResp.rawText.ifBlank { "[Executed ${cycleTraces.size} tool call(s)]" }
                )
            )

            val afterTasks = stateManager.taskQueue.getTasks(session.id)
            session = session.copy(
                activeToolName = cycleTraces.lastOrNull()?.toolName,
                lastCycleSummary = prevOperationSummary,
                nextRecommendedAction = nextRecommendedAction,
                lastError = errorNote.ifBlank { null },
                totalTokensUsed = totalTokens,
                totalCostUsd = totalCost
            )
            stateManager.updateSession(session)

            onIterationCheckpoint?.invoke(cycle, prevOperationSummary)
            publishMonitorSnapshot(
                session = session,
                tasks = afterTasks,
                aggregator = aggregator,
                isRunning = true,
                currentActivity = prevOperationSummary,
                onProgress = onProgress
            )

            telemetryDao.insertLog(
                ExecutionLogEntity(
                    id = UUID.randomUUID().toString(),
                    level = if (cycleStatus == "RECOVERING") "WARN" else "INFO",
                    sourceModule = "autonomous-engine",
                    message = "Cycle $cycle [$phase] ${activeAgent.name}: $prevOperationSummary"
                )
            )
        }

        // Update conversation totals
        chatDao.upsertConversation(
            conversation.copy(
                totalTokens = conversation.totalTokens + totalTokens,
                estimatedCostUsd = conversation.estimatedCostUsd + totalCost,
                updatedAt = System.currentTimeMillis()
            )
        )
        onStreamingDelta("")
        return stateManager.getSession(session.id) ?: session
    }

    private suspend fun resolveActiveProject(sessionProjectId: String?): ProjectEntity? {
        if (!sessionProjectId.isNullOrBlank()) {
            projectDao.getProject(sessionProjectId)?.let { return it }
        }
        val settingsProj = settingsDao.getSettingsOnce()?.activeProjectId
        return if (!settingsProj.isNullOrBlank()) projectDao.getProject(settingsProj) else null
    }

    private fun buildWorkspaceStateSummary(project: ProjectEntity?): String {
        if (project == null) return "No project workspace attached yet (tools will auto-create or select active project if needed)."
        val root = File(project.rootPath)
        val files = if (root.exists()) {
            root.walkTopDown()
                .filter { it.isFile && !it.path.contains("${File.separator}.devos-git${File.separator}") }
                .take(40)
                .map { it.relativeTo(root).path }
                .toList()
        } else emptyList()
        return "Project '${project.name}' (${project.primaryLanguage}) | Files (${files.size}): ${files.joinToString(", ").ifBlank { "empty" }}"
    }

    private fun inferPhase(task: ExecutionTaskEntity?, cycle: Int): String {
        if (task == null) return "VERIFY"
        return when (task.category.uppercase()) {
            "ARCHITECTURE", "PLAN", "RESEARCH" -> if (cycle == 1) "ARCHITECT" else "PLAN"
            "TESTING", "QA" -> "TEST"
            "DEBUGGING" -> "RECOVER"
            "DOCUMENTATION", "DEPLOYMENT" -> "VERIFY"
            else -> "EXECUTE"
        }
    }

    private suspend fun publishMonitorSnapshot(
        session: ExecutionSessionEntity,
        tasks: List<ExecutionTaskEntity>,
        aggregator: ResultAggregator,
        isRunning: Boolean,
        currentActivity: String,
        onProgress: (AgentLoopLiveProgress) -> Unit
    ) {
        val summary = stateManager.taskQueue.summarizeList(tasks)
        val timeline = stateManager.getCycleLogs(session.id)
        val telemetry = LiveExecutionTelemetry(
            sessionId = session.id,
            conversationId = session.conversationId,
            phase = session.currentPhase,
            isRunning = isRunning,
            isPaused = session.status == "PAUSED",
            endlessMode = session.endlessMode,
            currentCycle = session.currentCycle,
            maxCycles = session.maxCycles,
            waveNumber = (session.currentCycle / 6) + 1,
            startedAtMs = session.createdAt,
            activeAgentId = session.activeAgentId,
            activeAgentName = session.activeAgentName,
            activeModelName = session.activeModelName,
            activeToolName = session.activeToolName,
            currentActivity = currentActivity,
            completedTasksCount = summary.completed,
            remainingTasksCount = summary.remaining,
            failedTasksCount = summary.failed,
            totalTasksCount = summary.total,
            nextRecommendedAction = session.nextRecommendedAction,
            lastError = session.lastError,
            touchedFilesCount = aggregator.getModifiedFiles().size,
            recentFiles = aggregator.getModifiedFiles(),
            recentTraces = aggregator.getAllTraces(),
            tasks = tasks,
            timeline = timeline,
            tokensUsed = session.totalTokensUsed,
            estimatedCostUsd = session.totalCostUsd
        )
        executionMonitor.publish(telemetry)
        onProgress(telemetry.toLegacyLiveProgress())
    }

    private fun buildEngineSystemPrompt(project: ProjectEntity?, basePrompt: String): String = """
${basePrompt.ifBlank { "You are Personal AI Developer OS — Enterprise Autonomous Engineering Platform." }}

ACTIVE PROJECT: ${project?.let { "${it.name} (${it.primaryLanguage}, root=${it.rootPath})" } ?: "Auto-select or create project with create_project / write_file"}

AUTONOMOUS EXECUTION RULES:
1. You operate inside a multi-agent continuous execution engine. Each cycle receives structured state: Previous Operation Summary, Tool Results, Current Project State, Remaining Tasks, Agent Status, Errors/Warnings, and Next Recommended Action.
2. Execute concrete actions using EITHER native function calls OR fenced JSON `tool_call` blocks:
```tool_call
{"tool": "write_file", "args": {"path": "src/App.kt", "content": "..."}}
```
3. Never write stubs, placeholders, or TODOs. Inspect existing files (`list_files`, `read_file`, `read_files_batch`), implement complete code (`write_file`, `batch_write_files`, `patch_file`), run `run_diagnostics` and `build_and_verify_app`, and fix every error.
4. Never fabricate tool output or claim completion while tasks remain or diagnostics fail.
""".trimIndent()
}
