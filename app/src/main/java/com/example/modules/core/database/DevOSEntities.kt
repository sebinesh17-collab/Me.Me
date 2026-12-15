package com.example.modules.core.database

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "user_settings")
data class UserSettingsEntity(
    @PrimaryKey val id: Int = 1,
    val darkTheme: Boolean = true,
    val pinHash: String? = null,
    val pinEnabled: Boolean = false,
    val defaultChatMode: String = "NORMAL",
    val activeProjectId: String? = null,
    val activeProviderId: String? = null,
    val activeModelId: String? = null,
    val autoModelRouting: Boolean = true,
    val maxMonthlyBudgetUsd: Double = 25.0,
    val batteryLowThresholdPct: Int = 20,
    val ramLowThresholdMb: Int = 250,
    val maxConcurrentAgents: Int = 1,
    val maxCacheMb: Int = 100,
    val maxLogsMb: Int = 50,
    val maxTempMb: Int = 150,
    val termuxAuthorized: Boolean = false,
    val allowLowBatteryExecution: Boolean = true,
    val endlessModeDefault: Boolean = true,
    val customSystemPrompt: String = "You are Personal AI Developer OS — a Principal Software Architect and Autonomous Systems Engineering Platform responsible for designing, implementing, testing, and verifying complete, production-grade multi-file software platforms end to end with zero placeholders."
)

@Entity(tableName = "ai_providers")
data class AIProviderEntity(
    @PrimaryKey val id: String,
    val name: String,
    val providerType: String, // OPENAI, ANTHROPIC, GEMINI, NVIDIA, OPENROUTER, CUSTOM
    val baseUrl: String,
    val encryptedApiKey: String,
    val apiKeyPreview: String,
    val isEnabled: Boolean = true,
    val timeoutSeconds: Int = 60,
    val maxRetries: Int = 2,
    val defaultMaxTokens: Int = 8192,
    val supportsStreaming: Boolean = true,
    val supportsTools: Boolean = true,
    val supportsVision: Boolean = false,
    val rateLimitRemaining: Int? = null,
    val lastError: String? = null,
    val lastTestedAt: Long? = null,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "ai_models")
data class AIModelEntity(
    @PrimaryKey val id: String,
    val providerId: String,
    val modelIdentifier: String,
    val displayName: String,
    val contextWindow: Int = 128000,
    val maxOutputTokens: Int = 4096,
    val supportsVision: Boolean = false,
    val supportsTools: Boolean = true,
    val supportsStreaming: Boolean = true,
    val inputCostPer1kUsd: Double = 0.0,
    val outputCostPer1kUsd: Double = 0.0,
    val tier: String = "BALANCED", // FAST, BALANCED, REASONING, CODING
    val isEnabled: Boolean = true
)

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String,
    val title: String,
    val folder: String = "General",
    val isPinned: Boolean = false,
    val mode: String = "NORMAL",
    val projectId: String? = null,
    val systemInstructions: String = "",
    val selectedProviderId: String? = null,
    val selectedModelId: String? = null,
    val secondaryModelId: String? = null,
    val totalTokens: Int = 0,
    val estimatedCostUsd: Double = 0.0,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "messages")
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val parentMessageId: String? = null,
    val branchIndex: Int = 0,
    val role: String, // USER, ASSISTANT, SYSTEM, TOOL
    val content: String,
    val modelLabel: String? = null,
    val attachmentsJson: String = "[]",
    val toolCallsJson: String = "[]",
    val tokenCount: Int = 0,
    val costUsd: Double = 0.0,
    val isBookmarked: Boolean = false,
    val isError: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val rootPath: String,
    val primaryLanguage: String = "Kotlin",
    val gitBranch: String = "main",
    val customInstructions: String = "",
    val isArchived: Boolean = false,
    val lastAutonomousReport: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "project_files")
data class ProjectFileEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val relativePath: String,
    val fileName: String,
    val language: String,
    val sizeBytes: Long,
    val sha256: String,
    val lastModified: Long = System.currentTimeMillis()
)

