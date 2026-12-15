package com.example.modules.chat

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.modules.aiprovider.AIProviderClient
import com.example.modules.aiprovider.ChatPromptMessage
import com.example.modules.aiprovider.StreamChunk
import com.example.modules.background.AgentBackgroundWorker
import com.example.modules.background.AgentExecutionService
import com.example.modules.core.AppContainer
import com.example.modules.core.database.AIModelEntity
import com.example.modules.core.database.AIProviderEntity
import com.example.modules.core.database.AgentTaskEntity
import com.example.modules.core.database.CloudWorkspaceEntity
import com.example.modules.core.database.ConversationEntity
import com.example.modules.core.database.MessageEntity
import com.example.modules.core.database.ProjectEntity
import com.example.modules.core.database.ProjectMemoryProfileEntity
import com.example.modules.core.database.QueuedPromptEntity
import com.example.modules.core.database.UserSettingsEntity
import com.example.modules.core.database.WorkflowEntity
import com.example.modules.engine.LiveExecutionTelemetry
import com.example.modules.memory.MemoryAndKnowledgeRepository
import com.example.modules.modelrouter.ChatMode
import com.example.modules.modelrouter.ModelRouter
import com.example.modules.modelrouter.RoutingDecision
import com.example.modules.modelrouter.RoutingRequest
import org.json.JSONArray
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

data class ChatUiState(
    val conversations: List<ConversationEntity> = emptyList(),
    val activeConversation: ConversationEntity? = null,
    val messages: List<MessageEntity> = emptyList(),
    val providers: List<AIProviderEntity> = emptyList(),
    val models: List<AIModelEntity> = emptyList(),
    val projects: List<ProjectEntity> = emptyList(),
    val activeProjectId: String? = null,
    val activeProjectMemory: ProjectMemoryProfileEntity? = null,
    val searchQuery: String = "",
    val selectedFolder: String = "All",
    val pendingAttachments: List<ChatAttachment> = emptyList(),
    val isStreaming: Boolean = false,
    val streamingBuffer: String = "",
    val secondaryStreamingBuffer: String = "",
    val lastRoutingDecision: RoutingDecision? = null,
    val agentModeEnabled: Boolean = true,
    val endlessMode: Boolean = true,
    val maxAgentSteps: Int = 12,
    val agentProgress: AgentLoopLiveProgress = AgentLoopLiveProgress(),
    val pendingApproval: PendingToolApproval? = null,
    val unfinishedTasksCount: Int = 0,
    val runningTasksCount: Int = 0,
    val queuedPrompts: List<QueuedPromptEntity> = emptyList(),
    val pendingResearchPaths: List<String> = emptyList(),
    val isSyncingModels: String? = null,
    val workflowNamesUnused: Boolean = false,
    val workflows: List<WorkflowEntity> = emptyList(),
    val cloudWorkspaces: List<CloudWorkspaceEntity> = emptyList(),
    val executionTelemetry: LiveExecutionTelemetry = LiveExecutionTelemetry(),
    val toolActivityLabel: String? = null,
    val statusBanner: String? = null
)

