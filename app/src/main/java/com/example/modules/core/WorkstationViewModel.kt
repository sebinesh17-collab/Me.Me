package com.example.modules.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.modules.aiprovider.ConnectionTestResult
import com.example.modules.aiprovider.ProviderType
import com.example.modules.background.AgentBackgroundWorker
import com.example.modules.background.AgentExecutionService
import com.example.modules.background.BackgroundEngineMonitor
import com.example.modules.background.BackgroundEngineStatus
import com.example.modules.background.WorkflowScheduleWorker
import com.example.modules.cloud.CloudExecResult
import com.example.modules.codeeditor.CodeDiagnostic
import com.example.modules.codeeditor.CodeEditorEngine
import com.example.modules.core.database.AIModelEntity
import com.example.modules.core.database.AIProviderEntity
import com.example.modules.core.database.APIUsageEntity
import com.example.modules.core.database.AgentEntity
import com.example.modules.core.database.AgentTaskEntity
import com.example.modules.core.database.AgentTeamEntity
import com.example.modules.core.database.BackupEntity
import com.example.modules.core.database.CloudExecutionLogEntity
import com.example.modules.core.database.CloudWorkspaceEntity
import com.example.modules.core.database.ExecutionLogEntity
import com.example.modules.core.database.MCPServerEntity
import com.example.modules.core.database.MemoryEntryEntity
import com.example.modules.core.database.NotificationEntity
import com.example.modules.core.database.PluginEntity
import com.example.modules.core.database.PluginPermissionEntity
import com.example.modules.core.database.ProjectEntity
import com.example.modules.core.database.ProjectFileEntity
import com.example.modules.core.database.ProjectMemoryProfileEntity
import com.example.modules.core.database.QueuedPromptEntity
import com.example.modules.core.database.SkillEntity
import com.example.modules.core.database.UserSettingsEntity
import com.example.modules.core.database.WorkflowEntity
import com.example.modules.core.database.WorkflowExecutionEntity
import com.example.modules.core.database.WorkflowNodeEntity
import com.example.modules.core.database.WorkflowScheduleEntity
import com.example.modules.git.GitCommitRecord
import com.example.modules.git.GitHubIssueItem
import com.example.modules.git.GitHubRepoSummary
import com.example.modules.git.GitStatusSummary
import com.example.modules.mcp.McpToolInfo
import com.example.modules.resource.DeviceResourceState
import com.example.modules.resource.StorageBreakdown
import com.example.modules.security.PinLockManager
import com.example.modules.security.SecurityScanReport
import com.example.modules.skillmarketplace.GitHubSkillCandidate
import com.example.modules.skillmarketplace.SkillInstallPreview
import com.example.modules.workflow.NodeExecutionTrace
import com.example.modules.workflow.WorkflowEdge
import com.example.modules.workflow.WorkflowNodeType
import com.example.modules.workflow.WorkflowValidationResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.io.File
import java.util.UUID

data class EditorTab(
    val relativePath: String,
    val content: String,
    val originalContent: String,
    val language: String,
    val isReadOnly: Boolean = false,
    val undoStack: List<String> = emptyList(),
    val redoStack: List<String> = emptyList()
)

class WorkstationViewModel(val container: AppContainer) : ViewModel() {
    val settings: StateFlow<UserSettingsEntity?> = container.database.settingsDao().observeSettings()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val providers: StateFlow<List<AIProviderEntity>> = container.database.aiProviderDao().observeProviders()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val models: StateFlow<List<AIModelEntity>> = container.database.aiProviderDao().observeModels()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val usageHistory: StateFlow<List<APIUsageEntity>> = container.database.aiProviderDao().observeUsage()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val agents: StateFlow<List<AgentEntity>> = container.agentOrchestrator.observeAgents()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val teams: StateFlow<List<AgentTeamEntity>> = container.agentOrchestrator.observeTeams()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val tasks: StateFlow<List<AgentTaskEntity>> = container.agentOrchestrator.observeTasks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val projects: StateFlow<List<ProjectEntity>> = container.projectManager.observeProjects()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val skills: StateFlow<List<SkillEntity>> = container.skillMarketplace.observeInstalledSkills()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val plugins: StateFlow<List<PluginEntity>> = container.pluginManager.observePlugins()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val mcpServers: StateFlow<List<MCPServerEntity>> = container.mcpClientManager.observeServers()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val workflows: StateFlow<List<WorkflowEntity>> = container.workflowEngine.observeWorkflows()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val workflowExecutions: StateFlow<List<WorkflowExecutionEntity>> = container.workflowEngine.observeExecutions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val memories: StateFlow<List<MemoryEntryEntity>> = container.memoryRepository.observeRecentMemories()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val notifications: StateFlow<List<NotificationEntity>> = container.database.memoryAndTelemetryDao().observeNotifications()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val logs: StateFlow<List<ExecutionLogEntity>> = container.database.memoryAndTelemetryDao().observeLogs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val backups: StateFlow<List<BackupEntity>> = container.backupManager.observeBackups()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val cloudWorkspaces: StateFlow<List<CloudWorkspaceEntity>> = container.cloudWorkspaceManager.observeWorkspaces()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val cloudLogs: StateFlow<List<CloudExecutionLogEntity>> = container.cloudWorkspaceManager.observeExecutionLogs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val projectMemoryProfiles: StateFlow<List<ProjectMemoryProfileEntity>> =
        container.database.memoryAndTelemetryDao().observeProjectMemoryProfiles()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val workflowSchedules: StateFlow<List<WorkflowScheduleEntity>> =
        container.database.cloudDao().observeWorkflowSchedules()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val queuedPrompts: StateFlow<List<QueuedPromptEntity>> =
        container.database.chatDao().observeQueuedPrompts()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val backgroundEngineStatus: StateFlow<BackgroundEngineStatus> = BackgroundEngineMonitor.status

    val resourceState: StateFlow<DeviceResourceState> = container.resourcePolicyEngine.state

    // Security PIN Lock Gate
    private val _isUnlocked = MutableStateFlow(true)
    val isUnlocked: StateFlow<Boolean> = _isUnlocked.asStateFlow()