@Entity(tableName = "agents")
data class AgentEntity(
    @PrimaryKey val id: String,
    val name: String,
    val role: String,
    val description: String,
    val instructions: String,
    val isBuiltIn: Boolean = false,
    val providerId: String? = null,
    val modelId: String? = null,
    val allowedSkillsJson: String = "[]",
    val allowedPluginsJson: String = "[]",
    val allowedToolsJson: String = "[]",
    val memoryScope: String = "PROJECT",
    val projectScopeId: String? = null,
    val filePermissions: String = "READ_ONLY", // READ_ONLY, WORKSPACE_WRITE, FULL_PROMPTED
    val priority: Int = 5,
    val maxTokens: Int = 4096,
    val maxRetries: Int = 2,
    val timeLimitSeconds: Int = 300,
    val maxMemoryMb: Int = 128,
    val approvalPolicy: String = "REQUIRE_FOR_WRITE", // AUTO_SAFE, REQUIRE_FOR_WRITE, ALWAYS_ASK
    val status: String = "IDLE", // IDLE, RUNNING, PAUSED, AWAITING_APPROVAL, ERROR
    val currentTaskSummary: String? = null,
    val lastActiveAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "agent_teams")
data class AgentTeamEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val agentIdsOrderedJson: String,
    val dependenciesJson: String = "{}",
    val executionMode: String = "SEQUENTIAL", // SEQUENTIAL, LIMITED_PARALLEL
    val sharedProjectId: String? = null,
    val status: String = "IDLE", // IDLE, RUNNING, PAUSED, STOPPED
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "agent_tasks")
data class AgentTaskEntity(
    @PrimaryKey val id: String,
    val parentTaskId: String? = null,
    val agentId: String,
    val projectId: String? = null,
    val title: String,
    val input: String,
    val executionPlanJson: String = "[]",
    val currentStep: Int = 0,
    val totalSteps: Int = 1,
    val status: String = "QUEUED", // QUEUED, RUNNING, PAUSED, AWAITING_APPROVAL, COMPLETED, FAILED, CANCELLED
    val checkpointSummary: String = "",
    val output: String = "",
    val error: String? = null,
    val retryCount: Int = 0,
    val permissionState: String = "APPROVED_SAFE",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "task_checkpoints")
data class TaskCheckpointEntity(
    @PrimaryKey val id: String,
    val taskId: String,
    val stepIndex: Int,
    val stateJson: String,
    val isRecoverable: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "skills")
data class SkillEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val instructions: String,
    val author: String,
    val version: String,
    val license: String,
    val category: String,
    val sourceUrl: String,
    val localDirPath: String,
    val hasScripts: Boolean = false,
    val scriptPathsJson: String = "[]",
    val referencePathsJson: String = "[]",
    val dependenciesJson: String = "[]",
    val permissionsJson: String = "[]",
    val securityStatus: String = "REVIEWED",
    val isEnabled: Boolean = true,
    val isFavorite: Boolean = false,
    val installedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "skill_versions")
data class SkillVersionEntity(
    @PrimaryKey val id: String,
    val skillId: String,
    val version: String,
    val changelog: String,
    val shaDigest: String,
    val isPinned: Boolean = false,
    val recordedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "plugins")
data class PluginEntity(
    @PrimaryKey val id: String,
    val name: String,
    val version: String,
    val author: String,
    val description: String,
    val sourceType: String, // GITHUB, MCP, LOCAL, REGISTRY, API
    val endpointOrUri: String,
    val capabilitiesJson: String = "[]",
    val configJson: String = "{}",
    val isEnabled: Boolean = false,
    val lastTestResult: String? = null,
    val installedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "plugin_permissions")
data class PluginPermissionEntity(
    @PrimaryKey val id: String,
    val pluginId: String,
    val permissionKey: String, // NETWORK, FILE_READ, FILE_WRITE, PROJECT, TERMINAL, API, AGENT, WORKFLOW
    val isGranted: Boolean = false,
    val grantedAt: Long? = null
)

@Entity(tableName = "mcp_servers")
data class MCPServerEntity(
    @PrimaryKey val id: String,
    val name: String,
    val transport: String, // HTTP_SSE, JSON_RPC_HTTP, TERMUX_BRIDGE
    val endpointUrl: String,
    val encryptedAuthHeader: String = "",
    val connectionStatus: String = "DISCONNECTED", // DISCONNECTED, CONNECTING, CONNECTED, ERROR
    val capabilitiesJson: String = "{}",
    val toolsJson: String = "[]",
    val resourcesJson: String = "[]",
    val promptsJson: String = "[]",
    val lastError: String? = null,
    val lastConnectedAt: Long? = null
)