class ChatViewModel(
    private val container: AppContainer
) : ViewModel() {
    private val chatRepo: ChatRepository = container.chatRepository
    private val aiClient: AIProviderClient = container.aiProviderClient
    private val router: ModelRouter = container.modelRouter
    private val memoryRepo: MemoryAndKnowledgeRepository = container.memoryRepository

    private val _activeConversationId = MutableStateFlow<String?>(null)
    private val _searchQuery = MutableStateFlow("")
    private val _selectedFolder = MutableStateFlow("All")
    private val _pendingAttachments = MutableStateFlow<List<ChatAttachment>>(emptyList())
    private val _isStreaming = MutableStateFlow(false)
    private val _streamingBuffer = MutableStateFlow("")
    private val _secondaryStreamingBuffer = MutableStateFlow("")
    private val _lastRouting = MutableStateFlow<RoutingDecision?>(null)
    private val _agentMode = MutableStateFlow(true)
    private val _endlessMode = MutableStateFlow(true)
    private val _maxAgentSteps = MutableStateFlow(12)
    private val _agentProgress = MutableStateFlow(AgentLoopLiveProgress())
    private val _pendingApproval = MutableStateFlow<PendingToolApproval?>(null)
    private val _pendingResearchPaths = MutableStateFlow<List<String>>(emptyList())
    private val _isSyncingModels = MutableStateFlow<String?>(null)
    private val _toolActivity = MutableStateFlow<String?>(null)
    private val _statusBanner = MutableStateFlow<String?>(null)

    private var approvalDeferred: CompletableDeferred<Boolean>? = null
    private var activeGenerationJob: Job? = null

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val activeMessagesFlow = _activeConversationId.flatMapLatest { id ->
        if (id == null) flowOf(emptyList()) else chatRepo.observeMessages(id)
    }

    private val controlMetaFlow = combine(
        container.agentOrchestrator.observeTasks(),
        container.workflowEngine.observeWorkflows(),
        container.cloudWorkspaceManager.observeWorkspaces(),
        container.database.memoryAndTelemetryDao().observeProjectMemoryProfiles(),
        _pendingApproval
    ) { tasks, workflows, clouds, profiles, approval ->
        ControlMeta(tasks, workflows, clouds, profiles, approval)
    }

    private val queueMetaFlow = combine(
        container.database.chatDao().observeQueuedPrompts(),
        _endlessMode,
        _pendingResearchPaths,
        _isSyncingModels,
        container.executionMonitor.telemetry
    ) { queued, endless, resPaths, syncing, execTelemetry ->
        QueueMeta(queued, endless, resPaths, syncing, execTelemetry)
    }

    val uiState: StateFlow<ChatUiState> = combine(
        chatRepo.observeConversations(),
        activeMessagesFlow,
        container.database.aiProviderDao().observeProviders(),
        container.database.aiProviderDao().observeModels(),
        _activeConversationId
    ) { convs, msgs, providers, models, activeId ->
        val active = convs.firstOrNull { it.id == activeId } ?: convs.firstOrNull()
        ChatUiState(
            conversations = convs,
            activeConversation = active,
            messages = if (active != null && active.id == activeId) msgs else emptyList(),
            providers = providers,
            models = models,
            projects = emptyList(),
            activeProjectId = container.activeProjectId.value,
            searchQuery = _searchQuery.value,
            selectedFolder = _selectedFolder.value,
            pendingAttachments = _pendingAttachments.value,
            isStreaming = _isStreaming.value,
            streamingBuffer = _streamingBuffer.value,
            secondaryStreamingBuffer = _secondaryStreamingBuffer.value,
            lastRoutingDecision = _lastRouting.value,
            agentModeEnabled = _agentMode.value,
            maxAgentSteps = _maxAgentSteps.value,
            agentProgress = _agentProgress.value,
            toolActivityLabel = _toolActivity.value,
            statusBanner = _statusBanner.value
        )
    }.combine(_streamingBuffer) { state, buf ->
        state.copy(
            streamingBuffer = buf,
            isStreaming = _isStreaming.value,
            agentProgress = _agentProgress.value,
            toolActivityLabel = _toolActivity.value
        )
    }.combine(
        combine(
            _pendingAttachments,
            _agentProgress,
            _agentMode,
            _maxAgentSteps,
            container.projectManager.observeProjects()
        ) { atts, prog, agentEnabled, maxSteps, projects ->
            Tuple5(atts, prog, agentEnabled, maxSteps, projects)
        }
    ) { state, extra ->
        state.copy(
            pendingAttachments = extra.first,
            agentProgress = extra.second,
            agentModeEnabled = extra.third,
            maxAgentSteps = extra.fourth,
            projects = extra.fifth,
            activeProjectId = container.activeProjectId.value,
            searchQuery = _searchQuery.value,
            selectedFolder = _selectedFolder.value,
            toolActivityLabel = _toolActivity.value,
            statusBanner = _statusBanner.value,
            lastRoutingDecision = _lastRouting.value,
            secondaryStreamingBuffer = _secondaryStreamingBuffer.value
        )
    }.combine(controlMetaFlow) { state, meta ->
        val unfinished = meta.tasks.count { it.status in listOf("PAUSED", "QUEUED", "AWAITING_APPROVAL") }
        val running = meta.tasks.count { it.status == "RUNNING" }
        val activeMem = state.activeProjectId?.let { pid -> meta.profiles.firstOrNull { it.projectId == pid } }
        state.copy(
            pendingApproval = meta.approval,
            unfinishedTasksCount = unfinished,
            runningTasksCount = running,
            workflows = meta.workflows,
            cloudWorkspaces = meta.clouds,
            activeProjectMemory = activeMem
        )
    }.combine(queueMetaFlow) { state, qMeta ->
        state.copy(
            queuedPrompts = qMeta.queuedPrompts,
            endlessMode = qMeta.endlessMode,
            pendingResearchPaths = qMeta.researchPaths,
            isSyncingModels = qMeta.syncingProviderId,
            executionTelemetry = qMeta.execTelemetry
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ChatUiState())

    private data class Tuple5<A, B, C, D, E>(val first: A, val second: B, val third: C, val fourth: D, val fifth: E)
    private data class ControlMeta(
        val tasks: List<AgentTaskEntity>,
        val workflows: List<WorkflowEntity>,
        val clouds: List<CloudWorkspaceEntity>,
        val profiles: List<ProjectMemoryProfileEntity>,
        val approval: PendingToolApproval?
    )
    private data class QueueMeta(
        val queuedPrompts: List<QueuedPromptEntity>,
        val endlessMode: Boolean,
        val researchPaths: List<String>,
        val syncingProviderId: String?,
        val execTelemetry: LiveExecutionTelemetry
    )

    init {
        viewModelScope.launch {
            chatRepo.observeConversations().collect { list ->
                if (_activeConversationId.value == null && list.isNotEmpty()) {
                    _activeConversationId.value = list.first().id
                }
            }
        }
        viewModelScope.launch {
            container.database.settingsDao().observeSettings().collect { s ->
                if (s != null) {
                    _endlessMode.value = s.endlessModeDefault
                }
            }
        }
    }

    fun selectConversation(id: String) {
        _activeConversationId.value = id
    }

    fun createNewConversation(mode: ChatMode = ChatMode.AGENT, folder: String = "General") {
        viewModelScope.launch {
            val conv = chatRepo.createConversation(
                title = "${mode.label} Session",
                mode = mode.name,
                folder = folder
            )
            _activeConversationId.value = conv.id
            if (mode == ChatMode.AGENT) _agentMode.value = true
        }
    }

    fun updateSearchQuery(query: String) { _searchQuery.value = query }
    fun selectFolder(folder: String) { _selectedFolder.value = folder }
    fun toggleAgentMode() { _agentMode.value = !_agentMode.value }
    fun toggleEndlessMode() {
        val next = !_endlessMode.value
        _endlessMode.value = next
        viewModelScope.launch {
            val s = container.database.settingsDao().getSettingsOnce() ?: UserSettingsEntity()
            container.database.settingsDao().upsert(s.copy(endlessModeDefault = next))
        }
    }
    fun cycleMaxAgentSteps() {
        _maxAgentSteps.value = when (_maxAgentSteps.value) {
            6 -> 12
            12 -> 24
            else -> 6
        }
    }
    fun selectActiveProject(projectId: String) {
        container.activeProjectId.value = projectId
    }
    fun clearBanner() { _statusBanner.value = null }

    fun syncProviderModels(provider: AIProviderEntity) {
        viewModelScope.launch {
            _isSyncingModels.value = provider.id
            val fetched = aiClient.fetchAvailableModels(provider)
            _isSyncingModels.value = null
            fetched.onSuccess { list ->
                val custom = container.database.aiProviderDao().getModelsOnce()
                    .filter { it.providerId == provider.id && it.id.contains("_custom_") }
                val merged = (custom + list).distinctBy { it.modelIdentifier }
                container.database.aiProviderDao().deleteModelsForProvider(provider.id)
                container.database.aiProviderDao().upsertModels(merged)
                _statusBanner.value = "Synced ${list.size} model(s) from ${provider.name} API."
            }.onFailure { err ->
                _statusBanner.value = "Model fetch failed (${provider.name}): ${err.message}"
            }
        }
    }

    fun syncAllEnabledProviderModels() {
        viewModelScope.launch {
            val enabled = container.database.aiProviderDao().getProvidersOnce().filter { it.isEnabled }
            if (enabled.isEmpty()) {
                _statusBanner.value = "No enabled AI providers to sync."
                return@launch
            }
            var totalFetched = 0
            for (prov in enabled) {
                _isSyncingModels.value = prov.id
                aiClient.fetchAvailableModels(prov).onSuccess { list ->
                    val custom = container.database.aiProviderDao().getModelsOnce()
                        .filter { it.providerId == prov.id && it.id.contains("_custom_") }
                    val merged = (custom + list).distinctBy { it.modelIdentifier }
                    container.database.aiProviderDao().deleteModelsForProvider(prov.id)
                    container.database.aiProviderDao().upsertModels(merged)
                    totalFetched += list.size
                }
            }
            _isSyncingModels.value = null
            _statusBanner.value = "Synced $totalFetched live model(s) across ${enabled.size} provider(s)."
        }
    }

    fun uploadResearchFileToWorkspace(resolver: ContentResolver, uri: Uri) {
        viewModelScope.launch {
            val attachment = chatRepo.readAttachmentFromUri(resolver, uri)
            if (attachment == null) {
                _statusBanner.value = "Could not read selected research file."
                return@launch
            }
            _pendingAttachments.value = _pendingAttachments.value + attachment

            val existingProj = container.activeProjectId.value?.let { container.database.projectDao().getProject(it) }
                ?: container.projectManager.createProject(
                    name = "Research Build Workspace",
                    description = "Autonomous 24/7 workspace seeded from uploaded research spec",
                    primaryLanguage = "Kotlin"
                ).also { container.activeProjectId.value = it.id }

            val safeName = attachment.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val relPath = "research/$safeName"
            val contentToSave = attachment.extractedText.ifBlank { "[Attached image/binary: ${attachment.name}]" }
            container.projectManager.writeFile(existingProj, relPath, contentToSave)
            _pendingResearchPaths.value = (_pendingResearchPaths.value + relPath).distinct()
            _statusBanner.value = "Saved research spec to ${existingProj.name}/$relPath"
        }
    }

    fun enqueueResearchPrompt(
        title: String,
        promptText: String,
        endless: Boolean = _endlessMode.value,
        runNow: Boolean = true
    ) {
        val cleanPrompt = promptText.trim()
        if (cleanPrompt.isBlank()) return
        viewModelScope.launch {
            val conv = uiState.value.activeConversation ?: chatRepo.createConversation(
                title = title.ifBlank { cleanPrompt.take(36) },
                mode = ChatMode.AGENT.name
            ).also { _activeConversationId.value = it.id }

            val activeProjId = container.activeProjectId.value
                ?: container.database.settingsDao().getSettingsOnce()?.activeProjectId

            val queued = QueuedPromptEntity(
                id = "qp_" + UUID.randomUUID().toString().take(8),
                conversationId = conv.id,
                projectId = activeProjId,
                title = title.trim().ifBlank { cleanPrompt.take(40) },
                promptText = cleanPrompt,
                researchFilePathsJson = JSONArray(_pendingResearchPaths.value).toString(),
                endlessMode = endless,
                status = "QUEUED",
                lastStepSummary = "Queued for 24/7 autonomous execution"
            )
            container.database.chatDao().upsertQueuedPrompt(queued)
            _pendingResearchPaths.value = emptyList()
            _pendingAttachments.value = emptyList()

            if (runNow) {
                val settings = container.database.settingsDao().getSettingsOnce()
                AgentExecutionService.startFromForeground(container.context, "24/7 Queue: ${queued.title}")
                AgentBackgroundWorker.enqueueQueuedRecovery(
                    context = container.context,
                    requireBatteryNotLow = !(settings?.allowLowBatteryExecution ?: true)
                )
            }
            _statusBanner.value = "Enqueued '${queued.title}' for 24/7 autonomous background execution."
        }
    }

    fun runQueueNow() {
        viewModelScope.launch {
            val settings = container.database.settingsDao().getSettingsOnce()
            AgentExecutionService.startFromForeground(container.context, "Running 24/7 prompt queue")
            AgentBackgroundWorker.enqueueQueuedRecovery(
                context = container.context,
                requireBatteryNotLow = !(settings?.allowLowBatteryExecution ?: true)
            )
            _statusBanner.value = "Triggered 24/7 background prompt runner."
        }
    }

    fun deleteQueuedPrompt(id: String) {
        viewModelScope.launch {
            container.database.chatDao().deleteQueuedPrompt(id)
        }
    }

    fun approvePendingTool(approved: Boolean) {
        _pendingApproval.value = null
        approvalDeferred?.complete(approved)
        approvalDeferred = null
    }

    fun pauseAllAgents() {
        viewModelScope.launch {
            container.agentOrchestrator.pauseAll()
            container.executionMonitor.telemetry.value.sessionId?.let { sid ->
                container.executionStateManager.pauseSession(sid, "Paused by user")
            }
            AgentExecutionService.stop(container.context)
            _statusBanner.value = "Paused all running tasks."
        }
    }

    fun resumeUnfinishedTasks() {
        AgentExecutionService.startFromForeground(container.context, "Resuming unfinished tasks")
        viewModelScope.launch {
            val count = container.agentOrchestrator.resumeSafeTasks()
            val recoverable = container.executionStateManager.getLatestRecoverableSessions()
            recoverable.firstOrNull()?.let { sess ->
                activeGenerationJob?.cancel()
                activeGenerationJob = viewModelScope.launch {
                    _isStreaming.value = true
                    try {
                        container.autonomousExecutionEngine.resumeInterruptedSession(
                            sessionId = sess.id,
                            onProgress = { p -> _agentProgress.value = p },
                            onStreamingDelta = { d -> _streamingBuffer.value = d }
                        )
                    } finally {
                        _isStreaming.value = false
                        _streamingBuffer.value = ""
                        AgentExecutionService.stop(container.context)
                    }
                }
            }
            _statusBanner.value = "Resumed $count agent task(s) & ${recoverable.size} execution session(s)."
        }
    }

    fun continueLastInterruptedTask() {
        val hasRecoverable = container.executionMonitor.telemetry.value.isPaused
        if (hasRecoverable) {
            resumeUnfinishedTasks()
            return
        }
        resumeUnfinishedTasks()
        sendMessage("Continue executing any unfinished or paused development tasks on the active project, run diagnostics, and report completion.")
    }

    fun triggerWorkflow(workflow: WorkflowEntity) {
        viewModelScope.launch {
            _statusBanner.value = "Running workflow '${workflow.name}'..."
            val exec = container.workflowEngine.executeWorkflow(workflow)
            _statusBanner.value = "Workflow '${workflow.name}' -> ${exec.status}"
        }
    }

    fun syncActiveProjectToCloud() {
        val pid = container.activeProjectId.value ?: return
        viewModelScope.launch {
            val ws = container.cloudWorkspaceManager.getPrimaryWorkspace()
            val proj = container.database.projectDao().getProject(pid)
            if (ws == null || proj == null) {
                _statusBanner.value = "Configure a Cloud Workspace in DevTools -> Cloud first."
                return@launch
            }
            val res = container.cloudWorkspaceManager.syncProjectFiles(ws, proj)
            _statusBanner.value = if (res.success) "Synced '${proj.name}' to ${ws.name}" else "Cloud sync error: ${res.output.take(80)}"
        }
    }

    fun setConversationMode(conv: ConversationEntity, mode: ChatMode) {
        if (mode == ChatMode.AGENT) _agentMode.value = true
        viewModelScope.launch {
            chatRepo.updateConversation(conv.copy(mode = mode.name, updatedAt = System.currentTimeMillis()))
        }
    }

    fun setConversationModel(conv: ConversationEntity, providerId: String?, modelId: String?) {
        viewModelScope.launch {
            chatRepo.updateConversation(
                conv.copy(
                    selectedProviderId = providerId,
                    selectedModelId = modelId,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    fun setSecondaryComparisonModel(conv: ConversationEntity, modelId: String?) {
        viewModelScope.launch {
            chatRepo.updateConversation(conv.copy(secondaryModelId = modelId))
        }
    }

    fun togglePin(conv: ConversationEntity) {
        viewModelScope.launch {
            chatRepo.updateConversation(conv.copy(isPinned = !conv.isPinned))
        }
    }

    fun updateSystemInstructions(conv: ConversationEntity, instructions: String) {
        viewModelScope.launch {
            chatRepo.updateConversation(conv.copy(systemInstructions = instructions))
        }
    }

    fun deleteConversation(id: String) {
        viewModelScope.launch {
            chatRepo.deleteConversation(id)
            if (_activeConversationId.value == id) _activeConversationId.value = null
        }
    }

    fun attachFromUri(resolver: ContentResolver, uri: Uri) {
        viewModelScope.launch {
            val attachment = chatRepo.readAttachmentFromUri(resolver, uri)
            if (attachment != null) {
                _pendingAttachments.value = _pendingAttachments.value + attachment
            } else {
                _statusBanner.value = "Could not read selected attachment."
            }
        }
    }

    fun removePendingAttachment(id: String) {
        _pendingAttachments.value = _pendingAttachments.value.filterNot { it.id == id }
    }

    fun toggleBookmark(message: MessageEntity) {
        viewModelScope.launch {
            chatRepo.saveMessage(message.copy(isBookmarked = !message.isBookmarked))
        }
    }

    fun editMessage(message: MessageEntity, newContent: String) {
        viewModelScope.launch {
            chatRepo.saveMessage(message.copy(content = newContent))
        }
    }

    fun sendMessage(userText: String) {
        val clean = userText.trim()
        val atts = _pendingAttachments.value
        if (clean.isEmpty() && atts.isEmpty()) return

        activeGenerationJob?.cancel()
        activeGenerationJob = viewModelScope.launch {
            val conv = uiState.value.activeConversation ?: chatRepo.createConversation(
                title = clean.take(36).ifBlank { "Attachment Session" }
            ).also { _activeConversationId.value = it.id }

            val attachmentNotes = atts.filter { !it.isImage && it.extractedText.isNotBlank() }
                .joinToString("\n\n") { "[Attachment: ${it.name}]\n${it.extractedText}" }
            val fullUserContent = buildString {
                if (clean.isNotBlank()) append(clean)
                if (attachmentNotes.isNotBlank()) {
                    if (isNotEmpty()) append("\n\n")
                    append(attachmentNotes)
                }
            }

            val userMsg = MessageEntity(
                id = UUID.randomUUID().toString(),
                conversationId = conv.id,
                role = "USER",
                content = fullUserContent,
                attachmentsJson = chatRepo.serializeAttachments(atts),
                tokenCount = aiClient.estimateTokens(fullUserContent.length)
            )
            chatRepo.saveMessage(userMsg)
            _pendingAttachments.value = emptyList()
            val attachedResearch = _pendingResearchPaths.value
            if (attachedResearch.isNotEmpty()) {
                _pendingResearchPaths.value = emptyList()
            }

            val updatedTitle = if (conv.title == "New Session" || conv.title.endsWith("Session")) {
                clean.take(40).ifBlank { conv.title }
            } else conv.title

            chatRepo.updateConversation(
                conv.copy(title = updatedTitle, updatedAt = System.currentTimeMillis())
            )

            generateAssistantResponse(conv, atts.mapNotNull { if (it.isImage) it.imageBase64 else null })
        }
    }

    fun regenerateLastResponse(conv: ConversationEntity) {
        activeGenerationJob?.cancel()
        activeGenerationJob = viewModelScope.launch {
            generateAssistantResponse(conv, emptyList(), branchIndex = 1)
        }
    }

    fun stopGeneration() {
        approvalDeferred?.complete(false)
        approvalDeferred = null
        _pendingApproval.value = null
        activeGenerationJob?.cancel()
        activeGenerationJob = null
        val partial = _streamingBuffer.value
        val conv = uiState.value.activeConversation
        if (partial.isNotBlank() && conv != null) {
            viewModelScope.launch {
                chatRepo.saveMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = conv.id,
                        role = "ASSISTANT",
                        content = "$partial\n\n[Generation stopped by owner]",
                        modelLabel = _lastRouting.value?.model?.displayName
                    )
                )
            }
        }
        _isStreaming.value = false
        _streamingBuffer.value = ""
        _secondaryStreamingBuffer.value = ""
        _agentProgress.value = _agentProgress.value.copy(isRunning = false, statusLabel = "Stopped")
        _toolActivity.value = null
        viewModelScope.launch {
            container.agentOrchestrator.pauseAll()
            container.executionMonitor.telemetry.value.sessionId?.let { sid ->
                container.executionStateManager.pauseSession(sid, "Stopped by owner")
                container.executionMonitor.update { it.copy(isRunning = false, isPaused = true, currentActivity = "Paused by owner") }
            }
            val pending = container.database.chatDao().getPendingQueuedPromptsOnce()
            pending.filter { it.status == "RUNNING" }.forEach { q ->
                container.database.chatDao().upsertQueuedPrompt(
                    q.copy(status = "STOPPED", lastStepSummary = "Stopped by owner at step ${q.currentIteration}", updatedAt = System.currentTimeMillis())
                )
            }
        }
        AgentExecutionService.stop(container.context)
    }

    private suspend fun generateAssistantResponse(
        conv: ConversationEntity,
        imageBase64s: List<String>,
        branchIndex: Int = 0
    ) {
        val providers = container.database.aiProviderDao().getProvidersOnce()
        val models = container.database.aiProviderDao().getModelsOnce()
        val settings: UserSettingsEntity? = container.database.settingsDao().getSettingsOnce()
        val mode = runCatching { ChatMode.valueOf(conv.mode) }.getOrDefault(ChatMode.NORMAL)
        val history = container.database.chatDao().getMessagesOnce(conv.id).takeLast(16)

        val decision = router.selectModel(
            RoutingRequest(
                mode = if (_agentMode.value) ChatMode.AGENT else mode,
                estimatedContextTokens = history.sumOf { it.tokenCount }.coerceAtLeast(1024),
                requiresVision = imageBase64s.isNotEmpty(),
                requiresTools = _agentMode.value,
                explicitProviderId = conv.selectedProviderId,
                explicitModelId = conv.selectedModelId
            ),
            providers,
            models,
            settings
        )
        _lastRouting.value = decision

        if (decision.provider == null || decision.model == null) {
            chatRepo.saveMessage(
                MessageEntity(
                    id = UUID.randomUUID().toString(),
                    conversationId = conv.id,
                    role = "ASSISTANT",
                    content = "No enabled AI provider/model is configured. Open Settings -> AI Providers to add an API key (OpenAI, Anthropic, Gemini, NVIDIA, OpenRouter, or Custom endpoint) and run Test Connection.",
                    isError = true
                )
            )
            return
        }

        // Progressive memory retrieval
        _toolActivity.value = "Retrieving scoped memory..."
        val query = history.lastOrNull()?.content?.take(60).orEmpty()
        val memories = memoryRepo.retrieveProgressiveContext(query, limit = 4)
        val memoryBlock = if (memories.isNotEmpty()) {
            "\n\nRelevant Memory:\n" + memories.joinToString("\n") { "- ${it.title}: ${it.content.take(200)}" }
        } else ""

        val isAutonomousAgentRun = _agentMode.value || mode == ChatMode.AGENT
        val systemText = buildString {
            append(settings?.customSystemPrompt.orEmpty())
            append("\nMode: ${mode.label} — ${mode.systemDirective}")
            if (conv.systemInstructions.isNotBlank()) append("\nConversation Instructions: ${conv.systemInstructions}")
            append(memoryBlock)
        }

        val promptMessages = mutableListOf(ChatPromptMessage("system", systemText))
        history.forEachIndexed { idx, m ->
            val imgs = if (idx == history.lastIndex && m.role == "USER") imageBase64s else emptyList()
            promptMessages.add(
                ChatPromptMessage(
                    role = when (m.role) {
                        "ASSISTANT" -> "assistant"
                        "SYSTEM" -> "system"
                        "TOOL" -> "user"
                        else -> "user"
                    },
                    content = if (m.role == "TOOL") "[Previous Tool Execution]\n${m.content}" else m.content,
                    imageBase64List = imgs
                )
            )
        }

        if (isAutonomousAgentRun) {
            _isStreaming.value = true
            _streamingBuffer.value = ""
            val activeProjId = container.activeProjectId.value
            val activeProj = activeProjId?.let { container.database.projectDao().getProject(it) }
            if (activeProj != null) {
                runCatching { container.projectManager.analyzeAndIndexProjectMemory(activeProj) }
            }
            AgentExecutionService.startFromForeground(
                container.context,
                if (_endlessMode.value) "Endless Agent Loop (∞)" else "Chat Agent Loop (${_maxAgentSteps.value} steps)"
            )
            try {
                val userReq = history.lastOrNull { it.role == "USER" }?.content
                    ?: promptMessages.lastOrNull { it.role == "user" }?.content
                    ?: conv.title
                container.autonomousExecutionEngine.startNewExecution(
                    conversation = conv,
                    userRequest = userReq,
                    provider = decision.provider,
                    model = decision.model,
                    projectId = activeProj?.id ?: conv.projectId,
                    initialPromptMessages = promptMessages,
                    maxCycles = _maxAgentSteps.value,
                    endlessMode = _endlessMode.value,
                    requestApproval = { approval ->
                        val deferred = CompletableDeferred<Boolean>()
                        approvalDeferred = deferred
                        _pendingApproval.value = approval
                        try {
                            deferred.await()
                        } finally {
                            _pendingApproval.value = null
                            approvalDeferred = null
                        }
                    },
                    onProgress = { progress ->
                        _agentProgress.value = progress
                        _toolActivity.value = progress.statusLabel
                    },
                    onStreamingDelta = { fullBuf ->
                        _streamingBuffer.value = fullBuf
                    }
                )
            } finally {
                _pendingApproval.value = null
                approvalDeferred?.cancel()
                approvalDeferred = null
                _toolActivity.value = null
                _isStreaming.value = false
                _streamingBuffer.value = ""
                AgentExecutionService.stop(container.context)
            }
            return
        }

        _isStreaming.value = true
        _streamingBuffer.value = ""
        val chain = router.selectModelChain(
            RoutingRequest(
                mode = mode,
                estimatedContextTokens = history.sumOf { it.tokenCount }.coerceAtLeast(1024),
                requiresVision = imageBase64s.isNotEmpty(),
                requiresTools = false,
                explicitProviderId = conv.selectedProviderId,
                explicitModelId = conv.selectedModelId
            ),
            providers,
            models,
            settings
        )

        var finalReply = ""
        var errorMsg: String? = null
        var totalMsgTokens = 0
        var costUsd = 0.0
        var usedModel = decision.model
        var usedProvider = decision.provider

        for (candidate in chain) {
            val prov = candidate.provider ?: continue
            val mod = candidate.model ?: continue
            usedProvider = prov
            usedModel = mod
            _streamingBuffer.value = ""
            finalReply = ""
            errorMsg = null
            _toolActivity.value = "${mod.displayName} streaming..."

            chatRepo.streamAssistantReply(prov, mod, promptMessages).collect { chunk ->
                when (chunk) {
                    is StreamChunk.Delta -> {
                        _streamingBuffer.value += chunk.text
                    }
                    is StreamChunk.Completed -> {
                        finalReply = chunk.fullText
                        totalMsgTokens = chunk.promptTokens + chunk.completionTokens
                        costUsd = (chunk.promptTokens / 1000.0) * mod.inputCostPer1kUsd +
                            (chunk.completionTokens / 1000.0) * mod.outputCostPer1kUsd
                        chatRepo.recordUsage(prov, mod, chunk.promptTokens, chunk.completionTokens, chunk.latencyMs, true)
                    }
                    is StreamChunk.Error -> {
                        errorMsg = chunk.message
                        chatRepo.recordUsage(prov, mod, 0, 0, 0L, false, chunk.message)
                    }
                }
            }
            if (finalReply.isNotBlank()) break
        }

        _toolActivity.value = null
        _isStreaming.value = false
        _streamingBuffer.value = ""

        val savedText = if (errorMsg != null && finalReply.isBlank()) {
            "Provider Error (${usedProvider?.name ?: "Provider"}): $errorMsg"
        } else {
            finalReply.ifBlank { "(Empty response)" }
        }

        chatRepo.saveMessage(
            MessageEntity(
                id = UUID.randomUUID().toString(),
                conversationId = conv.id,
                branchIndex = branchIndex,
                role = "ASSISTANT",
                content = savedText,
                modelLabel = usedModel?.displayName ?: "Model",
                tokenCount = totalMsgTokens,
                costUsd = costUsd,
                isError = errorMsg != null && finalReply.isBlank()
            )
        )
        chatRepo.updateConversation(
            conv.copy(
                totalTokens = conv.totalTokens + totalMsgTokens,
                estimatedCostUsd = conv.estimatedCostUsd + costUsd,
                updatedAt = System.currentTimeMillis()
            )
        )

        // Multi-model comparison if secondary model selected
        val secId = conv.secondaryModelId
        if (mode == ChatMode.MULTI_MODEL && !secId.isNullOrBlank()) {
            val secModel = models.firstOrNull { it.id == secId }
            val secProv = secModel?.let { m -> providers.firstOrNull { it.id == m.providerId && it.isEnabled } }
            if (secModel != null && secProv != null) {
                _secondaryStreamingBuffer.value = ""
                var secReply = ""
                chatRepo.streamAssistantReply(secProv, secModel, promptMessages).collect { chunk ->
                    when (chunk) {
                        is StreamChunk.Delta -> _secondaryStreamingBuffer.value += chunk.text
                        is StreamChunk.Completed -> secReply = chunk.fullText
                        is StreamChunk.Error -> secReply = "Comparison error: ${chunk.message}"
                    }
                }
                _secondaryStreamingBuffer.value = ""
                chatRepo.saveMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = conv.id,
                        branchIndex = 1,
                        role = "ASSISTANT",
                        content = secReply,
                        modelLabel = "${secModel.displayName} (Compare)"
                    )
                )
            }
        }
    }

    suspend fun exportActiveMarkdown(): String {
        val id = uiState.value.activeConversation?.id ?: return ""
        return chatRepo.exportConversationMarkdown(id)
    }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = ChatViewModel(container) as T
    }
}