    // Active Project & Files
    val selectedProjectId: StateFlow<String?> = container.activeProjectId.asStateFlow()

    private val _activeProjectFiles = MutableStateFlow<List<ProjectFileEntity>>(emptyList())
    val activeProjectFiles: StateFlow<List<ProjectFileEntity>> = _activeProjectFiles.asStateFlow()

    // Code Editor
    private val _editorTabs = MutableStateFlow<List<EditorTab>>(emptyList())
    val editorTabs: StateFlow<List<EditorTab>> = _editorTabs.asStateFlow()
    private val _activeTabIdx = MutableStateFlow(0)
    val activeTabIdx: StateFlow<Int> = _activeTabIdx.asStateFlow()
    private val _editorDiagnostics = MutableStateFlow<List<CodeDiagnostic>>(emptyList())
    val editorDiagnostics: StateFlow<List<CodeDiagnostic>> = _editorDiagnostics.asStateFlow()

    // Terminal
    private val _terminalOutput = MutableStateFlow("DevOS Terminal initialized. Type 'help' for workspace commands.\n")
    val terminalOutput: StateFlow<String> = _terminalOutput.asStateFlow()
    private val _terminalSession = MutableStateFlow("LOCAL") // LOCAL or TERMUX
    val terminalSession: StateFlow<String> = _terminalSession.asStateFlow()
    private val _pendingDangerousCommand = MutableStateFlow<Pair<String, SecurityScanReport>?>(null)
    val pendingDangerousCommand: StateFlow<Pair<String, SecurityScanReport>?> = _pendingDangerousCommand.asStateFlow()

    // Git & GitHub
    private val _gitStatus = MutableStateFlow<GitStatusSummary?>(null)
    val gitStatus: StateFlow<GitStatusSummary?> = _gitStatus.asStateFlow()
    private val _gitDiff = MutableStateFlow("")
    val gitDiff: StateFlow<String> = _gitDiff.asStateFlow()
    private val _gitLog = MutableStateFlow<List<GitCommitRecord>>(emptyList())
    val gitLog: StateFlow<List<GitCommitRecord>> = _gitLog.asStateFlow()
    private val _githubRepo = MutableStateFlow<GitHubRepoSummary?>(null)
    val githubRepo: StateFlow<GitHubRepoSummary?> = _githubRepo.asStateFlow()
    private val _githubFiles = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val githubFiles: StateFlow<List<Pair<String, String>>> = _githubFiles.asStateFlow()
    private val _githubIssues = MutableStateFlow<List<GitHubIssueItem>>(emptyList())
    val githubIssues: StateFlow<List<GitHubIssueItem>> = _githubIssues.asStateFlow()

    // Skill Marketplace
    private val _skillSearchResults = MutableStateFlow<List<GitHubSkillCandidate>>(emptyList())
    val skillSearchResults: StateFlow<List<GitHubSkillCandidate>> = _skillSearchResults.asStateFlow()
    private val _skillPreview = MutableStateFlow<SkillInstallPreview?>(null)
    val skillPreview: StateFlow<SkillInstallPreview?> = _skillPreview.asStateFlow()

    // Workflow Visual Editor
    private val _editingWorkflow = MutableStateFlow<WorkflowEntity?>(null)
    val editingWorkflow: StateFlow<WorkflowEntity?> = _editingWorkflow.asStateFlow()
    private val _editingNodes = MutableStateFlow<List<WorkflowNodeEntity>>(emptyList())
    val editingNodes: StateFlow<List<WorkflowNodeEntity>> = _editingNodes.asStateFlow()
    private val _editingEdges = MutableStateFlow<List<WorkflowEdge>>(emptyList())
    val editingEdges: StateFlow<List<WorkflowEdge>> = _editingEdges.asStateFlow()
    private val _nodeTraces = MutableStateFlow<Map<String, NodeExecutionTrace>>(emptyMap())
    val nodeTraces: StateFlow<Map<String, NodeExecutionTrace>> = _nodeTraces.asStateFlow()

    // Storage & Status Messages
    private val _storageBreakdown = MutableStateFlow<StorageBreakdown?>(null)
    val storageBreakdown: StateFlow<StorageBreakdown?> = _storageBreakdown.asStateFlow()
    private val _providerTestResult = MutableStateFlow<Pair<String, ConnectionTestResult>?>(null)
    val providerTestResult: StateFlow<Pair<String, ConnectionTestResult>?> = _providerTestResult.asStateFlow()
    private val _isSyncingModels = MutableStateFlow<String?>(null)
    val isSyncingModels: StateFlow<String?> = _isSyncingModels.asStateFlow()
    private val _mcpToolOutput = MutableStateFlow<String?>(null)
    val mcpToolOutput: StateFlow<String?> = _mcpToolOutput.asStateFlow()
    private val _cloudTerminalOutput = MutableStateFlow("Cloud Workspace ready. Configure an HTTPS or local Docker/DevOS runner URL.\n")
    val cloudTerminalOutput: StateFlow<String> = _cloudTerminalOutput.asStateFlow()
    private val _cloudTestResult = MutableStateFlow<CloudExecResult?>(null)
    val cloudTestResult: StateFlow<CloudExecResult?> = _cloudTestResult.asStateFlow()
    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private var pinLockEvaluated = false

    init {
        viewModelScope.launch {
            settings.collect { s ->
                if (!pinLockEvaluated && s != null) {
                    pinLockEvaluated = true
                    if (s.pinEnabled && !s.pinHash.isNullOrBlank()) {
                        _isUnlocked.value = false
                    }
                }
            }
        }
        viewModelScope.launch {
            projects.collect { list ->
                val activeId = container.activeProjectId.value
                if (activeId == null && list.isNotEmpty()) {
                    selectProject(list.first())
                } else if (activeId != null) {
                    list.firstOrNull { it.id == activeId }?.let { proj ->
                        _activeProjectFiles.value = container.projectManager.reindexProjectFiles(proj)
                        refreshGitState(proj)
                    }
                }
            }
        }
        viewModelScope.launch {
            container.activeProjectId.collect { id ->
                if (id != null) {
                    val proj = container.database.projectDao().getProject(id)
                    if (proj != null) {
                        _activeProjectFiles.value = container.projectManager.reindexProjectFiles(proj)
                        refreshGitState(proj)
                    }
                }
            }
        }
        refreshStorageAndTelemetry()
    }

