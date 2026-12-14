package com.example.modules.workspace

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.modules.codeeditor.CodeEditorEngine
import com.example.modules.core.WorkstationViewModel
import com.example.modules.designsystem.CompactHeaderBar
import com.example.modules.designsystem.DangerConfirmationDialog
import com.example.modules.designsystem.HairlinePanel
import com.example.modules.designsystem.MonoCodeBlock
import com.example.modules.designsystem.SectionLabel
import com.example.modules.designsystem.StatusPill
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.JetBrainsMono

@Composable
fun DevToolsScreen(
    viewModel: WorkstationViewModel,
    initialTab: Int = 0
) {
    var selectedTab by remember(initialTab) { mutableIntStateOf(initialTab) }

    Column(modifier = Modifier.fillMaxSize()) {
        CompactHeaderBar(
            title = "Developer Tools",
            subtitle = "Editor · Terminal · Git · Skills · Plugins/MCP · Cloud"
        )
        ScrollableTabRow(selectedTabIndex = selectedTab, edgePadding = 8.dp) {
            Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Code Editor") })
            Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Terminal") })
            Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("Git & GitHub") })
            Tab(selected = selectedTab == 3, onClick = { selectedTab = 3 }, text = { Text("Skills") })
            Tab(selected = selectedTab == 4, onClick = { selectedTab = 4 }, text = { Text("Plugins & MCP") })
            Tab(selected = selectedTab == 5, onClick = { selectedTab = 5 }, text = { Text("Cloud Workspace") }, modifier = Modifier.testTag("devtools_tab_cloud"))
        }

        when (selectedTab) {
            0 -> CodeEditorPane(viewModel)
            1 -> TerminalPane(viewModel)
            2 -> GitAndGitHubPane(viewModel)
            3 -> SkillsMarketplacePane(viewModel)
            4 -> PluginsAndMcpPane(viewModel)
            5 -> CloudWorkspacePane(viewModel)
        }
    }
}

@Composable
private fun CodeEditorPane(viewModel: WorkstationViewModel) {
    val tabs by viewModel.editorTabs.collectAsStateWithLifecycle()
    val activeIdx by viewModel.activeTabIdx.collectAsStateWithLifecycle()
    val diagnostics by viewModel.editorDiagnostics.collectAsStateWithLifecycle()
    var showDiff by remember { mutableStateOf(false) }
    var searchText by remember { mutableStateOf("") }
    var replaceText by remember { mutableStateOf("") }
    var showFindBar by remember { mutableStateOf(false) }

    val activeTab = tabs.getOrNull(activeIdx)

    Column(modifier = Modifier.fillMaxSize()) {
        if (tabs.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("No open file tabs", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Open any project file from Projects, or tap below to open a scratchpad.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { viewModel.openSnippetInEditor("// DevOS Scratchpad\nfun main() {\n    println(\"Ready\")\n}\n", "Kotlin") }) {
                        Text("Open Kotlin Scratchpad")
                    }
                }
            }
            return
        }

        // File Tabs Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            tabs.forEachIndexed { idx, tab ->
                FilterChip(
                    selected = idx == activeIdx,
                    onClick = { viewModel.selectEditorTab(idx) },
                    label = { Text(tab.relativePath.substringAfterLast('/'), style = MaterialTheme.typography.labelSmall) },
                    trailingIcon = {
                        IconButton(onClick = { viewModel.closeEditorTab(idx) }, modifier = Modifier.size(16.dp)) {
                            Icon(Icons.Outlined.Close, contentDescription = "Close tab", modifier = Modifier.size(14.dp))
                        }
                    }
                )
            }
        }

        // Editor Toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = viewModel::undoEditor) { Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = "Undo") }
            IconButton(onClick = viewModel::redoEditor) { Icon(Icons.AutoMirrored.Outlined.Redo, contentDescription = "Redo") }
            IconButton(onClick = viewModel::toggleEditorReadOnly) {
                Icon(
                    if (activeTab?.isReadOnly == true) Icons.Outlined.Lock else Icons.Outlined.LockOpen,
                    contentDescription = "Toggle read-only"
                )
            }
            TextButton(onClick = viewModel::formatActiveTab) { Text("Format") }
            TextButton(onClick = { showFindBar = !showFindBar }) { Text("Find") }
            TextButton(onClick = { showDiff = !showDiff }) { Text(if (showDiff) "Edit" else "Diff") }
            IconButton(onClick = viewModel::saveActiveTab, modifier = Modifier.testTag("editor_save_button")) {
                Icon(Icons.Outlined.Save, contentDescription = "Save file", tint = EmeraldPrimary)
            }
        }

        if (showFindBar && activeTab != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(value = searchText, onValueChange = { searchText = it }, label = { Text("Find") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(value = replaceText, onValueChange = { replaceText = it }, label = { Text("Replace") }, modifier = Modifier.weight(1f), singleLine = true)
                Button(onClick = {
                    if (searchText.isNotEmpty()) {
                        viewModel.updateActiveTabContent(activeTab.content.replace(searchText, replaceText))
                    }
                }) { Text("All") }
            }
        }

        activeTab?.let { tab ->
            if (showDiff) {
                val diff = remember(tab.originalContent, tab.content) {
                    CodeEditorEngine.computeUnifiedDiff(tab.originalContent, tab.content, tab.relativePath)
                }
                Box(modifier = Modifier.weight(1f).padding(10.dp).verticalScroll(rememberScrollState())) {
                    MonoCodeBlock(code = diff, language = "diff")
                }
            } else {
                val lineCount = tab.content.lines().size
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.background)
                        .verticalScroll(rememberScrollState())
                        .padding(8.dp)
                ) {
                    // Line Numbers Gutter
                    Column(modifier = Modifier.padding(end = 10.dp)) {
                        for (i in 1..lineCount) {
                            Text(
                                text = i.toString().padStart(3),
                                style = TextStyle(fontFamily = JetBrainsMono, fontSize = 12.sp, lineHeight = 18.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    // Code TextArea
                    BasicTextField(
                        value = tab.content,
                        onValueChange = viewModel::updateActiveTabContent,
                        readOnly = tab.isReadOnly,
                        textStyle = TextStyle(
                            fontFamily = JetBrainsMono,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = MaterialTheme.colorScheme.onBackground
                        ),
                        cursorBrush = SolidColor(EmeraldPrimary),
                        modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()).testTag("code_editor_input")
                    )
                }
            }
        }

        // Diagnostics Strip
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatusPill(
                label = if (diagnostics.isEmpty()) "0 Diagnostics" else "${diagnostics.size} Issue(s)",
                color = if (diagnostics.isEmpty()) EmeraldPrimary else AmberWarn
            )
            diagnostics.firstOrNull()?.let { d ->
                Text("L${d.line}: ${d.message}", style = MaterialTheme.typography.labelSmall, color = AmberWarn)
            }
        }
    }
}

