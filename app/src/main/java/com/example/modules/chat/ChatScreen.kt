package com.example.modules.chat

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.outlined.AllInclusive
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.QueuePlayNext
import androidx.compose.material.icons.outlined.Sync
import com.example.modules.core.database.ConversationEntity
import com.example.modules.core.database.MessageEntity
import com.example.modules.designsystem.CompactHeaderBar
import com.example.modules.designsystem.EmptyWorkstationState
import com.example.modules.designsystem.LiveAIStudioConsoleCard
import com.example.modules.designsystem.MonoCodeBlock
import com.example.modules.designsystem.StatusPill
import com.example.modules.modelrouter.ChatMode
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.JetBrainsMono
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    isExpandedWidth: Boolean,
    onOpenSnippetInEditor: (String, String) -> Unit,
    onOpenProjectFile: (String?, String) -> Unit = { _, _ -> },
    onOpenAgentsTab: () -> Unit = {},
    onOpenWorkflowsTab: () -> Unit = {},
    onOpenProjectsTab: () -> Unit = {},
    onOpenProviders: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)

    var messageInput by remember { mutableStateOf("") }
    var showModeMenu by remember { mutableStateOf(false) }
    var showModelPickerDialog by remember { mutableStateOf(false) }
    var showQueueDialog by remember { mutableStateOf(false) }
    var showProjectMenu by remember { mutableStateOf(false) }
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

    // SAF Research/Spec Upload directly into Project Workspace
    val researchPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.uploadResearchFileToWorkspace(context.contentResolver, it) }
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

                    // Searchable API Model Selector
                    TextButton(
                        onClick = { showModelPickerDialog = true },
                        modifier = Modifier.testTag("chat_model_button")
                    ) {
                        Text(
                            text = selectedModelName.take(14),
                            style = MaterialTheme.typography.labelMedium,
                            color = CyanAccent,
                            maxLines = 1
                        )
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

            // Enterprise Live Execution Inspector Console
            val tel = state.executionTelemetry
            val showLiveConsole = tel.isRunning || tel.isPaused || state.agentProgress.isRunning
            AnimatedVisibility(visible = showLiveConsole) {
                Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                    LiveAIStudioConsoleCard(
                        stageLabel = if (tel.phase != "IDLE") tel.phase else state.agentProgress.stageLabel,
                        activeModelName = tel.activeModelName.ifBlank { state.agentProgress.activeModelName }.ifBlank { selectedModelName },
                        currentIteration = if (tel.currentCycle > 0) tel.currentCycle else state.agentProgress.currentIteration,
                        maxIterations = if (tel.maxCycles > 0) tel.maxCycles else state.agentProgress.maxIterations,
                        endlessMode = tel.endlessMode || state.agentProgress.endlessMode,
                        waveNumber = if (tel.waveNumber > 0) tel.waveNumber else state.agentProgress.waveNumber,
                        startedAtMs = if (tel.startedAtMs > 0L) tel.startedAtMs else state.agentProgress.startedAtMs,
                        tokensUsed = if (tel.tokensUsed > 0) tel.tokensUsed else state.agentProgress.tokensUsed,
                        touchedFilesCount = if (tel.touchedFilesCount > 0) tel.touchedFilesCount else state.agentProgress.touchedFilesCount,
                        thoughtPreview = tel.currentThoughtPreview.ifBlank { state.agentProgress.currentThoughtPreview }.ifBlank { state.streamingBuffer },
                        recentFiles = tel.recentFiles.ifEmpty { state.agentProgress.recentFileEvents },
                        onOpenFile = { path -> onOpenProjectFile(state.activeProjectId, path) },
                        onStop = viewModel::stopGeneration,
                        activeAgentName = tel.activeAgentName,
                        activeToolName = tel.activeToolName,
                        currentActivity = tel.currentActivity,
                        nextRecommendedAction = tel.nextRecommendedAction,
                        lastError = tel.lastError,
                        completedTasksCount = tel.completedTasksCount,
                        remainingTasksCount = tel.remainingTasksCount,
                        failedTasksCount = tel.failedTasksCount,
                        totalTasksCount = tel.totalTasksCount,
                        isPaused = tel.isPaused && !tel.isRunning,
                        onPause = viewModel::pauseAllAgents,
                        onResume = viewModel::resumeUnfinishedTasks,
                        tasks = tel.tasks,
                        timeline = tel.timeline
                    )
                }
            }

            // Tool Activity / Routing pill strip
            AnimatedVisibility(visible = !state.agentProgress.isRunning && (state.toolActivityLabel != null || state.lastRoutingDecision != null)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 5.dp),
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
            }

            // Owner Approval Gate Banner for risky agent operations
            state.pendingApproval?.let { approval ->
                Surface(
                    color = AmberWarn.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, AmberWarn),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Outlined.Security, contentDescription = null, tint = AmberWarn, modifier = Modifier.size(18.dp))
                            Text("Owner Approval Required: ${approval.toolName}", style = MaterialTheme.typography.titleSmall, color = AmberWarn)
                        }
                        Text("${approval.reason}\nTarget: ${approval.argsSummary}", style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { viewModel.approvePendingTool(true) },
                                colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary),
                                modifier = Modifier.testTag("chat_approve_tool_button")
                            ) { Text("Approve") }
                            TextButton(
                                onClick = { viewModel.approvePendingTool(false) },
                                modifier = Modifier.testTag("chat_deny_tool_button")
                            ) { Text("Deny", color = CoralError) }
                        }
                    }
                }
            }

            // Transient Control Banner
            state.statusBanner?.let { banner ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(CyanAccent.copy(alpha = 0.1f))
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(banner, style = MaterialTheme.typography.labelSmall, color = CyanAccent, modifier = Modifier.weight(1f))
                    IconButton(onClick = viewModel::clearBanner, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Outlined.Close, contentDescription = "Dismiss banner", modifier = Modifier.size(14.dp))
                    }
                }
            }

            // Message Thread
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (state.messages.isEmpty() && !state.isStreaming) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        EmptyWorkstationState(
                            icon = Icons.Outlined.Forum,
                            title = "Autonomous AI Coding Chat",
                            message = if (state.providers.none { it.isEnabled }) {
                                "Configure an AI provider key (OpenAI, Anthropic, Gemini, NVIDIA, OpenRouter, or Custom) to start multi-step autonomous coding."
                            } else {
                                "Tell AI Chat everything in one prompt: it creates projects, writes multi-file code, builds agents/tasks/workflows, runs diagnostics, and packages app builds across multiple turns."
                            },
                            actionLabel = if (state.providers.none { it.isEnabled }) "Configure AI Provider" else null,
                            onAction = if (state.providers.none { it.isEnabled }) onOpenProviders else null
                        )
                        if (state.providers.any { it.isEnabled }) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                listOf(
                                    "Build Kotlin App + Agent + Workflow" to "Create a Kotlin Android app workspace, create a specialist developer agent and build task, create an automated build & review workflow, write clean code files, run diagnostics, commit to Git, and verify the build bundle.",
                                    "Create Multi-Agent Team & Workflow" to "Create 2 custom coding & QA agents, assign tasks to both, build a sequential verification workflow, run it, and report results.",
                                    "Audit & Rebuild Active Workspace" to "Inspect all files in the active project, fix any syntax or logic bugs with patch_file/write_file, run diagnostics, commit changes, and verify the app build bundle."
                                ).forEach { (chipLabel, starterPrompt) ->
                                    AssistChip(
                                        onClick = { messageInput = starterPrompt },
                                        label = { Text(chipLabel, style = MaterialTheme.typography.labelSmall) },
                                        leadingIcon = { Icon(Icons.Outlined.SmartToy, contentDescription = null, modifier = Modifier.size(14.dp), tint = EmeraldPrimary) }
                                    )
                                }
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(state.messages, key = { it.id }) { msg ->
                            if (msg.role == "TOOL") {
                                ToolStepExecutionCard(
                                    message = msg,
                                    onOpenFile = onOpenProjectFile,
                                    onOpenAgents = onOpenAgentsTab,
                                    onOpenWorkflows = onOpenWorkflowsTab,
                                    onOpenProjects = onOpenProjectsTab
                                )
                            } else {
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

            // Pending Attachments & Research Specs strip
            if (state.pendingAttachments.isNotEmpty() || state.pendingResearchPaths.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    state.pendingResearchPaths.forEach { resPath ->
                        StatusPill("Spec: ${resPath.substringAfterLast('/')}", EmeraldPrimary, showDot = false)
                    }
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = state.agentModeEnabled,
                            onClick = viewModel::toggleAgentMode,
                            label = { Text(if (state.agentModeEnabled) "Agent Loop ON" else "Agent Loop OFF", style = MaterialTheme.typography.labelSmall) },
                            leadingIcon = { Icon(Icons.Outlined.SmartToy, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.testTag("chat_agent_mode_toggle")
                        )
                        if (state.agentModeEnabled) {
                            FilterChip(
                                selected = state.endlessMode,
                                onClick = viewModel::toggleEndlessMode,
                                label = { Text(if (state.endlessMode) "∞ Endless" else "Finite", style = MaterialTheme.typography.labelSmall) },
                                leadingIcon = { Icon(Icons.Outlined.AllInclusive, contentDescription = null, modifier = Modifier.size(15.dp)) },
                                modifier = Modifier.testTag("chat_endless_toggle")
                            )
                            if (!state.endlessMode) {
                                AssistChip(
                                    onClick = viewModel::cycleMaxAgentSteps,
                                    label = { Text("${state.maxAgentSteps} steps", style = MaterialTheme.typography.labelSmall) },
                                    modifier = Modifier.testTag("chat_agent_steps_button")
                                )
                            }
                        }
                        AssistChip(
                            onClick = { researchPicker.launch(arrayOf("text/*", "application/pdf", "application/json", "*/*")) },
                            label = { Text("Research", style = MaterialTheme.typography.labelSmall) },
                            leadingIcon = { Icon(Icons.Outlined.Description, contentDescription = null, modifier = Modifier.size(14.dp), tint = CyanAccent) },
                            modifier = Modifier.testTag("chat_upload_research_button")
                        )
                        val activeQueueCount = state.queuedPrompts.count { it.status in listOf("QUEUED", "RUNNING", "PAUSED") }
                        AssistChip(
                            onClick = { showQueueDialog = true },
                            label = { Text("24/7 Queue ($activeQueueCount)", style = MaterialTheme.typography.labelSmall) },
                            leadingIcon = { Icon(Icons.Outlined.QueuePlayNext, contentDescription = null, modifier = Modifier.size(14.dp), tint = EmeraldPrimary) },
                            modifier = Modifier.testTag("chat_queue_button")
                        )
                        Box {
                            val activeProj = state.projects.firstOrNull { it.id == state.activeProjectId }
                            AssistChip(
                                onClick = { showProjectMenu = true },
                                label = {
                                    Text(
                                        activeProj?.name ?: "Auto Project",
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1
                                    )
                                },
                                leadingIcon = { Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(14.dp)) },
                                modifier = Modifier.testTag("chat_project_selector")
                            )
                            DropdownMenu(expanded = showProjectMenu, onDismissRequest = { showProjectMenu = false }) {
                                state.projects.forEach { proj ->
                                    DropdownMenuItem(
                                        text = { Text("${proj.name} (${proj.primaryLanguage})") },
                                        onClick = {
                                            viewModel.selectActiveProject(proj.id)
                                            showProjectMenu = false
                                        }
                                    )
                                }
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("Manage Projects...") },
                                    onClick = {
                                        showProjectMenu = false
                                        onOpenProjectsTab()
                                    }
                                )
                            }
                        }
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
                        if (state.runningTasksCount > 0) {
                            AssistChip(
                                onClick = viewModel::pauseAllAgents,
                                label = { Text("Pause (${state.runningTasksCount})", style = MaterialTheme.typography.labelSmall) },
                                leadingIcon = { Icon(Icons.Outlined.Pause, contentDescription = null, modifier = Modifier.size(14.dp)) },
                                modifier = Modifier.testTag("chat_pause_agents_button")
                            )
                        }
                        if (state.unfinishedTasksCount > 0 && !state.isStreaming) {
                            AssistChip(
                                onClick = viewModel::continueLastInterruptedTask,
                                label = { Text("Resume (${state.unfinishedTasksCount})", style = MaterialTheme.typography.labelSmall) },
                                leadingIcon = { Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(14.dp), tint = EmeraldPrimary) },
                                modifier = Modifier.testTag("chat_resume_tasks_button")
                            )
                        }
                        if (state.cloudWorkspaces.isNotEmpty() && state.activeProjectId != null) {
                            AssistChip(
                                onClick = viewModel::syncActiveProjectToCloud,
                                label = { Text("Cloud Sync", style = MaterialTheme.typography.labelSmall) },
                                leadingIcon = { Icon(Icons.Outlined.CloudUpload, contentDescription = null, modifier = Modifier.size(14.dp), tint = CyanAccent) },
                                modifier = Modifier.testTag("chat_cloud_sync_button")
                            )
                        }
                        state.activeProjectMemory?.let { mem ->
                            StatusPill("${mem.lastBuildStatus} · ${mem.completionPct}%", EmeraldPrimary)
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
                            placeholder = {
                                Text(
                                    if (state.agentModeEnabled) "Tell AI what to code, create agents/tasks/workflows, and verify..."
                                    else "Ask DevOS or inspect code..."
                                )
                            },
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

    // Searchable Live Provider API Model Picker Dialog
    if (showModelPickerDialog) {
        val activeConv = state.activeConversation
        var searchModelQuery by remember { mutableStateOf("") }
        val providersById = remember(state.providers) { state.providers.associateBy { it.id } }
        val filteredModels = remember(state.models, searchModelQuery, providersById) {
            state.models.filter { m ->
                val pName = providersById[m.providerId]?.name.orEmpty()
                searchModelQuery.isBlank() ||
                    m.displayName.contains(searchModelQuery, ignoreCase = true) ||
                    m.modelIdentifier.contains(searchModelQuery, ignoreCase = true) ||
                    m.tier.contains(searchModelQuery, ignoreCase = true) ||
                    pName.contains(searchModelQuery, ignoreCase = true)
            }
        }
        AlertDialog(
            onDismissRequest = { showModelPickerDialog = false },
            modifier = Modifier.testTag("chat_model_picker_dialog"),
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Select Model (${state.models.size})", style = MaterialTheme.typography.titleMedium)
                    TextButton(
                        onClick = viewModel::syncAllEnabledProviderModels,
                        enabled = state.isSyncingModels == null,
                        modifier = Modifier.testTag("chat_sync_models_button")
                    ) {
                        Icon(Icons.Outlined.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (state.isSyncingModels != null) "Syncing..." else "Fetch API")
                    }
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = searchModelQuery,
                        onValueChange = { searchModelQuery = it },
                        placeholder = { Text("Search provider models...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("chat_model_search_input")
                    )
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        item("auto_router") {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = if (activeConv?.selectedModelId == null) EmeraldPrimary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, if (activeConv?.selectedModelId == null) EmeraldPrimary else MaterialTheme.colorScheme.outline),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        activeConv?.let { viewModel.setConversationModel(it, null, null) }
                                        showModelPickerDialog = false
                                    }
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text("Auto Router (Smart Failover)", style = MaterialTheme.typography.titleSmall, color = EmeraldPrimary)
                                    Text("Routes automatically by task complexity & provider health", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        items(filteredModels, key = { it.id }) { model ->
                            val prov = providersById[model.providerId]
                            val selected = activeConv?.selectedModelId == model.id
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = if (selected) CyanAccent.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, if (selected) CyanAccent else MaterialTheme.colorScheme.outline),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        activeConv?.let { viewModel.setConversationModel(it, model.providerId, model.id) }
                                        showModelPickerDialog = false
                                    }
                                    .testTag("model_option_${model.modelIdentifier}")
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text(model.displayName, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        StatusPill(model.tier, CyanAccent, showDot = false)
                                    }
                                    Text(
                                        text = "${prov?.name ?: "Provider"} · ${model.contextWindow / 1000}k ctx" +
                                            (if (model.supportsTools) " · Tools" else "") +
                                            (if (model.supportsVision) " · Vision" else ""),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showModelPickerDialog = false
                    onOpenProviders()
                }) { Text("Providers & Keys") }
            },
            dismissButton = {
                TextButton(onClick = { showModelPickerDialog = false }) { Text("Close") }
            }
        )
    }

    // 24/7 Autonomous Prompt Queue & Research Specs Dialog
    if (showQueueDialog) {
        var queueTitle by remember { mutableStateOf("") }
        var queuePromptDraft by remember(messageInput) { mutableStateOf(messageInput) }
        AlertDialog(
            onDismissRequest = { showQueueDialog = false },
            modifier = Modifier.testTag("chat_queue_dialog"),
            title = { Text("24/7 Background Coding Queue (${state.queuedPrompts.size})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Queued prompts + attached research specs execute continuously via Foreground Service & WorkManager down to 1% battery and auto-resume after device reboot.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = queueTitle,
                        onValueChange = { queueTitle = it },
                        label = { Text("Task Title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("queue_title_input")
                    )
                    OutlinedTextField(
                        value = queuePromptDraft,
                        onValueChange = { queuePromptDraft = it },
                        label = { Text("Autonomous Coding Prompt") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth().testTag("queue_prompt_input")
                    )
                    Button(
                        onClick = {
                            viewModel.enqueueResearchPrompt(
                                title = queueTitle,
                                promptText = queuePromptDraft,
                                endless = state.endlessMode,
                                runNow = true
                            )
                            queueTitle = ""
                            queuePromptDraft = ""
                            messageInput = ""
                        },
                        enabled = queuePromptDraft.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().testTag("chat_enqueue_prompt_button")
                    ) {
                        Text("Enqueue & Start 24/7 (∞ = ${state.endlessMode})")
                    }
                    HorizontalDivider()
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(state.queuedPrompts, key = { it.id }) { q ->
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                            ) {
                                Column(modifier = Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text(q.title, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        StatusPill(q.status, if (q.status == "COMPLETED") EmeraldPrimary else if (q.status == "FAILED") CoralError else CyanAccent, showDot = q.status == "RUNNING")
                                    }
                                    if (q.lastStepSummary.isNotBlank()) {
                                        Text("Step ${q.currentIteration}: ${q.lastStepSummary}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                                    }
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        TextButton(onClick = { viewModel.deleteQueuedPrompt(q.id) }) {
                                            Text("Remove", color = CoralError, style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.runQueueNow()
                        showQueueDialog = false
                    },
                    modifier = Modifier.testTag("chat_run_queue_button")
                ) { Text("Run Pending Now") }
            },
            dismissButton = {
                TextButton(onClick = { showQueueDialog = false }) { Text("Close") }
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

private val toolTraceJson = Json { ignoreUnknownKeys = true; isLenient = true }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolStepExecutionCard(
    message: MessageEntity,
    onOpenFile: (String?, String) -> Unit,
    onOpenAgents: () -> Unit,
    onOpenWorkflows: () -> Unit,
    onOpenProjects: () -> Unit
) {
    val traces = remember(message.toolCallsJson) {
        runCatching {
            toolTraceJson.decodeFromString<List<AgentToolTrace>>(message.toolCallsJson)
        }.getOrDefault(emptyList())
    }
    var expanded by remember(message.id) { mutableStateOf(true) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .border(1.dp, EmeraldPrimary.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
            .padding(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusPill(
                    label = message.modelLabel ?: "AGENT STEP",
                    color = EmeraldPrimary
                )
                Text(
                    text = "${traces.size.coerceAtLeast(1)} tool action(s)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = if (expanded) "Collapse step log" else "Expand step log",
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (traces.isEmpty()) {
                    Text(
                        text = message.content,
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMono),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                } else {
                    traces.forEach { trace ->
                        val ok = trace.status == "SUCCESS"
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .background(MaterialTheme.colorScheme.surface)
                                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp))
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    StatusPill(
                                        label = trace.toolName,
                                        color = if (ok) CyanAccent else CoralError
                                    )
                                    if (trace.argsSummary.isNotBlank()) {
                                        Text(
                                            text = trace.argsSummary,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMono),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Text(
                                    text = "${trace.durationMs}ms",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Text(
                                text = trace.outputSummary.take(420),
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontFamily = JetBrainsMono,
                                    fontWeight = FontWeight.Normal,
                                    lineHeight = 16.sp
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 6,
                                overflow = TextOverflow.Ellipsis
                            )

                            if (trace.filePath != null || trace.agentId != null || trace.workflowId != null || trace.bundlePath != null || trace.projectId != null) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    if (!trace.filePath.isNullOrBlank() && trace.toolName in listOf("write_file", "batch_write_files", "patch_file", "read_file", "read_files_batch")) {
                                        AssistChip(
                                            onClick = { onOpenFile(trace.projectId, trace.filePath) },
                                            label = { Text("Open ${trace.filePath}", style = MaterialTheme.typography.labelSmall) },
                                            leadingIcon = { Icon(Icons.Outlined.Code, contentDescription = null, modifier = Modifier.size(14.dp)) }
                                        )
                                    }
                                    if (trace.agentId != null || trace.taskId != null) {
                                        AssistChip(
                                            onClick = onOpenAgents,
                                            label = { Text("View Agents & Tasks", style = MaterialTheme.typography.labelSmall) },
                                            leadingIcon = { Icon(Icons.Outlined.SmartToy, contentDescription = null, modifier = Modifier.size(14.dp)) }
                                        )
                                    }
                                    if (trace.workflowId != null) {
                                        AssistChip(
                                            onClick = onOpenWorkflows,
                                            label = { Text("Open Workflow", style = MaterialTheme.typography.labelSmall) },
                                            leadingIcon = { Icon(Icons.Outlined.AccountTree, contentDescription = null, modifier = Modifier.size(14.dp)) }
                                        )
                                    }
                                    if (trace.bundlePath != null || trace.toolName == "create_project") {
                                        AssistChip(
                                            onClick = onOpenProjects,
                                            label = {
                                                Text(
                                                    if (trace.bundlePath != null) "Build Bundle Ready" else "Open Project",
                                                    style = MaterialTheme.typography.labelSmall
                                                )
                                            },
                                            leadingIcon = { Icon(Icons.Outlined.Build, contentDescription = null, modifier = Modifier.size(14.dp)) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