    fun clearToast() { _toastMessage.value = null }
    fun showToast(msg: String) { _toastMessage.value = msg }

    fun unlockWithPin(pin: String): Boolean {
        val hash = settings.value?.pinHash ?: return true
        val ok = PinLockManager.verifyPin(pin, hash)
        if (ok) _isUnlocked.value = true
        return ok
    }

    fun lockSession() {
        if (settings.value?.pinEnabled == true) _isUnlocked.value = false
    }

    fun updateSettings(transform: (UserSettingsEntity) -> UserSettingsEntity) {
        viewModelScope.launch {
            val current = container.database.settingsDao().getSettingsOnce() ?: UserSettingsEntity()
            container.database.settingsDao().upsert(transform(current))
        }
    }

    fun setOwnerPin(pin: String) {
        if (pin.length < 4) {
            _toastMessage.value = "PIN must be at least 4 digits."
            return
        }
        val hashed = PinLockManager.hashPin(pin)
        updateSettings { it.copy(pinHash = hashed, pinEnabled = true) }
        _toastMessage.value = "Application PIN enabled."
    }

    fun disableOwnerPin() {
        updateSettings { it.copy(pinEnabled = false, pinHash = null) }
        _isUnlocked.value = true
        _toastMessage.value = "Application PIN disabled."
    }

    // --- Providers ---
    fun saveProvider(
        existingId: String?,
        name: String,
        type: ProviderType,
        baseUrl: String,
        rawApiKey: String,
        modelId: String,
        timeoutSec: Int,
        maxTokens: Int,
        supportsStreaming: Boolean,
        supportsTools: Boolean,
        supportsVision: Boolean
    ) {
        viewModelScope.launch {
            val id = existingId ?: ("prov_" + UUID.randomUUID().toString().take(8))
            val existing = existingId?.let { container.database.aiProviderDao().getById(it) }
            val encrypted = if (rawApiKey.isNotBlank()) container.cryptoManager.encrypt(rawApiKey.trim())
            else existing?.encryptedApiKey.orEmpty()
            val preview = if (rawApiKey.isNotBlank()) container.cryptoManager.maskKey(rawApiKey.trim())
            else existing?.apiKeyPreview.orEmpty()

            val provider = AIProviderEntity(
                id = id,
                name = name.trim().ifBlank { type.label },
                providerType = type.name,
                baseUrl = baseUrl.trim().ifBlank { type.defaultBaseUrl },
                encryptedApiKey = encrypted,
                apiKeyPreview = preview,
                isEnabled = true,
                timeoutSeconds = timeoutSec.coerceIn(10, 180),
                defaultMaxTokens = maxTokens.coerceIn(256, 32768),
                supportsStreaming = supportsStreaming,
                supportsTools = supportsTools,
                supportsVision = supportsVision
            )
            container.database.aiProviderDao().upsert(provider)
            val defaults = container.aiProviderClient.defaultModelsForProvider(id, type).toMutableList()
            if (modelId.isNotBlank() && defaults.none { it.modelIdentifier == modelId.trim() }) {
                defaults.add(
                    0,
                    AIModelEntity(
                        id = "${id}_custom_${UUID.randomUUID().toString().take(4)}",
                        providerId = id,
                        modelIdentifier = modelId.trim(),
                        displayName = modelId.trim(),
                        supportsVision = supportsVision,
                        supportsTools = supportsTools,
                        supportsStreaming = supportsStreaming,
                        tier = "CODING"
                    )
                )
            }
            container.database.aiProviderDao().deleteModelsForProvider(id)
            container.database.aiProviderDao().upsertModels(defaults)
            _toastMessage.value = "Saved ${provider.name} · Syncing live models..."
            syncProviderModelsInternal(provider)
        }
    }

    fun syncProviderModels(provider: AIProviderEntity) {
        viewModelScope.launch {
            syncProviderModelsInternal(provider)
        }
    }

    private suspend fun syncProviderModelsInternal(provider: AIProviderEntity) {
        _isSyncingModels.value = provider.id
        val fetched = container.aiProviderClient.fetchAvailableModels(provider)
        _isSyncingModels.value = null
        fetched.onSuccess { list ->
            val existingCustom = container.database.aiProviderDao().getModelsOnce()
                .filter { it.providerId == provider.id && it.id.contains("_custom_") }
            val merged = (existingCustom + list).distinctBy { it.modelIdentifier }
            container.database.aiProviderDao().deleteModelsForProvider(provider.id)
            container.database.aiProviderDao().upsertModels(merged)
            _toastMessage.value = "Synced ${list.size} model(s) from ${provider.name} API"
        }.onFailure { err ->
            _toastMessage.value = "Model list fetch skipped (${provider.name}): ${err.message}"
        }
    }

    fun testProviderConnection(provider: AIProviderEntity) {
        viewModelScope.launch {
            val res = container.aiProviderClient.testConnection(provider)
            _providerTestResult.value = provider.id to res
            val updated = provider.copy(
                lastTestedAt = System.currentTimeMillis(),
                lastError = if (res.success) null else res.message
            )
            container.database.aiProviderDao().upsert(updated)
            if (res.success) {
                syncProviderModelsInternal(updated)
            }
        }
    }

    fun toggleProvider(provider: AIProviderEntity) {
        viewModelScope.launch {
            container.database.aiProviderDao().upsert(provider.copy(isEnabled = !provider.isEnabled))
        }
    }

    fun deleteProvider(id: String) {
        viewModelScope.launch {
            container.database.aiProviderDao().deleteModelsForProvider(id)
            container.database.aiProviderDao().deleteById(id)
        }
    }

    fun openBatteryOptimizationSettings(context: Context) {
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
            .onFailure { runCatching { context.startActivity(fallback) } }
    }

