package com.example.modules.chat

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.modules.core.database.ConversationEntity
import com.example.modules.core.database.MessageEntity
import com.example.modules.designsystem.CompactHeaderBar
import com.example.modules.designsystem.EmptyWorkstationState
import com.example.modules.designsystem.MonoCodeBlock
import com.example.modules.designsystem.StatusPill
import com.example.modules.modelrouter.ChatMode
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.EmeraldPrimary
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    isExpandedWidth: Boolean,
    onOpenSnippetInEditor: (String, String) -> Unit,
    onOpenProviders: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)

    var messageInput by remember { mutableStateOf("") }
    var showModeMenu by remember { mutableStateOf(false) }
    var showModelMenu by remember { mutableStateOf(false) }
    var showSystemPromptDialog by remember { mutableStateOf(false) }
    var editingMessage by remember { mutableStateOf<MessageEntity?>(null) }

    // Text-to-Speech
    var ttsReady by remember { mutableStateOf(false) }
    val tts = remember {
        TextToSpeech(context) { status ->
            ttsReady = (status == TextToSpeech.SUCCESS)
        }
    }
    DisposableEffect(Unit) {
        onDispose { tts.shutdown() }
    }

    // Photo Picker (zero-permission)
    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        uri?.let { viewModel.attachFromUri(context.contentResolver, it) }
    }

    // SAF Document Picker
    val docPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.attachFromUri(context.contentResolver, it) }
    }

    // SAF Chat Export
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/markdown")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val md = viewModel.exportActiveMarkdown()
                context.contentResolver.openOutputStream(uri)?.use { it.write(md.toByteArray()) }
            }
        }
    }

    // Voice Input
    val voiceLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val matches = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spoken = matches?.firstOrNull().orEmpty()
            if (spoken.isNotBlank()) {
                messageInput = if (messageInput.isBlank()) spoken else "$messageInput $spoken"
            }
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(state.messages.size, state.streamingBuffer) {
        val target = state.messages.size
        if (target > 0) listState.animateScrollToItem((target - 1).coerceAtLeast(0))
    }

    val conversationSidebar: @Composable () -> Unit = {
        ConversationListPane(
            conversations = state.conversations,
            activeId = state.activeConversation?.id,
            searchQuery = state.searchQuery,
            onSearchChange = viewModel::updateSearchQuery,
            onSelect = { id ->
                viewModel.selectConversation(id)
                scope.launch { drawerState.close() }
            },
            onCreate = {
                viewModel.createNewConversation()
                scope.launch { drawerState.close() }
            },
            onTogglePin = viewModel::togglePin,
            onDelete = viewModel::deleteConversation
        )
    }

    val mainChatPane: @Composable () -> Unit = {
        Column(modifier = Modifier.fillMaxSize().imePadding()) {
            val activeConv = state.activeConversation
            val currentMode = activeConv?.mode?.let { runCatching { ChatMode.valueOf(it) }.getOrNull() } ?: ChatMode.NORMAL
            val selectedModelName = state.models.firstOrNull { it.id == activeConv?.selectedModelId }?.displayName
                ?: state.lastRoutingDecision?.model?.displayName
                ?: "Auto Router"

            CompactHeaderBar(
                title = activeConv?.title ?: "AI Workstation Chat",
                subtitle = "${currentMode.label} · $selectedModelName · ${activeConv?.totalTokens ?: 0} tok",
                navigationIcon = if (!isExpandedWidth) {
                    {
                        IconButton(
                            onClick = { scope.launch { drawerState.open() } },
                            modifier = Modifier.testTag("chat_drawer_button")
                        ) {
                            Icon(Icons.Outlined.Menu, contentDescription = "Conversations")
                        }
                    }
                } else null,
                actions = {
                    // Mode selector
                    Box {
                        TextButton(
                            onClick = { showModeMenu = true },
                            modifier = Modifier.testTag("chat_mode_button")
                        ) {
                            Text(currentMode.label, style = MaterialTheme.typography.labelMedium)
                        }
                        DropdownMenu(expanded = showModeMenu, onDismissRequest = { showModeMenu = false }) {
                            ChatMode.entries.forEach { mode ->
                                DropdownMenuItem(
                                    text = { Text(mode.label) },
                                    onClick = {
                                        activeConv?.let { viewModel.setConversationMode(it, mode) }
                                            ?: viewModel.createNewConversation(mode)
                                        showModeMenu = false
                                    }
                                )
                            }
                        }
                    }

                    // Model selector
                    Box {
                        TextButton(
                            onClick = { showModelMenu = true },
                            modifier = Modifier.testTag("chat_model_button")
                        ) {
                            Text("Model", style = MaterialTheme.typography.labelMedium, color = CyanAccent)
                        }
                        DropdownMenu(expanded = showModelMenu, onDismissRequest = { showModelMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Auto Router (Recommended)") },
                                onClick = {
                                    activeConv?.let { viewModel.setConversationModel(it, null, null) }
                                    showModelMenu = false
                                }
                            )
                            state.models.forEach { model ->
                                DropdownMenuItem(
                                    text = { Text("${model.displayName} (${model.tier})") },
                                    onClick = {
                                        activeConv?.let { viewModel.setConversationModel(it, model.providerId, model.id) }
                                        showModelMenu = false
                                    }
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("Configure Providers & Keys...") },
                                onClick = {
                                    showModelMenu = false
                                    onOpenProviders()
                                }
                            )
                        }
                    }

                    IconButton(
                        onClick = { showSystemPromptDialog = true },
                        modifier = Modifier.testTag("chat_instructions_button")
                    ) {
                        Icon(Icons.Outlined.Tune, contentDescription = "System Instructions")
                    }

                    IconButton(
                        onClick = {
                            val title = (activeConv?.title ?: "devos_chat").replace(Regex("[^a-zA-Z0-9_-]"), "_")
                            exportLauncher.launch("$title.md")
                        },
                        modifier = Modifier.testTag("chat_export_button")
                    ) {
                        Icon(Icons.Outlined.Download, contentDescription = "Export Markdown")
                    }
                }
            )

            // Tool Activity / Routing status strip
            if (state.toolActivityLabel != null || state.lastRoutingDecision != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    state.toolActivityLabel?.let {
                        StatusPill(label = it, color = EmeraldPrimary)
                    }
                    state.lastRoutingDecision?.let { decision ->
                        Text(
                            text = decision.reason,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            }

            // Message Thread
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (state.messages.isEmpty() && !state.isStreaming) {
                    EmptyWorkstationState(
                        icon = Icons.Outlined.Forum,
                        title = "Personal AI Developer OS",
                        message = if (state.providers.none { it.isEnabled }) {
                            "Configure an AI provider key (OpenAI, Anthropic, Gemini, NVIDIA, OpenRouter, or Custom) to start streaming responses."
                        } else {
                            "Start a conversation, attach code/documents, or toggle Agent Mode for structured reasoning."
                        },
                        actionLabel = if (state.providers.none { it.isEnabled }) "Configure AI Provider" else "New Session",
                        onAction = {
                            if (state.providers.none { it.isEnabled }) onOpenProviders()
                            else viewModel.createNewConversation()
                        },
                        modifier = Modifier.align(Alignment.Center)
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(state.messages, key = { it.id }) { msg ->
                            MessageBubble(
                                message = msg,
                                onToggleBookmark = { viewModel.toggleBookmark(msg) },
                                onEdit = { editingMessage = msg },
                                onSpeak = {
                                    if (ttsReady) {
                                        tts.language = Locale.US
                                        tts.speak(msg.content.take(1500), TextToSpeech.QUEUE_FLUSH, null, msg.id)
                                    }
                                },
                                onRegenerate = {
                                    activeConv?.let { viewModel.regenerateLastResponse(it) }
                                },
                                onOpenInEditor = onOpenSnippetInEditor
                            )
                        }
                        if (state.isStreaming && state.streamingBuffer.isNotEmpty()) {
                            item("streaming_live") {
                                MessageBubble(
                                    message = MessageEntity(
                                        id = "streaming",
                                        conversationId = activeConv?.id.orEmpty(),
                                        role = "ASSISTANT",
                                        content = state.streamingBuffer,
                                        modelLabel = state.lastRoutingDecision?.model?.displayName
                                    ),
                                    onToggleBookmark = {},
                                    onEdit = {},
                                    onSpeak = {},
                                    onRegenerate = {},
                                    onOpenInEditor = onOpenSnippetInEditor,
                                    isStreaming = true
                                )
                            }
                        }
                        if (state.secondaryStreamingBuffer.isNotEmpty()) {
                            item("streaming_secondary") {
                                MessageBubble(
                                    message = MessageEntity(
                                        id = "streaming_sec",
                                        conversationId = activeConv?.id.orEmpty(),
                                        role = "ASSISTANT",
                                        content = state.secondaryStreamingBuffer,
                                        modelLabel = "Comparison Model"
                                    ),
                                    onToggleBookmark = {},
                                    onEdit = {},
                                    onSpeak = {},
                                    onRegenerate = {},
                                    onOpenInEditor = onOpenSnippetInEditor,
                                    isStreaming = true
                                )
                            }
                        }
                    }
                }
            }

            // Pending Attachments strip
            if (state.pendingAttachments.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    state.pendingAttachments.forEach { att ->
                        AssistChip(
                            onClick = { viewModel.removePendingAttachment(att.id) },
                            label = { Text(att.name, maxLines = 1) },
                            trailingIcon = {
                                Icon(Icons.Outlined.Close, contentDescription = "Remove attachment", modifier = Modifier.size(16.dp))
                            },
                            colors = AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                        )
                    }
                }
            }

            // Composer Bar
            Surface(
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FilterChip(
                            selected = state.agentModeEnabled,
                            onClick = viewModel::toggleAgentMode,
                            label = { Text("Agent Mode", style = MaterialTheme.typography.labelSmall) },
                            leadingIcon = { Icon(Icons.Outlined.SmartToy, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.testTag("chat_agent_mode_toggle")
                        )
                        IconButton(
                            onClick = {
                                photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                            modifier = Modifier.testTag("chat_image_button")
                        ) {
                            Icon(Icons.Outlined.Image, contentDescription = "Attach image")
                        }
                        IconButton(
                            onClick = { docPicker.launch(arrayOf("text/*", "application/pdf", "application/json", "*/*")) },
                            modifier = Modifier.testTag("chat_file_button")
                        ) {
                            Icon(Icons.Outlined.AttachFile, contentDescription = "Attach document")
                        }
                        IconButton(
                            onClick = {
                                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                }
                                runCatching { voiceLauncher.launch(intent) }
                            },
                            modifier = Modifier.testTag("chat_voice_button")
                        ) {
                            Icon(Icons.Outlined.Mic, contentDescription = "Voice input")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = messageInput,
                            onValueChange = { messageInput = it },
                            placeholder = { Text("Ask DevOS, inspect code, or run an agent task...") },
                            maxLines = 5,
                            modifier = Modifier.weight(1f).testTag("chat_message_input")
                        )
                        if (state.isStreaming) {
                            IconButton(
                                onClick = viewModel::stopGeneration,
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(CoralError.copy(alpha = 0.2f))
                                    .testTag("chat_stop_button")
                            ) {
                                Icon(Icons.Outlined.StopCircle, contentDescription = "Stop generation", tint = CoralError)
                            }
                        } else {
                            IconButton(
                                onClick = {
                                    val txt = messageInput
                                    messageInput = ""
                                    viewModel.sendMessage(txt)
                                },
                                enabled = messageInput.isNotBlank() || state.pendingAttachments.isNotEmpty(),
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(EmeraldPrimary.copy(alpha = 0.2f))
                                    .testTag("chat_send_button")
                            ) {
                                Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = "Send", tint = EmeraldPrimary)
                            }
                        }
                    }
                }
            }
        }
    }

    if (isExpandedWidth) {
        Row(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .width(280.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surface)
            ) {
                conversationSidebar()
            }
            Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outline))
            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                mainChatPane()
            }
        }
    } else {
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ModalDrawerSheet(modifier = Modifier.widthIn(max = 300.dp)) {
                    conversationSidebar()
                }
            }
        ) {
            mainChatPane()
        }
    }

    // Edit Message Dialog
    editingMessage?.let { target ->
        var editedText by remember(target.id) { mutableStateOf(target.content) }
        AlertDialog(
            onDismissRequest = { editingMessage = null },
            title = { Text("Edit Message") },
            text = {
                OutlinedTextField(
                    value = editedText,
                    onValueChange = { editedText = it },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 8
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.editMessage(target, editedText)
                    editingMessage = null
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { editingMessage = null }) { Text("Cancel") }
            }
        )
    }

    // Custom System Instructions Dialog
    if (showSystemPromptDialog) {
        val conv = state.activeConversation
        var promptDraft by remember(conv?.id) { mutableStateOf(conv?.systemInstructions.orEmpty()) }
        AlertDialog(
            onDismissRequest = { showSystemPromptDialog = false },
            title = { Text("Conversation System Instructions") },
            text = {
                OutlinedTextField(
                    value = promptDraft,
                    onValueChange = { promptDraft = it },
                    placeholder = { Text("Custom constraints, coding style, or persona...") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 8
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    conv?.let { viewModel.updateSystemInstructions(it, promptDraft) }
                    showSystemPromptDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showSystemPromptDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun ConversationListPane(
    conversations: List<ConversationEntity>,
    activeId: String?,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    onSelect: (String) -> Unit,
    onCreate: () -> Unit,
    onTogglePin: (ConversationEntity) -> Unit,
    onDelete: (String) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().padding(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Sessions", style = MaterialTheme.typography.titleMedium)
            IconButton(onClick = onCreate, modifier = Modifier.testTag("new_conversation_button")) {
                Icon(Icons.Outlined.Add, contentDescription = "New Conversation", tint = EmeraldPrimary)
            }
        }
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchChange,
            placeholder = { Text("Search sessions...") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
        )
        val filtered = remember(conversations, searchQuery) {
            if (searchQuery.isBlank()) conversations
            else conversations.filter { it.title.contains(searchQuery, ignoreCase = true) || it.folder.contains(searchQuery, true) }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(filtered, key = { it.id }) { conv ->
                val isSelected = conv.id == activeId
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
                        .border(
                            1.dp,
                            if (isSelected) EmeraldPrimary.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outline,
                            RoundedCornerShape(6.dp)
                        )
                        .clickable { onSelect(conv.id) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = conv.title,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${conv.mode} · ${conv.folder}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { onTogglePin(conv) }, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = if (conv.isPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                            contentDescription = "Pin conversation",
                            modifier = Modifier.size(16.dp),
                            tint = if (conv.isPinned) AmberWarn else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { onDelete(conv.id) }, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "Delete conversation",
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(
    message: MessageEntity,
    onToggleBookmark: () -> Unit,
    onEdit: () -> Unit,
    onSpeak: () -> Unit,
    onRegenerate: () -> Unit,
    onOpenInEditor: (String, String) -> Unit,
    isStreaming: Boolean = false
) {
    val isUser = message.role == "USER"
    val borderColor = when {
        message.isError -> CoralError.copy(alpha = 0.6f)
        isUser -> CyanAccent.copy(alpha = 0.4f)
        else -> MaterialTheme.colorScheme.outline
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (isUser) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface)
            .border(1.dp, borderColor, RoundedCornerShape(8.dp))
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusPill(
                    label = if (isUser) "OWNER" else (message.modelLabel ?: "ASSISTANT"),
                    color = if (isUser) CyanAccent else if (message.isError) CoralError else EmeraldPrimary,
                    showDot = isStreaming
                )
                if (message.tokenCount > 0) {
                    Text("${message.tokenCount} tok", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (!isStreaming) {
                Row {
                    IconButton(onClick = onToggleBookmark, modifier = Modifier.size(32.dp)) {
                        Icon(
                            if (message.isBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                            contentDescription = "Bookmark",
                            modifier = Modifier.size(16.dp),
                            tint = if (message.isBookmarked) AmberWarn else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Outlined.Edit, contentDescription = "Edit message", modifier = Modifier.size(16.dp))
                    }
                    if (!isUser) {
                        IconButton(onClick = onSpeak, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.AutoMirrored.Outlined.VolumeUp, contentDescription = "Read aloud", modifier = Modifier.size(16.dp))
                        }
                        IconButton(onClick = onRegenerate, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Outlined.Refresh, contentDescription = "Regenerate branch", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        val segments = remember(message.content) { MarkdownBlockParser.parse(message.content) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            segments.forEach { seg ->
                when (seg) {
                    is MarkdownSegment.Text -> Text(
                        text = seg.markdown,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    is MarkdownSegment.Code -> MonoCodeBlock(
                        code = seg.code,
                        language = seg.language,
                        onOpenInEditor = onOpenInEditor
                    )
                }
            }
        }
    }
}