@Composable
private fun TerminalPane(viewModel: WorkstationViewModel) {
    val output by viewModel.terminalOutput.collectAsStateWithLifecycle()
    val session by viewModel.terminalSession.collectAsStateWithLifecycle()
    val pendingDanger by viewModel.pendingDangerousCommand.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    var commandInput by remember { mutableStateOf("") }
    val termuxInstalled = remember { viewModel.container.termuxBridge.isTermuxInstalled() }

    Column(modifier = Modifier.fillMaxSize().padding(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = session == "LOCAL",
                    onClick = { viewModel.setTerminalSession("LOCAL") },
                    label = { Text("Local Shell") }
                )
                FilterChip(
                    selected = session == "TERMUX",
                    onClick = { viewModel.setTerminalSession("TERMUX") },
                    label = { Text(if (termuxInstalled) "Termux Bridge" else "Termux (Not Found)") }
                )
            }
            Row {
                IconButton(onClick = { clipboard.setText(AnnotatedString(output)) }) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy terminal output")
                }
                IconButton(onClick = viewModel::clearTerminal) {
                    Icon(Icons.Outlined.DeleteSweep, contentDescription = "Clear terminal")
                }
            }
        }

        if (session == "TERMUX") {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                viewModel.container.termuxBridge.scriptTemplates.forEach { (label, cmd) ->
                    OutlinedButton(onClick = { commandInput = cmd }) {
                        Text(label, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
                .verticalScroll(rememberScrollState())
                .padding(10.dp)
        ) {
            Text(
                text = output,
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMono),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("terminal_output_text")
            )
        }

        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = commandInput,
                onValueChange = { commandInput = it },
                placeholder = { Text(if (session == "TERMUX") "Termux command (e.g. python3 --version)..." else "Workspace shell (help, ls, git status)...") },
                singleLine = true,
                modifier = Modifier.weight(1f).testTag("terminal_command_input")
            )
            Button(
                onClick = {
                    val cmd = commandInput
                    commandInput = ""
                    viewModel.submitTerminalCommand(cmd)
                },
                modifier = Modifier.testTag("terminal_run_button")
            ) {
                Icon(Icons.Outlined.PlayArrow, contentDescription = "Run command")
            }
        }
    }

    pendingDanger?.let { (cmd, scan) ->
        DangerConfirmationDialog(
            title = "Sensitive Command Confirmation",
            message = "Command '$cmd' triggered safety review:\n${scan.findings.joinToString("\n") { "- ${it.category}: ${it.lineSnippet}" }}",
            confirmLabel = "Execute Anyway",
            onConfirm = { viewModel.submitTerminalCommand(cmd, bypassConfirmation = true) },
            onDismiss = viewModel::dismissDangerousCommand
        )
    }
}