    // --- Agents & Teams ---
    fun runAgentTask(agent: AgentEntity, title: String, input: String) {
        AgentExecutionService.startFromForeground(container.context, "${agent.name}: $title")
        container.agentOrchestrator.enqueueAndRunTask(agent, title, input, projectId = container.activeProjectId.value)
        _toastMessage.value = "Started ${agent.name}"
    }

    fun saveCustomAgent(agent: AgentEntity) {
        viewModelScope.launch {
            container.agentOrchestrator.saveAgent(agent)
            _toastMessage.value = "Saved agent '${agent.name}'"
        }
    }

    fun deleteCustomAgent(id: String) {
        viewModelScope.launch { container.agentOrchestrator.deleteCustomAgent(id) }
    }

    fun createTeam(name: String, description: String, orderedAgentIds: List<String>, executionMode: String = "SEQUENTIAL") {
        viewModelScope.launch {
            val team = AgentTeamEntity(
                id = "team_" + UUID.randomUUID().toString().take(8),
                name = name.trim(),
                description = description.trim(),
                agentIdsOrderedJson = JSONArray(orderedAgentIds).toString(),
                executionMode = executionMode,
                sharedProjectId = container.activeProjectId.value
            )
            container.agentOrchestrator.saveTeam(team)
        }
    }

    fun runTeam(team: AgentTeamEntity, goal: String) {
        AgentExecutionService.startFromForeground(container.context, "Team ${team.name}")
        viewModelScope.launch {
            if (team.executionMode == "LIMITED_PARALLEL") {
                val ids = runCatching {
                    val arr = JSONArray(team.agentIdsOrderedJson)
                    (0 until arr.length()).map { arr.getString(it) }
                }.getOrDefault(emptyList())
                val assignments = ids.map { id -> Triple(id, "${team.name}: Parallel Step", goal) }
                container.agentOrchestrator.executeMultipleAgents(assignments, team.sharedProjectId, allowLimitedParallel = true)
            } else {
                container.agentOrchestrator.runTeamSequentially(team, goal)
            }
        }
    }

    fun approveTask(taskId: String) {
        viewModelScope.launch { container.agentOrchestrator.approveAndResumeTask(taskId) }
    }

    fun retryAgentTask(taskId: String) {
        AgentExecutionService.startFromForeground(container.context, "Retrying task")
        viewModelScope.launch {
            val res = container.agentOrchestrator.retryFailedTask(taskId)
            _toastMessage.value = if (res != null) "Retry ${res.status.lowercase()}" else "Task not found"
        }
    }

    fun triggerBackgroundQueueNow() {
        AgentBackgroundWorker.enqueueQueuedRecovery(container.context)
        _toastMessage.value = "WorkManager background queue scheduled"
    }

    fun pauseTask(taskId: String) {
        viewModelScope.launch { container.agentOrchestrator.pauseTask(taskId) }
    }

    fun cancelTask(taskId: String) {
        viewModelScope.launch { container.agentOrchestrator.cancelTask(taskId) }
    }

    fun pauseAllExecution() {
        viewModelScope.launch {
            container.agentOrchestrator.pauseAll()
            AgentExecutionService.stop(container.context)
        }
    }

    fun resumeSafeTasks() {
        AgentExecutionService.startFromForeground(container.context, "Resuming safe tasks")
        viewModelScope.launch {
            val count = container.agentOrchestrator.resumeSafeTasks()
            _toastMessage.value = "Resumed $count task(s)"
        }
    }

    fun emergencyStopAll() {
        viewModelScope.launch {
            container.agentOrchestrator.emergencyStopAll()
            AgentExecutionService.stop(container.context)
            _toastMessage.value = "Emergency stop triggered"
        }
    }

    // --- Projects & Autonomous Project Execution ---
    fun createProject(name: String, description: String, language: String) {
        viewModelScope.launch {
            val proj = container.projectManager.createProject(name, description, language)
            selectProject(proj)
            _toastMessage.value = "Created workspace '${proj.name}'"
        }
    }

    fun selectProject(project: ProjectEntity) {
        container.activeProjectId.value = project.id
        viewModelScope.launch {
            val files = container.projectManager.reindexProjectFiles(project)
            _activeProjectFiles.value = files
            refreshGitState(project)
        }
    }

    fun archiveProject(project: ProjectEntity) {
        viewModelScope.launch { container.projectManager.archiveProject(project) }
    }

    fun deleteProject(project: ProjectEntity) {
        viewModelScope.launch {
            container.projectManager.deleteProject(project)
            if (container.activeProjectId.value == project.id) container.activeProjectId.value = null
        }
    }

    fun importFileIntoActiveProject(uri: Uri) {
        val project = projects.value.firstOrNull { it.id == container.activeProjectId.value } ?: return
        viewModelScope.launch {
            val name = container.projectManager.importFileFromUri(project, container.context.contentResolver, uri)
            if (name != null) {
                _activeProjectFiles.value = container.projectManager.reindexProjectFiles(project)
                refreshGitState(project)
                _toastMessage.value = "Imported $name"
            }
        }
    }

    fun analyzeActiveProjectMemory() {
        val project = projects.value.firstOrNull { it.id == container.activeProjectId.value } ?: return
        viewModelScope.launch {
            val profile = container.projectManager.analyzeAndIndexProjectMemory(project)
            _toastMessage.value = "Indexed ${project.name}: ${profile.lastBuildStatus} (${profile.completionPct}%)"
        }
    }

    fun runAutonomousProjectPipeline(project: ProjectEntity, directive: String) {
        val manager = agents.value.firstOrNull { it.id == "agent_main_manager" } ?: return
        val filesSummary = _activeProjectFiles.value.joinToString("\n") { "${it.relativePath} (${it.language}, ${it.sizeBytes}B)" }
        val prompt = """
            Autonomous Project Directive: $directive
            Project: ${project.name} (${project.primaryLanguage})
            Files in workspace:
            $filesSummary
            Inspect architecture, identify bugs/risks, propose verified improvements, and outline test verification steps.
        """.trimIndent()
        AgentExecutionService.startFromForeground(container.context, "Project: ${project.name}")
        container.agentOrchestrator.enqueueAndRunTask(manager, "Autonomous: ${project.name}", prompt, projectId = project.id)
        _toastMessage.value = "Autonomous pipeline started for ${project.name}"
    }

