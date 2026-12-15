package com.example.modules.engine

import com.example.modules.aiprovider.AIProviderClient
import com.example.modules.aiprovider.ChatPromptMessage
import com.example.modules.aiprovider.StreamChunk
import com.example.modules.core.database.AIModelEntity
import com.example.modules.core.database.AIProviderEntity
import com.example.modules.core.database.ExecutionTaskEntity
import kotlinx.coroutines.flow.collect
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class DecompositionResult(
    val architectureSummary: String,
    val tasks: List<ExecutionTaskEntity>,
    val usedLlm: Boolean
)

class TaskDecompositionEngine(
    private val aiClient: AIProviderClient
) {
    suspend fun decomposeRequest(
        sessionId: String,
        userRequest: String,
        projectSummary: String,
        provider: AIProviderEntity?,
        model: AIModelEntity?
    ): DecompositionResult {
        if (provider != null && model != null) {
            val llmResult = runCatching {
                requestLlmPlan(sessionId, userRequest, projectSummary, provider, model)
            }.getOrNull()
            if (llmResult != null && llmResult.tasks.isNotEmpty()) {
                return llmResult
            }
        }
        return buildDeterministicArchitecturePlan(sessionId, userRequest, projectSummary)
    }

    private suspend fun requestLlmPlan(
        sessionId: String,
        userRequest: String,
        projectSummary: String,
        provider: AIProviderEntity,
        model: AIModelEntity
    ): DecompositionResult? {
        val systemPrompt = """
            You are a Principal Software Architect & Project Manager.
            Analyze the user's request and existing workspace context, then output ONLY valid JSON (no markdown commentary outside JSON) defining the complete multi-stage architecture and task dependency plan.
            JSON schema:
            {
              "architectureSummary": "concise system architecture overview",
              "tasks": [
                {
                  "title": "short task title",
                  "description": "detailed engineering requirements and acceptance criteria",
                  "category": "RESEARCH|ARCHITECTURE|DATABASE|BACKEND|FRONTEND|ANDROID|UIUX|SECURITY|TESTING|DEBUGGING|DOCUMENTATION|DEPLOYMENT|DEVELOPMENT",
                  "assignedAgentId": "agent_architect|agent_senior_dev|agent_frontend|agent_backend|agent_android|agent_database|agent_uiux|agent_security|agent_tester|agent_debugger|agent_researcher|agent_docs|agent_deployment",
                  "dependsOnIndices": [0],
                  "targetFiles": ["path/File.kt"]
                }
              ]
            }
            Rules:
            - Break non-trivial requests into clear modular tasks covering planning/architecture, core implementation, UI/integration, security, QA/tests, diagnostics/verification, and docs.
            - Keep simple 1-step questions concise (2-3 tasks max including verification).
        """.trimIndent()

        val userMsg = """
            USER REQUEST:
            $userRequest

            WORKSPACE CONTEXT:
            $projectSummary
        """.trimIndent()

        val sb = StringBuilder()
        var err: String? = null
        aiClient.streamCompletion(
            provider = provider,
            model = model,
            messages = listOf(
                ChatPromptMessage("system", systemPrompt),
                ChatPromptMessage("user", userMsg)
            ),
            maxTokens = 4096
        ).collect { chunk ->
            when (chunk) {
                is StreamChunk.Delta -> sb.append(chunk.text)
                is StreamChunk.Completed -> if (sb.isEmpty() && chunk.fullText.isNotEmpty()) sb.append(chunk.fullText)
                is StreamChunk.Error -> err = chunk.message
            }
        }

        if (err != null && sb.isBlank()) return null
        val parsed = parsePlanJson(sessionId, sb.toString()) ?: return null
        // Always ensure a final QA / Diagnostics verification task exists at the tail
        val hasVerification = parsed.tasks.any {
            it.category.uppercase() in setOf("TESTING", "QA", "SECURITY", "DEBUGGING") ||
                it.title.contains("verify", true) || it.title.contains("test", true)
        }
        val finalTasks = if (hasVerification) {
            parsed.tasks
        } else {
            val prevIds = parsed.tasks.map { it.id }
            parsed.tasks + ExecutionTaskEntity(
                id = "task_${sessionId}_verify_${UUID.randomUUID().toString().take(4)}",
                sessionId = sessionId,
                sequenceOrder = parsed.tasks.size,
                title = "Run Static Diagnostics & Verify Complete Deliverable",
                description = "Run run_diagnostics and build_and_verify_app across all workspace files, fix any issues found, and confirm completion criteria.",
                category = "TESTING",
                assignedAgentId = "agent_tester",
                assignedAgentName = "Testing Agent",
                dependsOnIdsJson = JSONArray(prevIds).toString()
            )
        }
        return parsed.copy(tasks = finalTasks, usedLlm = true)
    }

    fun parsePlanJson(sessionId: String, raw: String): DecompositionResult? {
        val cleaned = raw.trim()
            .removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val jsonSlice = if (cleaned.startsWith("{")) cleaned else {
            val start = cleaned.indexOf('{')
            val end = cleaned.lastIndexOf('}')
            if (start >= 0 && end > start) cleaned.substring(start, end + 1) else return null
        }

        return runCatching {
            val obj = JSONObject(jsonSlice)
            val arch = obj.optString("architectureSummary", "").takeIf { it != "null" }.orEmpty()
            val arr = obj.optJSONArray("tasks") ?: return null
            if (arr.length() == 0) return null

            val rawItems = (0 until arr.length()).mapNotNull { idx ->
                val item = arr.optJSONObject(idx) ?: return@mapNotNull null
                val title = item.optString("title", "").trim()
                if (title.isBlank() || title == "null") return@mapNotNull null
                val id = "task_${sessionId}_${idx}_${UUID.randomUUID().toString().take(4)}"
                Pair(id, item)
            }
            if (rawItems.isEmpty()) return null

            val tasks = rawItems.mapIndexed { idx, (id, item) ->
                val cat = item.optString("category", "DEVELOPMENT").uppercase().ifBlank { "DEVELOPMENT" }
                val agentId = item.optString("assignedAgentId", mapCategoryToAgentId(cat))
                    .takeIf { it.isNotBlank() && it != "null" } ?: mapCategoryToAgentId(cat)
                val depIndices = item.optJSONArray("dependsOnIndices")
                val depIds = mutableListOf<String>()
                if (depIndices != null) {
                    for (j in 0 until depIndices.length()) {
                        val depIdx = depIndices.optInt(j, -1)
                        if (depIdx in rawItems.indices && depIdx != idx) {
                            depIds.add(rawItems[depIdx].first)
                        }
                    }
                }
                val filesArr = item.optJSONArray("targetFiles")?.toString() ?: "[]"
                ExecutionTaskEntity(
                    id = id,
                    sessionId = sessionId,
                    sequenceOrder = idx,
                    title = item.optString("title").trim(),
                    description = item.optString("description", item.optString("title")).trim(),
                    category = cat,
                    assignedAgentId = agentId,
                    assignedAgentName = mapAgentDisplayName(agentId),
                    dependsOnIdsJson = JSONArray(depIds).toString(),
                    targetFilesJson = filesArr,
                    status = "PENDING"
                )
            }
            DecompositionResult(
                architectureSummary = arch.ifBlank { "Modular multi-agent architecture for ${tasks.size} tasks" },
                tasks = tasks,
                usedLlm = true
            )
        }.getOrNull()
    }

    fun buildDeterministicArchitecturePlan(
        sessionId: String,
        userRequest: String,
        projectSummary: String
    ): DecompositionResult {
        val reqLower = userRequest.lowercase()
        val tasks = mutableListOf<ExecutionTaskEntity>()

        fun addTask(
            title: String,
            desc: String,
            category: String,
            agentId: String,
            dependsOn: List<String> = emptyList(),
            targetFiles: List<String> = emptyList()
        ): String {
            val id = "task_${sessionId}_${tasks.size}_${UUID.randomUUID().toString().take(4)}"
            tasks.add(
                ExecutionTaskEntity(
                    id = id,
                    sessionId = sessionId,
                    sequenceOrder = tasks.size,
                    title = title,
                    description = desc,
                    category = category,
                    assignedAgentId = agentId,
                    assignedAgentName = mapAgentDisplayName(agentId),
                    dependsOnIdsJson = JSONArray(dependsOn).toString(),
                    targetFilesJson = JSONArray(targetFiles).toString(),
                    status = "PENDING"
                )
            )
            return id
        }

        val inspectId = addTask(
            title = "Inspect Workspace & Design Architecture",
            desc = "List existing workspace files, read specifications, and define module boundaries for: ${userRequest.take(240)}",
            category = "ARCHITECTURE",
            agentId = "agent_architect"
        )

        val implDeps = mutableListOf(inspectId)
        val hasDb = reqLower.contains("database") || reqLower.contains("sql") || reqLower.contains("room") ||
            reqLower.contains("entity") || reqLower.contains("schema") || reqLower.contains("storage")
        val hasApi = reqLower.contains("api") || reqLower.contains("server") || reqLower.contains("backend") ||
            reqLower.contains("endpoint") || reqLower.contains("auth") || reqLower.contains("platform")
        val hasUi = reqLower.contains("ui") || reqLower.contains("screen") || reqLower.contains("compose") ||
            reqLower.contains("frontend") || reqLower.contains("dashboard") || reqLower.contains("app") ||
            reqLower.contains("web") || reqLower.contains("design")
        val hasAndroid = reqLower.contains("android") || reqLower.contains("kotlin") || reqLower.contains("gradle") ||
            reqLower.contains("compose") || reqLower.contains("apk")

        val buildDeps = mutableListOf<String>()
        if (hasDb) {
            buildDeps += addTask(
                title = "Implement Data Models, Schemas & Persistence",
                desc = "Create strongly typed entities, DAOs/repositories, and lossless storage schemas.",
                category = "DATABASE",
                agentId = "agent_database",
                dependsOn = implDeps
            )
        }
        if (hasApi) {
            buildDeps += addTask(
                title = "Implement Backend Services & API Contracts",
                desc = "Implement core domain services, validation, API/network integration, and error handling.",
                category = "BACKEND",
                agentId = "agent_backend",
                dependsOn = implDeps
            )
        }
        val coreId = addTask(
            title = "Implement Core Application Logic & Modules",
            desc = "Write complete, modular production source files satisfying all functional requirements.",
            category = if (hasAndroid) "ANDROID" else "DEVELOPMENT",
            agentId = if (hasAndroid) "agent_android" else "agent_senior_dev",
            dependsOn = (implDeps + buildDeps).distinct()
        )
        val verifyDeps = mutableListOf(coreId)
        if (hasUi) {
            verifyDeps += addTask(
                title = "Build Responsive UI Components & State Flows",
                desc = "Implement complete user interface screens, state management, accessibility, and navigation.",
                category = if (reqLower.contains("web") || reqLower.contains("react")) "FRONTEND" else "UIUX",
                agentId = if (reqLower.contains("web") || reqLower.contains("react")) "agent_frontend" else "agent_uiux",
                dependsOn = listOf(coreId)
            )
        }
        val testId = addTask(
            title = "Write Tests, Run Diagnostics & Verify Workspace",
            desc = "Create unit/integration tests, run static diagnostics across all workspace files, fix any errors, and run build_and_verify_app.",
            category = "TESTING",
            agentId = "agent_tester",
            dependsOn = verifyDeps.distinct()
        )
        addTask(
            title = "Security Audit & Documentation Sign-off",
            desc = "Audit modified code for secret leaks/vulnerabilities, update README/docs if needed, and prepare verified completion report.",
            category = "DOCUMENTATION",
            agentId = "agent_docs",
            dependsOn = listOf(testId)
        )

        return DecompositionResult(
            architectureSummary = "Structured multi-agent engineering pipeline for '${userRequest.take(100)}' (${projectSummary.take(120)})",
            tasks = tasks,
            usedLlm = false
        )
    }

    fun buildFixTask(
        sessionId: String,
        sequenceOrder: Int,
        title: String,
        errorDetail: String,
        targetFiles: List<String> = emptyList()
    ): ExecutionTaskEntity = ExecutionTaskEntity(
        id = "task_${sessionId}_fix_${UUID.randomUUID().toString().take(5)}",
        sessionId = sessionId,
        sequenceOrder = sequenceOrder,
        title = title,
        description = errorDetail,
        category = "DEBUGGING",
        assignedAgentId = "agent_debugger",
        assignedAgentName = "Debugging Agent",
        targetFilesJson = JSONArray(targetFiles).toString(),
        status = "PENDING",
        maxRetries = 3
    )

    companion object {
        fun mapCategoryToAgentId(category: String): String = when (category.uppercase()) {
            "PLAN", "MANAGEMENT" -> "agent_main_manager"
            "ARCHITECTURE" -> "agent_architect"
            "RESEARCH" -> "agent_researcher"
            "DATABASE" -> "agent_database"
            "BACKEND" -> "agent_backend"
            "FRONTEND" -> "agent_frontend"
            "ANDROID" -> "agent_android"
            "UIUX", "UI" -> "agent_uiux"
            "SECURITY" -> "agent_security"
            "TESTING", "QA" -> "agent_tester"
            "DEBUGGING" -> "agent_debugger"
            "DOCUMENTATION" -> "agent_docs"
            "DEPLOYMENT" -> "agent_deployment"
            else -> "agent_senior_dev"
        }

        fun mapAgentDisplayName(agentId: String): String = when (agentId) {
            "agent_main_manager" -> "Project Manager Agent"
            "agent_architect" -> "Software Architect Agent"
            "agent_senior_dev", "agent_developer" -> "Senior Developer Agent"
            "agent_frontend" -> "Frontend Developer Agent"
            "agent_backend" -> "Backend Developer Agent"
            "agent_android" -> "Android Developer Agent"
            "agent_database" -> "Database Engineer Agent"
            "agent_uiux" -> "UI/UX Designer Agent"
            "agent_security" -> "Security Engineer Agent"
            "agent_tester" -> "QA Testing Agent"
            "agent_debugger" -> "Debugging Agent"
            "agent_researcher" -> "Research Agent"
            "agent_docs" -> "Documentation Agent"
            "agent_deployment" -> "Deployment Agent"
            else -> agentId
        }
    }
}
