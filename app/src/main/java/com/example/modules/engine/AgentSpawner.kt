package com.example.modules.engine

import com.example.modules.core.database.AgentDao
import com.example.modules.core.database.AgentEntity
import com.example.modules.core.database.ExecutionTaskEntity
import org.json.JSONArray
import java.util.UUID

class AgentSpawner(
    private val agentDao: AgentDao
) {
    suspend fun resolveAgentForTask(
        task: ExecutionTaskEntity,
        projectId: String?
    ): AgentEntity {
        val allAgents = agentDao.getAgentsOnce()

        // 1. Direct ID match
        allAgents.firstOrNull { it.id == task.assignedAgentId }?.let { return it }

        // 2. Category -> canonical specialized built-in role mapping (all 14 enterprise roles)
        val mappedId = when (task.category.uppercase()) {
            "PLAN", "MANAGEMENT", "COORDINATION" -> "agent_main_manager"
            "ARCHITECTURE", "DESIGN_ARCH" -> "agent_architect"
            "RESEARCH", "ANALYSIS" -> "agent_researcher"
            "DATABASE", "SCHEMA", "SQL", "ROOM" -> "agent_database"
            "BACKEND", "API", "SERVER" -> "agent_backend"
            "FRONTEND", "WEB" -> "agent_frontend"
            "ANDROID", "MOBILE", "COMPOSE" -> "agent_android"
            "UI", "UIUX", "UX" -> "agent_uiux"
            "SECURITY", "AUDIT" -> "agent_security"
            "TESTING", "QA", "TEST" -> "agent_tester"
            "DEBUGGING", "FIX", "RECOVERY" -> "agent_debugger"
            "DOCUMENTATION", "DOCS" -> "agent_docs"
            "DEPLOYMENT", "BUILD", "RELEASE" -> "agent_deployment"
            else -> "agent_senior_dev"
        }

        allAgents.firstOrNull { it.id == mappedId }?.let { return it }
        if (task.assignedAgentId == "agent_senior_dev" || mappedId == "agent_senior_dev") {
            return spawnDynamicSpecialist(
                role = "Senior Developer",
                taskTitle = task.title,
                projectId = projectId,
                explicitId = "agent_senior_dev"
            )
        }
        allAgents.firstOrNull { it.id == "agent_developer" }?.let { return it }

        // 3. Dynamic Specialist Spawning when no built-in matches or missing in DB
        return spawnDynamicSpecialist(
            role = task.category,
            taskTitle = task.title,
            projectId = projectId,
            explicitId = task.assignedAgentId.takeIf { it.startsWith("agent_") }
        )
    }

    suspend fun spawnDynamicSpecialist(
        role: String,
        taskTitle: String,
        projectId: String?,
        explicitId: String? = null
    ): AgentEntity {
        val normalizedRole = role.trim().ifBlank { "Senior Specialist" }
        val existing = agentDao.getAgentsOnce().firstOrNull {
            (explicitId != null && it.id == explicitId) ||
                it.role.equals(normalizedRole, ignoreCase = true) ||
                it.name.contains(normalizedRole, ignoreCase = true)
        }
        if (existing != null) return existing

        val tools = listOf(
            "list_files",
            "read_file",
            "read_files_batch",
            "write_file",
            "batch_write_files",
            "patch_file",
            "search_code",
            "run_diagnostics",
            "query_memory",
            "save_memory",
            "build_and_verify_app"
        )
        val displayName = if (explicitId == "agent_senior_dev" || normalizedRole.equals("Senior Developer", true)) {
            "Senior Developer Agent"
        } else {
            "${normalizedRole.lowercase().replaceFirstChar { it.uppercase() }} Specialist Agent"
        }
        val agent = AgentEntity(
            id = explicitId ?: ("agent_dyn_" + UUID.randomUUID().toString().take(8)),
            name = displayName,
            role = normalizedRole,
            description = "Dynamically spawned autonomous specialist for: ${taskTitle.take(80)}",
            instructions = "Execute assigned $normalizedRole tasks completely inside the project workspace, run static diagnostics on every file edited, and never stop with placeholders.",
            isBuiltIn = false,
            projectScopeId = projectId,
            allowedToolsJson = JSONArray(tools).toString(),
            filePermissions = "WORKSPACE_WRITE",
            maxTokens = 8192,
            maxRetries = 3,
            approvalPolicy = "AUTO_SAFE",
            priority = 8,
            status = "IDLE"
        )
        agentDao.upsertAgent(agent)
        return agent
    }
}