    // --- Cloud Coding Workspaces ---
    fun saveCloudWorkspace(
        existingId: String?,
        name: String,
        serverUrl: String,
        rawToken: String,
        workspaceId: String,
        containerImage: String,
        rawEnvJson: String
    ) {
        viewModelScope.launch {
            runCatching {
                container.cloudWorkspaceManager.saveWorkspaceProfile(
                    existingId = existingId,
                    name = name,
                    serverUrl = serverUrl,
                    rawAuthToken = rawToken,
                    workspaceId = workspaceId,
                    containerImage = containerImage,
                    rawEnvVarsJson = rawEnvJson
                )
            }.onSuccess { saved ->
                _toastMessage.value = "Saved Cloud Workspace '${saved.name}' (token Keystore-encrypted)"
            }.onFailure { err ->
                _toastMessage.value = "Cloud config error: ${err.message}"
            }
        }
    }

    fun testCloudConnection(workspace: CloudWorkspaceEntity) {
        viewModelScope.launch {
            val res = container.cloudWorkspaceManager.testConnection(workspace)
            _cloudTestResult.value = res
            _cloudTerminalOutput.value += "\n[health] ${res.output}\n"
            container.resourcePolicyEngine.refreshTelemetry()
        }
    }

    fun syncActiveProjectToCloud(workspace: CloudWorkspaceEntity) {
        val project = projects.value.firstOrNull { it.id == container.activeProjectId.value }
        if (project == null) {
            _toastMessage.value = "Select or create a local project first."
            return
        }
        viewModelScope.launch {
            val res = container.cloudWorkspaceManager.syncProjectFiles(workspace, project)
            _cloudTerminalOutput.value += "\n[sync ${project.name}] exit=${res.exitCode}\n${res.output}\n"
            _toastMessage.value = if (res.success) "Synced ${project.name} to ${workspace.name}" else "Cloud sync failed"
        }
    }

    fun runCloudCommand(workspace: CloudWorkspaceEntity, command: String) {
        if (command.isBlank()) return
        viewModelScope.launch {
            _cloudTerminalOutput.value += "\ncloud$ $command\n"
            val res = container.cloudWorkspaceManager.executeRemoteCommand(workspace, container.activeProjectId.value, command)
            _cloudTerminalOutput.value += "${res.output}\n(exit=${res.exitCode}, ${res.durationMs}ms)\n"
        }
    }

    fun runCloudBuild(workspace: CloudWorkspaceEntity, command: String = "./gradlew assembleDebug") {
        viewModelScope.launch {
            _cloudTerminalOutput.value += "\n[cloud build] $command\n"
            val res = container.cloudWorkspaceManager.triggerRemoteBuild(workspace, container.activeProjectId.value, command)
            _cloudTerminalOutput.value += "${res.output}\n"
            res.artifactUrl?.let { _cloudTerminalOutput.value += "Artifact: $it\n" }
            _toastMessage.value = if (res.success) "Cloud build succeeded" else "Cloud build failed (${res.exitCode})"
        }
    }

    fun runCloudTests(workspace: CloudWorkspaceEntity, command: String = "./gradlew testDebugUnitTest") {
        viewModelScope.launch {
            _cloudTerminalOutput.value += "\n[cloud test] $command\n"
            val res = container.cloudWorkspaceManager.triggerRemoteTests(workspace, container.activeProjectId.value, command)
            _cloudTerminalOutput.value += "${res.output}\n"
            _toastMessage.value = if (res.success) "Cloud tests passed" else "Cloud tests failed (${res.exitCode})"
        }
    }

    fun fetchCloudLogs(workspace: CloudWorkspaceEntity) {
        viewModelScope.launch {
            val res = container.cloudWorkspaceManager.fetchLogsAndArtifacts(workspace, container.activeProjectId.value)
            _cloudTerminalOutput.value += "\n[logs]\n${res.output}\n"
        }
    }

    fun deleteCloudWorkspace(id: String) {
        viewModelScope.launch { container.cloudWorkspaceManager.deleteWorkspace(id) }
    }

    // --- Code Editor ---
    fun openFileInProject(projectId: String?, relativePath: String) {
        viewModelScope.launch {
            val proj = if (!projectId.isNullOrBlank()) {
                container.database.projectDao().getProject(projectId)
            } else {
                projects.value.firstOrNull { it.id == container.activeProjectId.value } ?: projects.value.firstOrNull()
            } ?: return@launch
            container.activeProjectId.value = proj.id
            openFileInEditor(proj, relativePath)
        }
    }

    fun openFileInEditor(project: ProjectEntity, relativePath: String) {
        viewModelScope.launch {
            val existingIdx = _editorTabs.value.indexOfFirst { it.relativePath == relativePath }
            if (existingIdx >= 0) {
                _activeTabIdx.value = existingIdx
                return@launch
            }
            val text = container.projectManager.readFile(project, relativePath)
            val lang = container.projectManager.detectLanguage(relativePath)
            val newTab = EditorTab(relativePath, text, text, lang)
            _editorTabs.value = _editorTabs.value + newTab
            _activeTabIdx.value = _editorTabs.value.lastIndex
            _editorDiagnostics.value = CodeEditorEngine.runStaticDiagnostics(text, lang)
        }
    }

    fun openSnippetInEditor(code: String, language: String) {
        val tab = EditorTab("scratch_${System.currentTimeMillis().toString().takeLast(4)}.txt", code, code, language)
        _editorTabs.value = _editorTabs.value + tab
        _activeTabIdx.value = _editorTabs.value.lastIndex
        _editorDiagnostics.value = CodeEditorEngine.runStaticDiagnostics(code, language)
    }

