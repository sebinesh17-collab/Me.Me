package com.example.modules.orchestrator

import com.example.modules.aiprovider.AIProviderClient
import com.example.modules.aiprovider.ChatPromptMessage
import com.example.modules.aiprovider.StreamChunk
import com.example.modules.core.database.AIProviderDao
import com.example.modules.core.database.APIUsageEntity
import com.example.modules.core.database.AgentDao
import com.example.modules.core.database.AgentEntity
import com.example.modules.core.database.AgentTaskEntity
import com.example.modules.core.database.AgentTeamEntity
import com.example.modules.core.database.ExecutionLogEntity
import com.example.modules.core.database.MemoryAndTelemetryDao
import com.example.modules.core.database.MemoryEntryEntity
import com.example.modules.core.database.NotificationEntity
import com.example.modules.core.database.SettingsDao
import com.example.modules.core.database.TaskCheckpointEntity
import com.example.modules.modelrouter.ChatMode
import com.example.modules.modelrouter.ModelRouter
import com.example.modules.modelrouter.RoutingDecision
import com.example.modules.modelrouter.RoutingRequest
import com.example.modules.resource.ResourcePolicyEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class AgentExecutionResult(
    val taskId: String,
    val agentId: String,
    val agentName: String,
    val status: String,
    val output: String,
    val error: String?,
    val durationMs: Long,
    val providerUsed: String? = null
)

data class AgentExecutionMonitorSnapshot(
    val task: AgentTaskEntity,
    val agent: AgentEntity?,
    val latestCheckpoint: TaskCheckpointEntity?
)