@Entity(tableName = "workflows")
data class WorkflowEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val projectId: String? = null,
    val version: Int = 1,
    val variablesJson: String = "{}",
    val edgesJson: String = "[]",
    val isTemplate: Boolean = false,
    val lastStatus: String = "IDLE",
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "workflow_nodes")
data class WorkflowNodeEntity(
    @PrimaryKey val id: String,
    val workflowId: String,
    val nodeType: String,
    val label: String,
    val configJson: String = "{}",
    val posX: Float = 100f,
    val posY: Float = 100f
)

@Entity(tableName = "workflow_executions")
data class WorkflowExecutionEntity(
    @PrimaryKey val id: String,
    val workflowId: String,
    val status: String, // RUNNING, PAUSED, COMPLETED, FAILED, CANCELLED
    val currentNodeId: String? = null,
    val nodeStatesJson: String = "{}",
    val contextDataJson: String = "{}",
    val errorDetails: String? = null,
    val startedAt: Long = System.currentTimeMillis(),
    val finishedAt: Long? = null
)

@Entity(tableName = "tool_definitions")
data class ToolDefinitionEntity(
    @PrimaryKey val id: String,
    val name: String,
    val source: String, // BUILTIN, SKILL, PLUGIN, MCP, TERMUX
    val description: String,
    val schemaJson: String,
    val requiredPermission: String,
    val isEnabled: Boolean = true
)

@Entity(tableName = "tool_executions")
data class ToolExecutionEntity(
    @PrimaryKey val id: String,
    val toolName: String,
    val taskId: String? = null,
    val inputSummary: String,
    val outputSummary: String,
    val status: String,
    val durationMs: Long,
    val executedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "memory_entries")
data class MemoryEntryEntity(
    @PrimaryKey val id: String,
    val scope: String, // CONVERSATION, PROJECT, AGENT, WORKFLOW, KNOWLEDGE
    val scopeId: String,
    val title: String,
    val content: String,
    val keywords: String,
    val importance: Int = 5,
    val isCompressed: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "notifications")
data class NotificationEntity(
    @PrimaryKey val id: String,
    val category: String, // AGENT, APPROVAL, THERMAL, STORAGE, SYSTEM
    val title: String,
    val message: String,
    val relatedTaskId: String? = null,
    val isRead: Boolean = false,
    val requiresAction: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "execution_logs")