    fun selectEditorTab(idx: Int) {
        _activeTabIdx.value = idx.coerceIn(0, (_editorTabs.value.size - 1).coerceAtLeast(0))
        _editorTabs.value.getOrNull(_activeTabIdx.value)?.let {
            _editorDiagnostics.value = CodeEditorEngine.runStaticDiagnostics(it.content, it.language)
        }
    }

    fun closeEditorTab(idx: Int) {
        val list = _editorTabs.value.toMutableList()
        if (idx in list.indices) {
            list.removeAt(idx)
            _editorTabs.value = list
            _activeTabIdx.value = (_activeTabIdx.value).coerceIn(0, (list.size - 1).coerceAtLeast(0))
        }
    }

    fun updateActiveTabContent(newText: String) {
        val idx = _activeTabIdx.value
        val list = _editorTabs.value.toMutableList()
        val tab = list.getOrNull(idx) ?: return
        if (tab.isReadOnly || tab.content == newText) return
        list[idx] = tab.copy(
            content = newText,
            undoStack = (tab.undoStack + tab.content).takeLast(25),
            redoStack = emptyList()
        )
        _editorTabs.value = list
        _editorDiagnostics.value = CodeEditorEngine.runStaticDiagnostics(newText, tab.language)
    }

    fun undoEditor() {
        val idx = _activeTabIdx.value
        val list = _editorTabs.value.toMutableList()
        val tab = list.getOrNull(idx) ?: return
        val prev = tab.undoStack.lastOrNull() ?: return
        list[idx] = tab.copy(
            content = prev,
            undoStack = tab.undoStack.dropLast(1),
            redoStack = tab.redoStack + tab.content
        )
        _editorTabs.value = list
    }

    fun redoEditor() {
        val idx = _activeTabIdx.value
        val list = _editorTabs.value.toMutableList()
        val tab = list.getOrNull(idx) ?: return
        val next = tab.redoStack.lastOrNull() ?: return
        list[idx] = tab.copy(
            content = next,
            undoStack = tab.undoStack + tab.content,
            redoStack = tab.redoStack.dropLast(1)
        )
        _editorTabs.value = list
    }

    fun toggleEditorReadOnly() {
        val idx = _activeTabIdx.value
        val list = _editorTabs.value.toMutableList()
        val tab = list.getOrNull(idx) ?: return
        list[idx] = tab.copy(isReadOnly = !tab.isReadOnly)
        _editorTabs.value = list
    }

    fun formatActiveTab() {
        val tab = _editorTabs.value.getOrNull(_activeTabIdx.value) ?: return
        updateActiveTabContent(CodeEditorEngine.formatCode(tab.content, tab.language))
    }

    fun saveActiveTab() {
        val tab = _editorTabs.value.getOrNull(_activeTabIdx.value) ?: return
        val project = projects.value.firstOrNull { it.id == container.activeProjectId.value } ?: return
        viewModelScope.launch {
            container.projectManager.writeFile(project, tab.relativePath, tab.content)
            val list = _editorTabs.value.toMutableList()
            list[_activeTabIdx.value] = tab.copy(originalContent = tab.content)
            _editorTabs.value = list
            _activeProjectFiles.value = container.projectManager.reindexProjectFiles(project)
            refreshGitState(project)
            _toastMessage.value = "Saved ${tab.relativePath}"
        }
    }

    // --- Terminal & Termux ---
    fun setTerminalSession(session: String) { _terminalSession.value = session }
    fun clearTerminal() { _terminalOutput.value = "" }

    fun submitTerminalCommand(command: String, bypassConfirmation: Boolean = false) {
        val clean = command.trim()
        if (clean.isEmpty()) return
        val scan = container.terminalEngine.inspectCommandSafety(clean)
        if (scan.requiresExplicitApproval && !bypassConfirmation) {
            _pendingDangerousCommand.value = clean to scan
            return
        }
        _pendingDangerousCommand.value = null

        viewModelScope.launch {
            _terminalOutput.value += "\n$ $clean\n"
            if (_terminalSession.value == "TERMUX") {
                val authorized = settings.value?.termuxAuthorized == true
                val res = container.termuxBridge.dispatchToTermux(clean, authorized)
                _terminalOutput.value += (res.getOrNull() ?: "Error: ${res.exceptionOrNull()?.message}") + "\n"
            } else {
                val root = projects.value.firstOrNull { it.id == container.activeProjectId.value }?.let { File(it.rootPath) }
                    ?: container.projectManager.projectsRootDir
                val res = container.terminalEngine.executeLocalCommand(clean, root)
                if (res.clearRequested) _terminalOutput.value = ""
                else if (res.output.isNotBlank()) _terminalOutput.value += "${res.output}\n"
            }
        }
    }

    fun dismissDangerousCommand() { _pendingDangerousCommand.value = null }

    // --- Git & GitHub ---
    fun refreshGitState(project: ProjectEntity) {
        val root = File(project.rootPath)
        _gitStatus.value = container.gitEngine.status(root)
        _gitDiff.value = container.gitEngine.diffWorkingTree(root)
        _gitLog.value = container.gitEngine.log(root)
    }

    fun commitWorkspace(message: String) {
        val project = projects.value.firstOrNull { it.id == container.activeProjectId.value } ?: return
        val rec = container.gitEngine.commit(File(project.rootPath), message)
        refreshGitState(project)
        _toastMessage.value = "Committed ${rec.id}: ${rec.message}"
    }

    fun checkoutOrCreateBranch(name: String) {
        val project = projects.value.firstOrNull { it.id == container.activeProjectId.value } ?: return
        val branch = container.gitEngine.createOrCheckoutBranch(File(project.rootPath), name)
        viewModelScope.launch {
            container.database.projectDao().upsertProject(project.copy(gitBranch = branch))
        }
        refreshGitState(project)
    }

    fun inspectGitHubRepo(ownerRepo: String, token: String = "") {
        viewModelScope.launch {
            val repoRes = container.githubApiClient.fetchRepoDetails(ownerRepo, token)
            if (repoRes.isSuccess) {
                _githubRepo.value = repoRes.getOrNull()
                _githubFiles.value = container.githubApiClient.listRepoContents(ownerRepo, "", token).getOrDefault(emptyList())
                _githubIssues.value = container.githubApiClient.fetchIssues(ownerRepo, token).getOrDefault(emptyList())
            } else {
                _toastMessage.value = "GitHub error: ${repoRes.exceptionOrNull()?.message}"
            }
        }
    }

