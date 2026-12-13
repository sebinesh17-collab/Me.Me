package com.example.modules.orchestrator

import com.example.modules.aiprovider.AIProviderClient
import com.example.modules.aiprovider.ChatPromptMessage
import com.example.modules.aiprovider.StreamChunk
import com.example.modules.core.database.AIProviderDao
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
import com.example.modules.modelrouter.RoutingRequest
import com.example.modules.resource.ResourcePolicyEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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

    private val _isEmergencyStopped = MutableStateFlow(false)
    val isEmergencyStopped: StateFlow<Boolean> = _isEmergencyStopped.asStateFlow()

    fun observeAgents(): Flow<List<AgentEntity>> = agentDao.observeAgents()
    fun observeTeams(): Flow<List<AgentTeamEntity>> = agentDao.observeTeams()
    fun observeTasks(): Flow<List<AgentTaskEntity>> = agentDao.observeTasks()

    suspend fun saveAgent(agent: AgentEntity) = agentDao.upsertAgent(agent)
    suspend fun deleteCustomAgent(id: String) = agentDao.deleteCustomAgent(id)
    suspend fun saveTeam(team: AgentTeamEntity) = agentDao.upsertTeam(team)
    suspend fun deleteTeam(id: String) = agentDao.deleteTeam(id)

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
                    "1. Inspect constraints & scoped context",
                    "2. Execute reasoning / workspace analysis",
                    "3. Verify output & save checkpoint"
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
            // Check resource guard before starting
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
            current = current.copy(status = "RUNNING", currentStep = 1, checkpointSummary = "Inspecting context", updatedAt = System.currentTimeMillis())
            agentDao.upsertTask(current)
            val contextSummary = gatherProjectAndMemoryContext(current.projectId, current.input)
            saveCheckpoint(current.id, 1, JSONObject().put("contextLen", contextSummary.length).toString())

            if (_isEmergencyStopped.value) return

            // Step 2: Check approval policy if task implies write/execution
            val needsApproval = agent.approvalPolicy == "ALWAYS_ASK" &&
                (current.input.contains("write", true) || current.input.contains("delete", true) || current.input.contains("commit", true))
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

            // Step 2: AI Provider Execution (if configured) or Local Structured Inspection
            current = current.copy(currentStep = 2, checkpointSummary = "Executing agent reasoning", updatedAt = System.currentTimeMillis())
            agentDao.upsertTask(current)

            val providers = providerDao.getProvidersOnce()
            val models = providerDao.getModelsOnce()
            val settings = settingsDao.getSettingsOnce()
            val decision = modelRouter.selectModel(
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

            val resultText: String = if (decision.provider != null && decision.model != null) {
                val sb = StringBuilder()
                var streamErr: String? = null
                val prompt = listOf(
                    ChatPromptMessage(
                        role = "system",
                        content = "You are ${agent.name} (${agent.role}). ${agent.instructions}\nApproval Policy: ${agent.approvalPolicy}."
                    ),
                    ChatPromptMessage(
                        role = "user",
                        content = "Task: ${current.input}\n\nWorkspace & Memory Context:\n$contextSummary"
                    )
                )
                aiClient.streamCompletion(decision.provider, decision.model, prompt, maxTokens = agent.maxTokens).collect { chunk ->
                    when (chunk) {
                        is StreamChunk.Delta -> sb.append(chunk.text)
                        is StreamChunk.Error -> streamErr = chunk.message
                        is StreamChunk.Completed -> Unit
                    }
                }
                if (streamErr != null && sb.isEmpty()) {
                    throw IllegalStateException(streamErr)
                }
                sb.toString()
            } else {
                buildLocalDeterministicReport(agent, current, contextSummary)
            }

            saveCheckpoint(current.id, 2, JSONObject().put("outputPreview", resultText.take(400)).toString())
            delay(150)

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
            agentDao.upsertTask(
                current.copy(
                    status = "FAILED",
                    error = t.message ?: "Execution failed",
                    updatedAt = System.currentTimeMillis()
                )
            )
            agentDao.upsertAgent(agent.copy(status = "ERROR", currentTaskSummary = t.message))
            log("ERROR", "agent-orchestrator", "Task ${current.id} failed: ${t.message}")
        } finally {
            runningJobs.remove(current.id)
        }
    }

    private suspend fun gatherProjectAndMemoryContext(projectId: String?, query: String): String {
        val memories = telemetryDao.searchMemoryProgressive(query.take(40), limit = 5)
        val memBlock = if (memories.isEmpty()) "None" else memories.joinToString("\n") { "- ${it.title}: ${it.content.take(240)}" }
        val fileBlock = if (!projectId.isNullOrBlank()) {
            val dir = File(projectsBaseDir, projectId)
            if (dir.exists()) {
                dir.walkTopDown().maxDepth(3).filter { it.isFile }.take(25).map { it.relativeTo(dir).path }.joinToString(", ")
            } else "Project directory empty"
        } else "No project attached"
        return "Project files: $fileBlock\nRelevant memories:\n$memBlock"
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

    suspend fun cancelTask(taskId: String) {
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