@Composable
private fun GitAndGitHubPane(viewModel: WorkstationViewModel) {
    val gitStatus by viewModel.gitStatus.collectAsStateWithLifecycle()
    val gitDiff by viewModel.gitDiff.collectAsStateWithLifecycle()
    val gitLog by viewModel.gitLog.collectAsStateWithLifecycle()
    val ghRepo by viewModel.githubRepo.collectAsStateWithLifecycle()
    val ghFiles by viewModel.githubFiles.collectAsStateWithLifecycle()
    val ghIssues by viewModel.githubIssues.collectAsStateWithLifecycle()

    var commitMsg by remember { mutableStateOf("") }
    var branchInput by remember { mutableStateOf("") }
    var repoSlug by remember { mutableStateOf("JetBrains/kotlin") }
    var ghToken by remember { mutableStateOf("") }

    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            SectionLabel("Local Project Git Workspace")
            Spacer(Modifier.height(6.dp))
            HairlinePanel {
                Text("Branch: ${gitStatus?.branch ?: "No active project"}", style = MaterialTheme.typography.titleSmall, color = CyanAccent)
                Text(
                    "Modified: ${gitStatus?.modified?.size ?: 0} · Added: ${gitStatus?.added?.size ?: 0} · Deleted: ${gitStatus?.deleted?.size ?: 0}",
                    style = MaterialTheme.typography.labelSmall
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = commitMsg, onValueChange = { commitMsg = it }, label = { Text("Commit message") }, modifier = Modifier.weight(1f), singleLine = true)
                    Button(onClick = { viewModel.commitWorkspace(commitMsg); commitMsg = "" }) { Text("Commit") }
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = branchInput, onValueChange = { branchInput = it }, label = { Text("Branch name") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedButton(onClick = { if (branchInput.isNotBlank()) { viewModel.checkoutOrCreateBranch(branchInput); branchInput = "" } }) { Text("Checkout") }
                }
            }
        }
        if (gitDiff.isNotBlank()) {
            item {
                SectionLabel("Working Diff")
                MonoCodeBlock(code = gitDiff.take(3000), language = "diff")
            }
        }
        item {
            SectionLabel("Commit History (${gitLog.size})")
            gitLog.take(8).forEach { c ->
                HairlinePanel {
                    Text("${c.id} (${c.branch}) — ${c.message}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item {
            SectionLabel("GitHub Repository Inspector")
            Spacer(Modifier.height(6.dp))
            HairlinePanel {
                OutlinedTextField(value = repoSlug, onValueChange = { repoSlug = it }, label = { Text("owner/repo") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(value = ghToken, onValueChange = { ghToken = it }, label = { Text("Optional GitHub PAT") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Button(onClick = { viewModel.inspectGitHubRepo(repoSlug, ghToken) }) { Text("Fetch Repo, Tree & Issues") }
                ghRepo?.let { repo ->
                    Spacer(Modifier.height(8.dp))
                    Text("${repo.fullName} ★ ${repo.stars} · ${repo.language}", style = MaterialTheme.typography.titleSmall, color = EmeraldPrimary)
                    Text(repo.description, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (ghFiles.isNotEmpty()) {
            item {
                SectionLabel("GitHub Tree (${ghFiles.size})")
                HairlinePanel {
                    ghFiles.take(15).forEach { (path, type) ->
                        Text("[$type] $path", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        if (ghIssues.isNotEmpty()) {
            item {
                SectionLabel("Open/Recent Issues")
                ghIssues.take(8).forEach { issue ->
                    HairlinePanel {
                        Text("#${issue.number} [${issue.state}] ${issue.title}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun CloudWorkspacePane(viewModel: WorkstationViewModel) {
    val workspaces by viewModel.cloudWorkspaces.collectAsStateWithLifecycle()
    val cloudLogs by viewModel.cloudLogs.collectAsStateWithLifecycle()
    val cloudOutput by viewModel.cloudTerminalOutput.collectAsStateWithLifecycle()

    var showAddDialog by remember { mutableStateOf(false) }
    var remoteCmdInput by remember { mutableStateOf("") }
    val primary = workspaces.firstOrNull { it.isConnected } ?: workspaces.firstOrNull()

    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            SectionLabel(
                text = "Cloud Coding Environments (${workspaces.size})",
                trailing = {
                    Button(
                        onClick = { showAddDialog = true },
                        modifier = Modifier.testTag("devtools_cloud_add_button")
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text("Add Server")
                    }
                }
            )
        }

        if (workspaces.isEmpty()) {
            item {
                HairlinePanel {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Outlined.CloudQueue, contentDescription = null, tint = CyanAccent)
                        Column {
                            Text("No Cloud Coding Server Configured", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Connect an authenticated HTTPS DevOS/Docker runner or local bridge (127.0.0.1 / 10.0.2.2) to sync code, execute commands, install dependencies, run tests, and compile Gradle APKs remotely.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        items(workspaces, key = { it.id }) { ws ->
            HairlinePanel {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(ws.name, style = MaterialTheme.typography.titleSmall)
                        Text("${ws.serverUrl} · ${ws.containerImage}", style = MaterialTheme.typography.labelSmall, color = CyanAccent)
                        Text("Workspace: ${ws.workspaceId} · Key: ${ws.tokenPreview.ifBlank { "None" }}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    StatusPill(
                        if (ws.isConnected) "ONLINE (${ws.lastLatencyMs}ms)" else "OFFLINE",
                        if (ws.isConnected) EmeraldPrimary else AmberWarn
                    )
                }
                ws.lastError?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, style = MaterialTheme.typography.labelSmall, color = CoralError)
                }
                Spacer(Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { viewModel.testCloudConnection(ws) }) { Text("Test") }
                    OutlinedButton(onClick = { viewModel.syncActiveProjectToCloud(ws) }) {
                        Icon(Icons.Outlined.CloudUpload, contentDescription = null, modifier = Modifier.size(15.dp))
                        Text("Sync")
                    }
                    OutlinedButton(onClick = { viewModel.runCloudBuild(ws) }) {
                        Icon(Icons.Outlined.Build, contentDescription = null, modifier = Modifier.size(15.dp))
                        Text("Build")
                    }
                    OutlinedButton(onClick = { viewModel.runCloudTests(ws) }) {
                        Icon(Icons.Outlined.Science, contentDescription = null, modifier = Modifier.size(15.dp))
                        Text("Test")
                    }
                    OutlinedButton(onClick = { viewModel.fetchCloudLogs(ws) }) { Text("Logs") }
                    IconButton(onClick = { viewModel.deleteCloudWorkspace(ws.id) }) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete cloud server")
                    }
                }
            }
        }

        if (primary != null) {
            item {
                SectionLabel("Cloud Terminal (${primary.name})")
                Spacer(Modifier.height(6.dp))
                MonoCodeBlock(code = cloudOutput.takeLast(3500), language = "sh")
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = remoteCmdInput,
                        onValueChange = { remoteCmdInput = it },
                        label = { Text("Remote command (e.g. npm install, pytest, ./gradlew assembleDebug)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("cloud_terminal_input")
                    )
                    Button(
                        onClick = {
                            val cmd = remoteCmdInput
                            remoteCmdInput = ""
                            viewModel.runCloudCommand(primary, cmd)
                        },
                        enabled = remoteCmdInput.isNotBlank(),
                        modifier = Modifier.testTag("cloud_terminal_run_button")
                    ) {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = "Run remote command")
                    }
                }
            }
        }

        if (cloudLogs.isNotEmpty()) {
            item { SectionLabel("Recent Cloud Runs & Artifacts (${cloudLogs.size})") }
            items(cloudLogs.take(10), key = { it.id }) { log ->
                HairlinePanel {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${log.operation}: ${log.commandOrPath}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        StatusPill("${log.status} (${log.durationMs}ms)", if (log.status == "SUCCESS") EmeraldPrimary else CoralError)
                    }
                    Text(log.outputLog.take(300), style = MaterialTheme.typography.labelSmall)
                    log.artifactUrl?.let { url ->
                        Text("Artifact: $url", style = MaterialTheme.typography.labelSmall, color = CyanAccent)
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        var name by remember { mutableStateOf("Cloud Build Runner") }
        var url by remember { mutableStateOf("") }
        var token by remember { mutableStateOf("") }
        var wsId by remember { mutableStateOf("default") }
        var image by remember { mutableStateOf("ubuntu-dev:24.04") }
        var envJson by remember { mutableStateOf("{}") }

        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text("Configure Cloud Coding Server") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Server Name") }, singleLine = true)
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("Server URL (https://... or http://10.0.2.2:8080)") },
                        singleLine = true,
                        modifier = Modifier.testTag("cloud_url_input")
                    )
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it },
                        label = { Text("Bearer Auth Token (Keystore Encrypted)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                    OutlinedTextField(value = wsId, onValueChange = { wsId = it }, label = { Text("Workspace ID") }, singleLine = true)
                    OutlinedTextField(value = image, onValueChange = { image = it }, label = { Text("Container Image") }, singleLine = true)
                    OutlinedTextField(value = envJson, onValueChange = { envJson = it }, label = { Text("Encrypted Env Vars JSON") }, minLines = 2)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.saveCloudWorkspace(null, name, url, token, wsId, image, envJson)
                        showAddDialog = false
                    },
                    enabled = url.isNotBlank()
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showAddDialog = false }) { Text("Cancel") } }
        )
    }
}