    // --- GitHub Skills Marketplace ---
    fun searchGitHubSkills(query: String, category: String = "") {
        viewModelScope.launch {
            val res = container.skillMarketplace.searchGitHubSkills(query, category)
            if (res.isSuccess) _skillSearchResults.value = res.getOrDefault(emptyList())
            else _toastMessage.value = "Skill search failed: ${res.exceptionOrNull()?.message}"
        }
    }

    fun inspectSkillFromUrl(urlOrRepo: String, useZip: Boolean = false) {
        viewModelScope.launch {
            val res = if (useZip) container.skillMarketplace.importFromGitHubZip(urlOrRepo)
            else container.skillMarketplace.fetchAndInspectSkill(urlOrRepo)
            if (res.isSuccess) _skillPreview.value = res.getOrNull()
            else _toastMessage.value = "Skill inspect failed: ${res.exceptionOrNull()?.message}"
        }
    }

    fun inspectSkillFromMarkdown(rawMd: String) {
        viewModelScope.launch {
            _skillPreview.value = container.skillMarketplace.inspectRawSkillMarkdown(rawMd)
        }
    }

    fun confirmInstallSkill(preview: SkillInstallPreview) {
        viewModelScope.launch {
            val saved = container.skillMarketplace.installVerifiedSkill(preview)
            _skillPreview.value = null
            _toastMessage.value = "Installed skill '${saved.name}'"
        }
    }

    fun dismissSkillPreview() { _skillPreview.value = null }
    fun toggleSkill(skill: SkillEntity) { viewModelScope.launch { container.skillMarketplace.toggleSkill(skill) } }
    fun toggleSkillFavorite(skill: SkillEntity) { viewModelScope.launch { container.skillMarketplace.toggleFavorite(skill) } }
    fun uninstallSkill(skill: SkillEntity) { viewModelScope.launch { container.skillMarketplace.uninstallSkill(skill) } }

    // --- Plugins & MCP ---
    fun installPluginJson(rawJson: String) {
        viewModelScope.launch {
            val res = container.pluginManager.installPluginFromManifestJson(rawJson)
            _toastMessage.value = if (res.isSuccess) "Plugin installed (review permissions before enabling)"
            else "Plugin error: ${res.exceptionOrNull()?.message}"
        }
    }

    fun observePluginPermissions(pluginId: String) = container.pluginManager.observePermissions(pluginId)
    fun togglePluginPermission(perm: PluginPermissionEntity) { viewModelScope.launch { container.pluginManager.togglePermission(perm) } }
    fun togglePlugin(plugin: PluginEntity) { viewModelScope.launch { container.pluginManager.togglePlugin(plugin) } }
    fun testPlugin(plugin: PluginEntity) {
        viewModelScope.launch { _toastMessage.value = container.pluginManager.testPluginConnection(plugin) }
    }
    fun removePlugin(id: String) { viewModelScope.launch { container.pluginManager.removePlugin(id) } }

    fun registerMcpServer(name: String, url: String, authHeader: String) {
        viewModelScope.launch {
            val srv = container.mcpClientManager.registerServer(name, url, authHeader = authHeader)
            connectMcpServer(srv)
        }
    }

    fun connectMcpServer(server: MCPServerEntity) {
        viewModelScope.launch {
            val res = container.mcpClientManager.connectAndNegotiate(server)
            _toastMessage.value = if (res.isSuccess) "Connected to ${server.name}"
            else "MCP error: ${res.exceptionOrNull()?.message}"
        }
    }

    fun parseMcpTools(server: MCPServerEntity): List<McpToolInfo> =
        container.mcpClientManager.parseTools(server.toolsJson)

    fun invokeMcpTool(server: MCPServerEntity, toolName: String, argsJson: String) {
        viewModelScope.launch {
            val res = container.mcpClientManager.callTool(server, toolName, argsJson)
            _mcpToolOutput.value = res.getOrElse { "Error: ${it.message}" }
        }
    }

    fun deleteMcpServer(id: String) { viewModelScope.launch { container.mcpClientManager.deleteServer(id) } }

    // --- Workflows ---
    fun createStarterWorkflow(name: String, description: String) {
        viewModelScope.launch {
            val wf = container.workflowEngine.createStarterTemplate(name, description)
            openWorkflowEditor(wf)
        }
    }

    fun openWorkflowEditor(wf: WorkflowEntity) {
        _editingWorkflow.value = wf
        _editingEdges.value = container.workflowEngine.parseEdges(wf.edgesJson)
        _nodeTraces.value = emptyMap()
        viewModelScope.launch {
            _editingNodes.value = container.database.workflowDao().getNodesOnce(wf.id)
        }
    }

    fun closeWorkflowEditor() { _editingWorkflow.value = null }

    fun addWorkflowNode(type: WorkflowNodeType) {
        val wf = _editingWorkflow.value ?: return
        val existing = _editingNodes.value
        val node = WorkflowNodeEntity(
            id = "node_" + UUID.randomUUID().toString().take(6),
            workflowId = wf.id,
            nodeType = type.name,
            label = type.label,
            posX = 120f + (existing.size % 4) * 180f,
            posY = 120f + (existing.size / 4) * 140f
        )
        _editingNodes.value = existing + node
        persistWorkflowEdits()
    }

    fun moveWorkflowNode(nodeId: String, dx: Float, dy: Float) {
        _editingNodes.value = _editingNodes.value.map { n ->
            if (n.id == nodeId) n.copy(posX = (n.posX + dx).coerceAtLeast(16f), posY = (n.posY + dy).coerceAtLeast(16f)) else n
        }
    }

    fun updateWorkflowNodeConfig(nodeId: String, label: String, configJson: String) {
        _editingNodes.value = _editingNodes.value.map { n ->
            if (n.id == nodeId) n.copy(label = label, configJson = configJson) else n
        }
        persistWorkflowEdits()
    }