data class ExecutionLogEntity(
    @PrimaryKey val id: String,
    val level: String, // INFO, WARN, ERROR, SECURITY
    val sourceModule: String,
    val message: String,
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(tableName = "resource_snapshots")
data class ResourceSnapshotEntity(
    @PrimaryKey val id: String,
    val availableRamMb: Long,
    val appHeapMb: Long,
    val thermalState: String,
    val batteryPercent: Int,
    val batteryTempC: Float,
    val isCharging: Boolean,
    val freeStorageMb: Long,
    val recordedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "api_usage")
data class APIUsageEntity(
    @PrimaryKey val id: String,
    val providerId: String,
    val modelId: String,
    val promptTokens: Int,
    val completionTokens: Int,
    val estimatedCostUsd: Double,
    val latencyMs: Long,
    val success: Boolean,
    val errorMessage: String? = null,
    val recordedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "backups")
data class BackupEntity(
    @PrimaryKey val id: String,
    val name: String,
    val projectId: String? = null,
    val filePath: String,
    val sizeBytes: Long,
    val includesSecrets: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "cloud_workspaces")
data class CloudWorkspaceEntity(
    @PrimaryKey val id: String,
    val name: String,
    val serverUrl: String,
    val encryptedAuthToken: String = "",
    val tokenPreview: String = "",
    val workspaceId: String = "default",
    val containerImage: String = "ubuntu-dev:24.04",
    val envVarsEncryptedJson: String = "{}",
    val isConnected: Boolean = false,
    val lastLatencyMs: Long = 0L,
    val lastSyncAt: Long? = null,
    val lastError: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "cloud_execution_logs")
data class CloudExecutionLogEntity(
    @PrimaryKey val id: String,
    val workspaceId: String,
    val projectId: String? = null,
    val operation: String, // SYNC, EXEC, BUILD, TEST, GIT, ARTIFACT
    val commandOrPath: String,
    val exitCode: Int = 0,
    val outputLog: String,
    val artifactUrl: String? = null,
    val durationMs: Long = 0L,
    val status: String, // SUCCESS, ERROR, RUNNING
    val executedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "project_memory_profiles")
data class ProjectMemoryProfileEntity(
    @PrimaryKey val projectId: String,
    val languagesJson: String = "[]",
    val frameworksJson: String = "[]",
    val dependenciesJson: String = "[]",
    val buildConfigSummary: String = "",
    val knownBugsJson: String = "[]",
    val decisionsSummary: String = "",
    val lastBuildStatus: String = "NOT_RUN",
    val completionPct: Int = 0,
    val lastIndexedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "workflow_schedules")
data class WorkflowScheduleEntity(
    @PrimaryKey val id: String,
    val workflowId: String,
    val triggerType: String = "INTERVAL", // INTERVAL, PROJECT_SAVE, TASK_COMPLETE
    val intervalMinutes: Long = 60L,
    val isEnabled: Boolean = true,
    val lastRunAt: Long? = null,
    val lastStatus: String = "IDLE"
)

@Entity(tableName = "queued_prompts")
data class QueuedPromptEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val projectId: String? = null,
    val title: String,
    val promptText: String,
    val researchFilePathsJson: String = "[]",
    val endlessMode: Boolean = true,
    val status: String = "QUEUED", // QUEUED, RUNNING, PAUSED, COMPLETED, FAILED, STOPPED
    val currentIteration: Int = 0,
    val lastStepSummary: String = "",
    val error: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "execution_sessions")
data class ExecutionSessionEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val projectId: String? = null,
    val rootRequest: String,
    val architectureSummary: String = "",
    val status: String = "ACTIVE", // ACTIVE, PAUSED, COMPLETED, FAILED, CANCELLED
    val currentPhase: String = "PLAN", // PLAN, DECOMPOSE, ARCHITECT, SPAWN, EXECUTE, TEST, VERIFY, RECOVER, REPORT
    val currentCycle: Int = 0,
    val maxCycles: Int = 200,
    val endlessMode: Boolean = true,
    val activeAgentId: String? = null,
    val activeAgentName: String = "Project Manager Agent",
    val activeModelName: String = "",
    val activeToolName: String? = null,
    val lastCycleSummary: String = "",
    val nextRecommendedAction: String = "Decompose request into tasks",
    val lastError: String? = null,
    val totalTokensUsed: Int = 0,
    val totalCostUsd: Double = 0.0,
    val verificationPassed: Boolean = false,
    val finalReport: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "execution_tasks")
data class ExecutionTaskEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val parentTaskId: String? = null,
    val sequenceOrder: Int = 0,
    val title: String,
    val description: String,
    val category: String = "DEVELOPMENT",
    val assignedAgentId: String = "agent_senior_dev",
    val assignedAgentName: String = "Senior Developer Agent",
    val dependsOnIdsJson: String = "[]",
    val targetFilesJson: String = "[]",
    val status: String = "PENDING", // PENDING, RUNNING, PAUSED, COMPLETED, FAILED, BLOCKED, CANCELLED
    val retryCount: Int = 0,
    val maxRetries: Int = 3,
    val resultSummary: String = "",
    val errorMessage: String? = null,
    val verificationNote: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "execution_cycle_logs")
data class ExecutionCycleLogEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val cycleNumber: Int,
    val phase: String,
    val agentId: String? = null,
    val agentName: String,
    val modelName: String,
    val toolName: String? = null,
    val actionSummary: String,
    val toolResultSummary: String = "",
    val errorsAndWarnings: String = "",
    val nextRecommendedAction: String = "",
    val status: String, // SUCCESS, WARNING, ERROR, RECOVERING, VERIFIED
    val durationMs: Long = 0L,
    val createdAt: Long = System.currentTimeMillis()
)

