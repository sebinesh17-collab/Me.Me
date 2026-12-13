package com.example.modules.chat

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.modules.aiprovider.AIProviderClient
import com.example.modules.aiprovider.ChatPromptMessage
import com.example.modules.aiprovider.StreamChunk
import com.example.modules.core.AppContainer
import com.example.modules.core.database.AIModelEntity
import com.example.modules.core.database.AIProviderEntity
import com.example.modules.core.database.ConversationEntity
import com.example.modules.core.database.MessageEntity
import com.example.modules.core.database.UserSettingsEntity
import com.example.modules.memory.MemoryAndKnowledgeRepository
import com.example.modules.modelrouter.ChatMode
import com.example.modules.modelrouter.ModelRouter
import com.example.modules.modelrouter.RoutingDecision
import com.example.modules.modelrouter.RoutingRequest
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
    val searchQuery: String = "",
    val selectedFolder: String = "All",
    val pendingAttachments: List<ChatAttachment> = emptyList(),
    val isStreaming: Boolean = false,
    val streamingBuffer: String = "",
    val secondaryStreamingBuffer: String = "",
    val lastRoutingDecision: RoutingDecision? = null,
    val agentModeEnabled: Boolean = false,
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
    private val _agentMode = MutableStateFlow(false)
    private val _toolActivity = MutableStateFlow<String?>(null)
    private val _statusBanner = MutableStateFlow<String?>(null)

    private var activeGenerationJob: Job? = null

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val activeMessagesFlow = _activeConversationId.flatMapLatest { id ->
        if (id == null) flowOf(emptyList()) else chatRepo.observeMessages(id)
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
            searchQuery = _searchQuery.value,
            selectedFolder = _selectedFolder.value,
            pendingAttachments = _pendingAttachments.value,
            isStreaming = _isStreaming.value,
            streamingBuffer = _streamingBuffer.value,
            secondaryStreamingBuffer = _secondaryStreamingBuffer.value,
            lastRoutingDecision = _lastRouting.value,
            agentModeEnabled = _agentMode.value,
            toolActivityLabel = _toolActivity.value,
            statusBanner = _statusBanner.value
        )
    }.combine(_streamingBuffer) { state, buf ->
        state.copy(streamingBuffer = buf, isStreaming = _isStreaming.value)
    }.combine(_pendingAttachments) { state, atts ->
        state.copy(
            pendingAttachments = atts,
            searchQuery = _searchQuery.value,
            selectedFolder = _selectedFolder.value,
            agentModeEnabled = _agentMode.value,
            toolActivityLabel = _toolActivity.value,
            statusBanner = _statusBanner.value,
            lastRoutingDecision = _lastRouting.value,
            secondaryStreamingBuffer = _secondaryStreamingBuffer.value
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ChatUiState())

    init {
        viewModelScope.launch {
            chatRepo.observeConversations().collect { list ->
                if (_activeConversationId.value == null && list.isNotEmpty()) {
                    _activeConversationId.value = list.first().id
                }
            }
        }
    }

    fun selectConversation(id: String) {
        _activeConversationId.value = id
    }

    fun createNewConversation(mode: ChatMode = ChatMode.NORMAL, folder: String = "General") {
        viewModelScope.launch {
            val conv = chatRepo.createConversation(
                title = "${mode.label} Session",
                mode = mode.name,
                folder = folder
            )
            _activeConversationId.value = conv.id
        }
    }

    fun updateSearchQuery(query: String) { _searchQuery.value = query }
    fun selectFolder(folder: String) { _selectedFolder.value = folder }
    fun toggleAgentMode() { _agentMode.value = !_agentMode.value }
    fun clearBanner() { _statusBanner.value = null }

    fun setConversationMode(conv: ConversationEntity, mode: ChatMode) {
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
        _toolActivity.value = null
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

        val systemText = buildString {
            append(settings?.customSystemPrompt.orEmpty())
            append("\nMode: ${mode.label} — ${mode.systemDirective}")
            if (conv.systemInstructions.isNotBlank()) append("\nConversation Instructions: ${conv.systemInstructions}")
            if (_agentMode.value) append("\nAgent Mode Active: break down steps and verify assumptions.")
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
                        else -> "user"
                    },
                    content = m.content,
                    imageBase64List = imgs
                )
            )
        }

        _isStreaming.value = true
        _streamingBuffer.value = ""
        _toolActivity.value = "${decision.model.displayName} streaming..."

        var finalReply = ""
        var errorMsg: String? = null
        var totalMsgTokens = 0
        var costUsd = 0.0

        chatRepo.streamAssistantReply(decision.provider, decision.model, promptMessages).collect { chunk ->
            when (chunk) {
                is StreamChunk.Delta -> {
                    _streamingBuffer.value += chunk.text
                }
                is StreamChunk.Completed -> {
                    finalReply = chunk.fullText
                    totalMsgTokens = chunk.promptTokens + chunk.completionTokens
                    costUsd = (chunk.promptTokens / 1000.0) * decision.model.inputCostPer1kUsd +
                        (chunk.completionTokens / 1000.0) * decision.model.outputCostPer1kUsd
                    chatRepo.recordUsage(
                        decision.provider,
                        decision.model,
                        chunk.promptTokens,
                        chunk.completionTokens,
                        chunk.latencyMs,
                        true
                    )
                }
                is StreamChunk.Error -> {
                    errorMsg = chunk.message
                    chatRepo.recordUsage(decision.provider, decision.model, 0, 0, 0L, false, chunk.message)
                }
            }
        }

        _toolActivity.value = null
        _isStreaming.value = false
        _streamingBuffer.value = ""

        val savedText = if (errorMsg != null && finalReply.isBlank()) {
            "Provider Error (${decision.provider.name}): $errorMsg"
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
                modelLabel = decision.model.displayName,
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