    fun connectWorkflowNodes(fromId: String, toId: String, label: String = "") {
        if (fromId == toId) return
        if (_editingEdges.value.any { it.fromNodeId == fromId && it.toNodeId == toId }) return
        _editingEdges.value = _editingEdges.value + WorkflowEdge(fromNodeId = fromId, toNodeId = toId, conditionLabel = label)
        persistWorkflowEdits()
    }

    fun removeWorkflowNode(nodeId: String) {
        _editingNodes.value = _editingNodes.value.filterNot { it.id == nodeId }
        _editingEdges.value = _editingEdges.value.filterNot { it.fromNodeId == nodeId || it.toNodeId == nodeId }
        persistWorkflowEdits()
    }

    fun persistWorkflowEdits() {
        val wf = _editingWorkflow.value ?: return
        viewModelScope.launch {
            container.workflowEngine.saveWorkflowWithNodes(wf, _editingNodes.value, _editingEdges.value)
        }
    }

    fun validateEditingWorkflow(): WorkflowValidationResult =
        container.workflowEngine.validateWorkflow(_editingNodes.value, _editingEdges.value)

    fun runEditingWorkflow(stepByStep: Boolean = false) {
        val wf = _editingWorkflow.value ?: return
        viewModelScope.launch {
            container.workflowEngine.saveWorkflowWithNodes(wf, _editingNodes.value, _editingEdges.value)
            val exec = container.workflowEngine.executeWorkflow(wf, stepByStep = stepByStep) { traces ->
                _nodeTraces.value = traces
            }
            _toastMessage.value = "Workflow finished: ${exec.status}"
        }
    }

    fun deleteWorkflow(id: String) { viewModelScope.launch { container.workflowEngine.deleteWorkflow(id) } }

    fun duplicateWorkflow(wf: WorkflowEntity) {
        viewModelScope.launch {
            val copy = container.workflowEngine.duplicateWorkflow(wf)
            _toastMessage.value = "Duplicated '${copy.name}'"
        }
    }

    fun importWorkflowJson(rawJson: String) {
        viewModelScope.launch {
            runCatching {
                container.workflowEngine.importWorkflowJson(rawJson)
            }.onSuccess { wf ->
                openWorkflowEditor(wf)
                _toastMessage.value = "Imported workflow '${wf.name}'"
            }.onFailure { err ->
                _toastMessage.value = "Import error: ${err.message}"
            }
        }
    }

    fun exportEditingWorkflowJson(): String? {
        val wf = _editingWorkflow.value ?: return null
        return container.workflowEngine.exportWorkflowJson(wf, _editingNodes.value)
    }

    fun scheduleWorkflow(wf: WorkflowEntity, intervalMinutes: Long, enabled: Boolean) {
        viewModelScope.launch {
            val existing = workflowSchedules.value.firstOrNull { it.workflowId == wf.id }
            val entity = WorkflowScheduleEntity(
                id = existing?.id ?: ("sched_" + UUID.randomUUID().toString().take(8)),
                workflowId = wf.id,
                triggerType = "INTERVAL",
                intervalMinutes = intervalMinutes.coerceAtLeast(15L),
                isEnabled = enabled,
                lastRunAt = existing?.lastRunAt,
                lastStatus = existing?.lastStatus ?: "IDLE"
            )
            container.database.cloudDao().upsertSchedule(entity)
            if (enabled) WorkflowScheduleWorker.ensurePeriodicSchedule(container.context)
            _toastMessage.value = if (enabled) "Scheduled '${wf.name}' every ${entity.intervalMinutes}m" else "Schedule paused"
        }
    }

    fun approveAndResumeWorkflow(exec: WorkflowExecutionEntity) {
        viewModelScope.launch {
            val wf = container.database.workflowDao().getWorkflow(exec.workflowId) ?: return@launch
            val resumed = container.workflowEngine.executeWorkflow(
                workflow = wf,
                approvalGranted = true,
                startFromNodeId = exec.currentNodeId
            ) { traces ->
                _nodeTraces.value = traces
            }
            _toastMessage.value = "Resumed workflow -> ${resumed.status}"
        }
    }

    // --- Memory, Storage & Backup ---
    fun addMemory(scope: String, title: String, content: String) {
        viewModelScope.launch {
            container.memoryRepository.saveMemory(scope, container.activeProjectId.value ?: "global", title, content)
        }
    }

    fun compressProjectMemories() {
        viewModelScope.launch {
            val count = container.memoryRepository.compressScopeMemories("PROJECT", container.activeProjectId.value ?: "global")
            _toastMessage.value = if (count > 0) "Compressed $count memories" else "Need 3+ uncompressed entries"
        }
    }

    fun deleteMemory(id: String) { viewModelScope.launch { container.memoryRepository.deleteMemory(id) } }

    fun refreshStorageAndTelemetry() {
        viewModelScope.launch {
            container.resourcePolicyEngine.refreshTelemetry()
            _storageBreakdown.value = container.storageGuardian.inspectStorage()
        }
    }

    fun cleanCaches() {
        viewModelScope.launch {
            val freed = container.storageGuardian.cleanCachesAndTemp()
            refreshStorageAndTelemetry()
            _toastMessage.value = "Freed ${freed / 1024} KB of cache/temp files"
        }
    }

    fun rotateLogs() {
        viewModelScope.launch {
            container.storageGuardian.rotateLogs()
            refreshStorageAndTelemetry()
            _toastMessage.value = "Logs rotated"
        }
    }

    fun createBackup(name: String) {
        viewModelScope.launch {
            val bkp = container.backupManager.createWorkspaceBackup(name)
            _toastMessage.value = "Backup created (${bkp.sizeBytes} bytes)"
        }
    }

    fun deleteBackup(backup: BackupEntity) { viewModelScope.launch { container.backupManager.deleteBackup(backup) } }
    fun markNotificationRead(id: String) { viewModelScope.launch { container.database.memoryAndTelemetryDao().markNotificationRead(id) } }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = WorkstationViewModel(container) as T
    }
}