class AgentOrchestrator(
    private val agentDao: AgentDao,
    private val providerDao: AIProviderDao,
    private val settingsDao: SettingsDao,
    private val telemetryDao: MemoryAndTelemetryDao,
    private val aiClient: AIProviderClient,
    private val modelRouter: ModelRouter,
    private val resourcePolicyEngine: ResourcePolicyEngine,
    private val projectsBaseDir: File
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val runningJobs = ConcurrentHashMap<String, Job>()
    private val recentTaskSignatures = ConcurrentHashMap<String, Long>()
    @Volatile
    private var toolExecutionManager: com.example.modules.engine.ToolExecutionManager? = null

    private val _isEmergencyStopped = MutableStateFlow(false)
    val isEmergencyStopped: StateFlow<Boolean> = _isEmergencyStopped.asStateFlow()

    fun attachToolExecutionManager(manager: com.example.modules.engine.ToolExecutionManager) {
        toolExecutionManager = manager
    }

    fun observeAgents(): Flow<List<AgentEntity>> = agentDao.observeAgents()
    fun observeTeams(): Flow<List<AgentTeamEntity>> = agentDao.observeTeams()
    fun observeTasks(): Flow<List<AgentTaskEntity>> = agentDao.observeTasks()

    // --- Centralized Sub-Agent Execution API (Phase 5) ---

    suspend fun createAgent(
        name: String,
        role: String,
        description: String,
        instructions: String,
        allowedTools: List<String> = listOf("read_file", "list_files", "search_code", "query_memory"),
        filePermissions: String = "WORKSPACE_WRITE",
        approvalPolicy: String = "REQUIRE_FOR_WRITE",
        priority: Int = 6,
        maxRetries: Int = 2,
        timeLimitSeconds: Int = 300
    ): AgentEntity {
        val agent = AgentEntity(
            id = "agent_custom_" + UUID.randomUUID().toString().take(8),
            name = name.trim(),
            role = role.trim(),
            description = description.trim(),
            instructions = instructions.trim(),
            isBuiltIn = false,
            allowedToolsJson = JSONArray(allowedTools).toString(),
            filePermissions = filePermissions,
            approvalPolicy = approvalPolicy,
            priority = priority.coerceIn(1, 10),
            maxRetries = maxRetries.coerceIn(0, 5),
            timeLimitSeconds = timeLimitSeconds.coerceIn(15, 1800)
        )
        registerAgent(agent)
        return agent
    }

    suspend fun registerAgent(agent: AgentEntity) {
        require(agent.name.isNotBlank()) { "Agent name cannot be blank" }
        agentDao.upsertAgent(agent)
        log("INFO", "agent-api", "Registered agent '${agent.name}' (${agent.role})")
    }

    suspend fun saveAgent(agent: AgentEntity) = registerAgent(agent)
    suspend fun deleteCustomAgent(id: String) = agentDao.deleteCustomAgent(id)
    suspend fun saveTeam(team: AgentTeamEntity) = agentDao.upsertTeam(team)
    suspend fun deleteTeam(id: String) = agentDao.deleteTeam(id)

    suspend fun assignTask(
        agentId: String,
        title: String,
        input: String,
        projectId: String? = null,
        parentTaskId: String? = null
    ): AgentTaskEntity {
        val cleanInput = input.trim()
        require(cleanInput.isNotEmpty()) { "Task input cannot be empty" }
        val agent = agentDao.getAgent(agentId) ?: error("Agent '$agentId' is not registered")
        val task = AgentTaskEntity(
            id = "task_" + UUID.randomUUID().toString().take(8),
            parentTaskId = parentTaskId,
            agentId = agent.id,
            projectId = projectId ?: agent.projectScopeId,
            title = title.ifBlank { "${agent.name} Task" },
            input = cleanInput,
            executionPlanJson = JSONArray(
                listOf(
                    "1. Validate input & inspect approved project context",
                    "2. Execute reasoning with fallback provider resilience",
                    "3. Validate output & persist checkpoint + memory"
                )
            ).toString(),
            totalSteps = 3,
            status = "QUEUED"
        )
        agentDao.upsertTask(task)
        return task
    }

    suspend fun executeAgent(
        agentId: String,
        title: String,
        input: String,
        projectId: String? = null,
        parentTaskId: String? = null,
        awaitCompletion: Boolean = true
    ): AgentExecutionResult {
        val agent = agentDao.getAgent(agentId) ?: error("Agent '$agentId' not found")
        val task = assignTask(agent.id, title, input, projectId, parentTaskId)
        val start = System.currentTimeMillis()
        if (awaitCompletion) {
            executeTaskLifecycle(task, agent)
            val done = agentDao.getTask(task.id) ?: task
            return AgentExecutionResult(
                taskId = done.id,
                agentId = agent.id,
                agentName = agent.name,
                status = done.status,
                output = done.output,
                error = done.error,
                durationMs = System.currentTimeMillis() - start
            )
        } else {
            val job = scope.launch { executeTaskLifecycle(task, agent) }
            runningJobs[task.id] = job
            return AgentExecutionResult(
                taskId = task.id,
                agentId = agent.id,
                agentName = agent.name,
                status = "QUEUED",
                output = "",
                error = null,
                durationMs = 0L
            )
        }
    }

    suspend fun delegateTask(
        fromAgentId: String,
        toAgentId: String,
        parentTaskId: String?,
        title: String,
        input: String,
        projectId: String?,
        awaitCompletion: Boolean = true
    ): AgentExecutionResult {
        val caller = agentDao.getAgent(fromAgentId)
        val target = agentDao.getAgent(toAgentId)
            ?: agentDao.getAgentsOnce().firstOrNull {
                it.name.contains(toAgentId, ignoreCase = true) || it.role.contains(toAgentId, ignoreCase = true)
            }
            ?: error("Target sub-agent '$toAgentId' not found")
        val sharedContext = shareApprovedProjectContext(projectId, target.id)
        val enrichedInput = buildString {
            if (caller != null) append("Delegated by: ${caller.name} (${caller.role})\n")
            append("Objective: $input\n\n")
            append("Approved Context:\n$sharedContext")
        }
        log("INFO", "agent-delegation", "${caller?.name ?: fromAgentId} -> ${target.name}: $title")
        return executeAgent(
            agentId = target.id,
            title = title,
            input = enrichedInput,
            projectId = projectId,
            parentTaskId = parentTaskId,
            awaitCompletion = awaitCompletion
        )
    }

    suspend fun executeMultipleAgents(
        assignments: List<Triple<String, String, String>>, // (agentId, title, input)
        projectId: String?,
        allowLimitedParallel: Boolean = false
    ): List<AgentExecutionResult> = coroutineScope {
        val policy = resourcePolicyEngine.refreshTelemetry()
        val parallelCap = if (allowLimitedParallel && policy.concurrencyCap >= 2) 2 else 1
        if (parallelCap <= 1) {
            assignments.map { (agentId, title, input) ->
                if (_isEmergencyStopped.value) {
                    AgentExecutionResult("cancelled", agentId, agentId, "CANCELLED", "", "Emergency stop active", 0L)
                } else {
                    executeAgent(agentId, title, input, projectId, awaitCompletion = true)
                }
            }
        } else {
            val results = mutableListOf<AgentExecutionResult>()
            assignments.chunked(parallelCap).forEach { batch ->
                val batchResults = batch.map { (agentId, title, input) ->
                    async { executeAgent(agentId, title, input, projectId, awaitCompletion = true) }
                }.awaitAll()
                results.addAll(batchResults)
            }
            results
        }
    }

    suspend fun monitorExecution(taskId: String): AgentExecutionMonitorSnapshot? {
        val task = agentDao.getTask(taskId) ?: return null
        val agent = agentDao.getAgent(task.agentId)
        val cp = agentDao.getLatestCheckpoint(taskId)
        return AgentExecutionMonitorSnapshot(task, agent, cp)
    }

    suspend fun receiveResults(taskId: String): AgentExecutionResult? {
        val task = agentDao.getTask(taskId) ?: return null
        val agent = agentDao.getAgent(task.agentId)
        return AgentExecutionResult(
            taskId = task.id,
            agentId = task.agentId,
            agentName = agent?.name ?: task.agentId,
            status = task.status,
            output = task.output,
            error = task.error,
            durationMs = (task.updatedAt - task.createdAt).coerceAtLeast(0L)
        )
    }

    suspend fun retryFailedTask(taskId: String): AgentExecutionResult? {
        val task = agentDao.getTask(taskId) ?: return null
        val agent = agentDao.getAgent(task.agentId) ?: return null
        if (task.retryCount >= agent.maxRetries.coerceAtLeast(1)) {
            val err = "Retry limit reached (${task.retryCount}/${agent.maxRetries})"
            agentDao.upsertTask(task.copy(error = err, checkpointSummary = err, updatedAt = System.currentTimeMillis()))
            return receiveResults(taskId)
        }
        val diagnosticInput = if (!task.error.isNullOrBlank()) {
            "${task.input}\n\n[Previous Attempt Error — Analyze & Correct]: ${task.error}"
        } else task.input
        val updated = task.copy(
            input = diagnosticInput,
            status = "QUEUED",
            error = null,
            retryCount = task.retryCount + 1,
            checkpointSummary = "Retry #${task.retryCount + 1} with error analysis",
            updatedAt = System.currentTimeMillis()
        )
        agentDao.upsertTask(updated)
        executeTaskLifecycle(updated, agent)
        return receiveResults(taskId)
    }

    suspend fun shareApprovedProjectContext(projectId: String?, targetAgentId: String): String {
        val memories = if (!projectId.isNullOrBlank()) {
            telemetryDao.getScopedMemory("PROJECT", projectId, 6)
        } else {
            telemetryDao.searchMemoryProgressive("", 4)
        }
        val profile = if (!projectId.isNullOrBlank()) {
            telemetryDao.getProjectMemoryProfile(projectId)
        } else null
        val fileList = if (!projectId.isNullOrBlank()) {
            val dir = File(projectsBaseDir, projectId)
            if (dir.exists()) {
                dir.walkTopDown().maxDepth(3)
                    .filter { it.isFile && !it.path.contains(".devos-git") && !it.name.endsWith(".env") && !it.name.contains("secret", true) }
                    .take(30)
                    .map { it.relativeTo(dir).path }
                    .joinToString(", ")
            } else "Workspace directory empty"
        } else "No project attached"

        val redactedMemories = memories.joinToString("\n") {
            "- ${it.title}: ${redactSecrets(it.content.take(260))}"
        }.ifBlank { "None" }

        return buildString {
            append("Target Agent: $targetAgentId\n")
            append("Project Files: $fileList\n")
            profile?.let {
                append("Languages: ${it.languagesJson} | Frameworks: ${it.frameworksJson} | Build: ${it.lastBuildStatus}\n")
                if (it.dependenciesJson != "[]") append("Dependencies: ${it.dependenciesJson}\n")
                if (it.knownBugsJson != "[]") append("Known Issues: ${it.knownBugsJson}\n")
            }
            append("Scoped Memories:\n$redactedMemories")
        }
    }

    fun hasToolPermission(agent: AgentEntity, toolName: String): Boolean {
        val allowed = parseAllowedTools(agent)
        if (allowed.isEmpty()) return true
        if (toolName in allowed) return true
        // Write tools require WORKSPACE_WRITE or FULL_PROMPTED permission
        if (toolName in listOf("write_file", "patch_file", "delete_file", "git_commit") && agent.filePermissions == "READ_ONLY") {
            return false
        }
        return true
    }

    fun parseAllowedTools(agent: AgentEntity): List<String> = runCatching {
        val arr = JSONArray(agent.allowedToolsJson)
        (0 until arr.length()).map { arr.getString(it) }
    }.getOrDefault(emptyList())

    fun enqueueAndRunTask(
        agent: AgentEntity,
        title: String,
        input: String,
        projectId: String? = null,
        parentTaskId: String? = null
    ): AgentTaskEntity {
        _isEmergencyStopped.value = false
        val task = AgentTaskEntity(
            id = "task_" + UUID.randomUUID().toString().take(8),
            parentTaskId = parentTaskId,
            agentId = agent.id,
            projectId = projectId ?: agent.projectScopeId,
            title = title,
            input = input,
            executionPlanJson = JSONArray(
                listOf(
                    "1. Inspect constraints & approved project context",
                    "2. Execute reasoning with fallback providers",
                    "3. Validate output & save checkpoint"
                )
            ).toString(),
            totalSteps = 3,
            status = "QUEUED"
        )
        val job = scope.launch {
            agentDao.upsertTask(task)
            executeTaskLifecycle(task, agent)
        }
        runningJobs[task.id] = job
        return task
    }

    suspend fun runTeamSequentially(team: AgentTeamEntity, goal: String) {
        val agentIds = runCatching {
            val arr = JSONArray(team.agentIdsOrderedJson)
            (0 until arr.length()).map { arr.getString(it) }
        }.getOrDefault(emptyList())

        agentDao.upsertTeam(team.copy(status = "RUNNING"))
        var carryForwardContext = goal
        for (agentId in agentIds) {
            if (_isEmergencyStopped.value) break
            val agent = agentDao.getAgent(agentId) ?: continue
            val task = AgentTaskEntity(
                id = "task_" + UUID.randomUUID().toString().take(8),
                agentId = agent.id,
                projectId = team.sharedProjectId,
                title = "${team.name}: ${agent.name}",
                input = carryForwardContext,
                totalSteps = 3,
                status = "QUEUED"
            )
            agentDao.upsertTask(task)
            executeTaskLifecycle(task, agent)
            val completed = agentDao.getTask(task.id)
            if (completed?.status == "COMPLETED" && completed.output.isNotBlank()) {
                carryForwardContext = "Goal: $goal\n\nPrevious (${agent.name}) output:\n${completed.output.take(3000)}"
            } else if (completed?.status == "FAILED") {
                agentDao.upsertTeam(team.copy(status = "PAUSED"))
                return
            }
        }
        agentDao.upsertTeam(team.copy(status = "IDLE"))
    }

    private suspend fun executeTaskLifecycle(initialTask: AgentTaskEntity, agent: AgentEntity) {
        var current = initialTask
        try {
            // Input validation
            if (current.input.isBlank()) {
                agentDao.upsertTask(
                    current.copy(status = "FAILED", error = "Input validation failed: blank task prompt", updatedAt = System.currentTimeMillis())
                )
                return
            }

            // Duplicate task guard (identical agent + input within 12 seconds unless explicit retry)
            val signature = "${agent.id}:${current.projectId}:${current.input.trim().hashCode()}"
            val now = System.currentTimeMillis()
            val prevTs = recentTaskSignatures[signature]
            if (prevTs != null && (now - prevTs) < 12_000L && current.retryCount == 0 && current.permissionState != "OWNER_APPROVED") {
                current = current.copy(
                    status = "PAUSED",
                    checkpointSummary = "Duplicate task guard triggered — wait or approve to re-run",
                    updatedAt = now
                )
                agentDao.upsertTask(current)
                log("WARN", "loop-guard", "Duplicate task prevented for ${agent.name}: ${current.title}")
                return
            }
            recentTaskSignatures[signature] = now

            // Resource guard before starting
            val policyCheck = resourcePolicyEngine.canScheduleAgent(runningJobs.size)
            if (!policyCheck.allowed) {
                current = current.copy(
                    status = "PAUSED",
                    checkpointSummary = "Paused by Resource Guardian: ${policyCheck.reason}",
                    updatedAt = System.currentTimeMillis()
                )
                agentDao.upsertTask(current)
                log("WARN", "agent-orchestrator", "Task ${current.id} paused: ${policyCheck.reason}")
                return
            }

            agentDao.upsertAgent(agent.copy(status = "RUNNING", currentTaskSummary = current.title, lastActiveAt = System.currentTimeMillis()))

            // Step 1: Context & Workspace Inspection + Checkpoint
            current = current.copy(status = "RUNNING", currentStep = 1, checkpointSummary = "Inspecting approved project context", updatedAt = System.currentTimeMillis())
            agentDao.upsertTask(current)
            val contextSummary = shareApprovedProjectContext(current.projectId, agent.id)
            saveCheckpoint(current.id, 1, JSONObject().put("contextLen", contextSummary.length).toString())

            if (_isEmergencyStopped.value) return

            // Step 2: Check approval policy if task implies write/execution
            val needsApproval = agent.approvalPolicy == "ALWAYS_ASK" &&
                (current.input.contains("write", true) || current.input.contains("delete", true) ||
                    current.input.contains("commit", true) || current.input.contains("deploy", true))
            if (needsApproval && current.permissionState != "OWNER_APPROVED") {
                current = current.copy(
                    status = "AWAITING_APPROVAL",
                    currentStep = 2,
                    checkpointSummary = "Waiting for owner approval (${agent.approvalPolicy})",
                    updatedAt = System.currentTimeMillis()
                )
                agentDao.upsertTask(current)
                agentDao.upsertAgent(agent.copy(status = "AWAITING_APPROVAL"))
                telemetryDao.insertNotification(
                    NotificationEntity(
                        id = UUID.randomUUID().toString(),
                        category = "APPROVAL",
                        title = "Approval Needed: ${agent.name}",
                        message = current.title,
                        relatedTaskId = current.id,
                        requiresAction = true
                    )
                )
                return
            }

            // Step 2: AI Provider Execution with Fallback Chain + Time Budget
            current = current.copy(currentStep = 2, checkpointSummary = "Executing agent reasoning", updatedAt = System.currentTimeMillis())
            agentDao.upsertTask(current)

            val providers = providerDao.getProvidersOnce()
            val models = providerDao.getModelsOnce()
            val settings = settingsDao.getSettingsOnce()
            val chain = modelRouter.selectModelChain(
                RoutingRequest(
                    mode = ChatMode.AGENT,
                    estimatedContextTokens = 2048,
                    requiresTools = true,
                    explicitProviderId = agent.providerId,
                    explicitModelId = agent.modelId
                ),
                providers,
                models,
                settings
            )

            val timeBudgetMs = agent.timeLimitSeconds.coerceIn(15, 900) * 1000L
            val resultText: String = if (chain.isNotEmpty()) {
                val prompt = mutableListOf(
                    ChatPromptMessage(
                        role = "system",
                        content = "You are ${agent.name} (${agent.role}). ${agent.instructions}\n" +
                            "File Permissions: ${agent.filePermissions} | Approval Policy: ${agent.approvalPolicy}.\n" +
                            "To inspect or edit workspace files, emit native function calls or ```tool_call\n{\"tool\": \"...\", \"args\": {...}}\n``` blocks."
                    ),
                    ChatPromptMessage(
                        role = "user",
                        content = "Task: ${current.input}\n\nWorkspace & Memory Context:\n$contextSummary"
                    )
                )
                val out = withTimeoutOrNull(timeBudgetMs) {
                    val toolMgr = toolExecutionManager
                    if (toolMgr == null) {
                        executeWithFallbackChain(chain, prompt, agent.maxTokens)
                    } else {
                        executeAgentToolLoop(chain, agent, current.id, prompt, toolMgr)
                    }
                } ?: error("Agent time budget exceeded (${agent.timeLimitSeconds}s)")
                out
            } else {
                buildLocalDeterministicReport(agent, current, contextSummary)
            }

            // Output validation
            if (resultText.isBlank()) {
                error("Output validation failed: empty response received from AI provider")
            }

            saveCheckpoint(current.id, 2, JSONObject().put("outputPreview", resultText.take(400)).toString())
            delay(100)

            // Step 3: Verification & Memory Persistence
            current = current.copy(
                currentStep = 3,
                status = "COMPLETED",
                output = resultText,
                checkpointSummary = "Verified & completed",
                updatedAt = System.currentTimeMillis()
            )
            agentDao.upsertTask(current)
            agentDao.upsertAgent(agent.copy(status = "IDLE", currentTaskSummary = null, lastActiveAt = System.currentTimeMillis()))
            telemetryDao.upsertMemory(
                MemoryEntryEntity(
                    id = "mem_${current.id}",
                    scope = if (current.projectId != null) "PROJECT" else "AGENT",
                    scopeId = current.projectId ?: agent.id,
                    title = "${agent.name}: ${current.title.take(60)}",
                    content = resultText.take(1500),
                    keywords = "${agent.role} ${current.title}",
                    importance = 6
                )
            )
            log("INFO", "agent-orchestrator", "Task ${current.id} completed by ${agent.name}")
        } catch (t: Throwable) {
            val errMsg = t.message ?: "Execution failed"
            val updated = current.copy(
                status = "FAILED",
                error = errMsg,
                checkpointSummary = "Failed (retry ${current.retryCount}/${agent.maxRetries}): ${errMsg.take(80)}",
                updatedAt = System.currentTimeMillis()
            )
            agentDao.upsertTask(updated)
            agentDao.upsertAgent(agent.copy(status = "ERROR", currentTaskSummary = errMsg.take(120)))
            log("ERROR", "agent-orchestrator", "Task ${current.id} failed: $errMsg")

            // Automatic retry with error analysis if retries remain and emergency stop is off
            if (!_isEmergencyStopped.value && updated.retryCount < agent.maxRetries && !errMsg.contains("budget exceeded", true)) {
                log("INFO", "agent-orchestrator", "Auto-retrying task ${updated.id} with error diagnosis...")
                retryFailedTask(updated.id)
            }
        } finally {
            runningJobs.remove(current.id)
        }
    }

    private suspend fun executeWithFallbackChain(
        chain: List<RoutingDecision>,
        prompt: List<ChatPromptMessage>,
        maxTokens: Int
    ): String {
        var lastErr = "No providers succeeded"
        for ((idx, decision) in chain.withIndex()) {
            val provider = decision.provider ?: continue
            val model = decision.model ?: continue
            val sb = StringBuilder()
            var streamErr: String? = null
            var promptTokens = 0
            var completionTokens = 0
            var latencyMs = 0L
            var rateRemaining: Int? = null

            aiClient.streamCompletion(provider, model, prompt, maxTokens = maxTokens).collect { chunk ->
                when (chunk) {
                    is StreamChunk.Delta -> sb.append(chunk.text)
                    is StreamChunk.Completed -> {
                        if (sb.isEmpty() && chunk.fullText.isNotEmpty()) sb.append(chunk.fullText)
                        promptTokens = chunk.promptTokens
                        completionTokens = chunk.completionTokens
                        latencyMs = chunk.latencyMs
                        rateRemaining = chunk.rateLimitRemaining
                    }
                    is StreamChunk.Error -> streamErr = chunk.message
                }
            }

            val cost = (promptTokens / 1000.0) * model.inputCostPer1kUsd + (completionTokens / 1000.0) * model.outputCostPer1kUsd
            providerDao.insertUsage(
                APIUsageEntity(
                    id = UUID.randomUUID().toString(),
                    providerId = provider.id,
                    modelId = model.id,
                    promptTokens = promptTokens,
                    completionTokens = completionTokens,
                    estimatedCostUsd = cost,
                    latencyMs = latencyMs,
                    success = streamErr == null || sb.isNotEmpty(),
                    errorMessage = streamErr
                )
            )
            providerDao.upsert(
                provider.copy(
                    rateLimitRemaining = rateRemaining ?: provider.rateLimitRemaining,
                    lastError = streamErr
                )
            )

            if (sb.isNotEmpty()) {
                if (idx > 0) {
                    log("INFO", "model-failover", "Succeeded via fallback provider ${provider.name} (${model.displayName})")
                }
                return sb.toString()
            }
            lastErr = streamErr ?: "Empty output from ${provider.name}"
            log("WARN", "model-failover", "Provider ${provider.name} failed ($lastErr); trying next fallback...")
        }
        throw IllegalStateException(lastErr)
    }

    private suspend fun executeAgentToolLoop(
        chain: List<RoutingDecision>,
        agent: AgentEntity,
        taskId: String,
        messages: MutableList<ChatPromptMessage>,
        toolMgr: com.example.modules.engine.ToolExecutionManager
    ): String {
        val toolSpecs = toolMgr.defaultProviderTools()
        val traceLog = StringBuilder()
        var lastText = ""

        for (turn in 1..6) {
            if (_isEmergencyStopped.value) break
            var turnText = ""
            var nativeCalls = emptyList<com.example.modules.aiprovider.NativeToolCall>()
            var lastErr: String? = null

            for (decision in chain) {
                val provider = decision.provider ?: continue
                val model = decision.model ?: continue
                val sb = StringBuilder()
                var streamErr: String? = null
                var pTokens = 0
                var cTokens = 0
                var latency = 0L

                aiClient.streamCompletion(
                    provider = provider,
                    model = model,
                    messages = messages,
                    maxTokens = agent.maxTokens.coerceAtLeast(8192),
                    tools = if (provider.supportsTools && model.supportsTools) toolSpecs else emptyList()
                ).collect { chunk ->
                    when (chunk) {
                        is StreamChunk.Delta -> sb.append(chunk.text)
                        is StreamChunk.Completed -> {
                            if (sb.isEmpty() && chunk.fullText.isNotEmpty()) sb.append(chunk.fullText)
                            pTokens = chunk.promptTokens
                            cTokens = chunk.completionTokens
                            latency = chunk.latencyMs
                            nativeCalls = chunk.nativeToolCalls
                        }
                        is StreamChunk.Error -> streamErr = chunk.message
                    }
                }
                val cost = (pTokens / 1000.0) * model.inputCostPer1kUsd + (cTokens / 1000.0) * model.outputCostPer1kUsd
                providerDao.insertUsage(
                    APIUsageEntity(
                        id = UUID.randomUUID().toString(),
                        providerId = provider.id,
                        modelId = model.id,
                        promptTokens = pTokens,
                        completionTokens = cTokens,
                        estimatedCostUsd = cost,
                        latencyMs = latency,
                        success = streamErr == null || sb.isNotEmpty() || nativeCalls.isNotEmpty(),
                        errorMessage = streamErr
                    )
                )
                if (sb.isNotEmpty() || nativeCalls.isNotEmpty()) {
                    turnText = sb.toString()
                    break
                }
                lastErr = streamErr
            }

            if (turnText.isBlank() && nativeCalls.isEmpty()) {
                if (lastText.isNotBlank()) return lastText
                throw IllegalStateException(lastErr ?: "No providers succeeded")
            }

            val parsed = toolMgr.extractAllToolCalls(turnText, nativeCalls)
            if (parsed.narrativeText.isNotBlank()) {
                lastText = parsed.narrativeText
            }
            if (parsed.calls.isEmpty()) {
                return if (traceLog.isNotEmpty()) {
                    "${lastText.ifBlank { turnText }}\n\n[Executed Tools]\n$traceLog"
                } else {
                    lastText.ifBlank { turnText }
                }
            }

            val obs = StringBuilder()
            for (call in parsed.calls) {
                val outcome = toolMgr.executeWithGuards(agent = agent, call = call, taskId = taskId)
                val line = "${call.tool}(${outcome.argsSummary}) -> ${if (outcome.success) "SUCCESS" else "ERROR"}"
                traceLog.append("• ").append(line).append("\n")
                obs.append("[$line]\n${outcome.output.take(2500)}\n\n")
            }
            messages.add(ChatPromptMessage("assistant", turnText.ifBlank { "[Executed ${parsed.calls.size} tool(s)]" }))
            messages.add(ChatPromptMessage("user", "Tool Results (Turn $turn):\n$obs\nContinue or summarize final verified result."))
        }

        return if (traceLog.isNotEmpty()) {
            "${lastText.ifBlank { "Completed multi-turn agent task." }}\n\n[Executed Tools]\n$traceLog"
        } else lastText
    }

    private fun redactSecrets(text: String): String {
        return text
            .replace(Regex("(sk-[A-Za-z0-9_-]{10,})"), "[REDACTED_KEY]")
            .replace(Regex("(AIza[A-Za-z0-9_-]{10,})"), "[REDACTED_KEY]")
            .replace(Regex("(ghp_[A-Za-z0-9]{10,})"), "[REDACTED_TOKEN]")
            .replace(Regex("(?i)(bearer\\s+)[A-Za-z0-9._-]{12,}"), "$1[REDACTED]")
    }

    private fun buildLocalDeterministicReport(agent: AgentEntity, task: AgentTaskEntity, contextSummary: String): String {
        return buildString {
            append("## ${agent.name} (${agent.role}) — Local Inspection Report\n\n")
            append("No active external AI provider key is currently configured, so local deterministic inspection ran instead.\n\n")
            append("**Task Input:** ${task.input}\n\n")
            append("**Inspected Context:**\n$contextSummary\n\n")
            append("**Next Action:** Configure an API key in Settings -> AI Providers to run full LLM reasoning with ${agent.name}.")
        }
    }

    suspend fun approveAndResumeTask(taskId: String) {
        val task = agentDao.getTask(taskId) ?: return
        val agent = agentDao.getAgent(task.agentId) ?: return
        val updated = task.copy(permissionState = "OWNER_APPROVED", status = "QUEUED")
        agentDao.upsertTask(updated)
        runningJobs[taskId] = scope.launch { executeTaskLifecycle(updated, agent) }
    }

    suspend fun pauseTask(taskId: String) {
        runningJobs.remove(taskId)?.cancel()
        val task = agentDao.getTask(taskId) ?: return
        agentDao.upsertTask(task.copy(status = "PAUSED", updatedAt = System.currentTimeMillis()))
        agentDao.getAgent(task.agentId)?.let {
            agentDao.upsertAgent(it.copy(status = "PAUSED"))
        }
    }

    suspend fun cancelTask(taskId: String) = cancelExecution(taskId)

    suspend fun cancelExecution(taskId: String) {
        runningJobs.remove(taskId)?.cancel()
        val task = agentDao.getTask(taskId) ?: return
        agentDao.upsertTask(task.copy(status = "CANCELLED", updatedAt = System.currentTimeMillis()))
        agentDao.getAgent(task.agentId)?.let {
            agentDao.upsertAgent(it.copy(status = "IDLE", currentTaskSummary = null))
        }
    }

    suspend fun pauseAll() {
        runningJobs.keys.toList().forEach { pauseTask(it) }
    }

    suspend fun emergencyStopAll() {
        _isEmergencyStopped.value = true
        runningJobs.values.forEach { it.cancel() }
        runningJobs.clear()
        agentDao.getUnfinishedTasks().forEach { task ->
            agentDao.upsertTask(task.copy(status = "PAUSED", checkpointSummary = "Emergency stopped by owner"))
        }
        agentDao.getAgentsOnce().filter { it.status == "RUNNING" }.forEach { agent ->
            agentDao.upsertAgent(agent.copy(status = "IDLE", currentTaskSummary = null))
        }
        log("SECURITY", "control-center", "Owner triggered Emergency Stop")
    }

    suspend fun resumeSafeTasks(): Int {
        _isEmergencyStopped.value = false
        val paused = agentDao.getUnfinishedTasks().filter { it.status == "PAUSED" || it.status == "QUEUED" }
        var resumed = 0
        for (task in paused) {
            if (!resourcePolicyEngine.canScheduleAgent(runningJobs.size).allowed) break
            val agent = agentDao.getAgent(task.agentId) ?: continue
            runningJobs[task.id] = scope.launch { executeTaskLifecycle(task, agent) }
            resumed++
        }
        return resumed
    }

    private suspend fun saveCheckpoint(taskId: String, step: Int, json: String) {
        agentDao.insertCheckpoint(
            TaskCheckpointEntity(
                id = "${taskId}_step_$step",
                taskId = taskId,
                stepIndex = step,
                stateJson = json
            )
        )
    }

    private suspend fun log(level: String, module: String, msg: String) {
        telemetryDao.insertLog(
            ExecutionLogEntity(
                id = UUID.randomUUID().toString(),
                level = level,
                sourceModule = module,
                message = msg
            )
        )
    }
}
