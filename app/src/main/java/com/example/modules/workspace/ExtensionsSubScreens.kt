package com.example.modules.workspace

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.modules.core.WorkstationViewModel
import com.example.modules.core.database.MCPServerEntity
import com.example.modules.core.database.PluginEntity
import com.example.modules.designsystem.HairlinePanel
import com.example.modules.designsystem.MonoCodeBlock
import com.example.modules.designsystem.SectionLabel
import com.example.modules.designsystem.StatusPill
import com.example.modules.security.SecurityRiskLevel
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.EmeraldPrimary

@Composable
fun SkillsMarketplacePane(viewModel: WorkstationViewModel) {
    val installedSkills by viewModel.skills.collectAsStateWithLifecycle()
    val searchResults by viewModel.skillSearchResults.collectAsStateWithLifecycle()
    val preview by viewModel.skillPreview.collectAsStateWithLifecycle()

    var query by remember { mutableStateOf("agent skill") }
    var directUrl by remember { mutableStateOf("") }
    var rawSkillPaste by remember { mutableStateOf("") }
    var showPasteDialog by remember { mutableStateOf(false) }

    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            SectionLabel("GitHub Skill Discovery & Import")
            Spacer(Modifier.height(6.dp))
            HairlinePanel {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Search GitHub Skills") }, modifier = Modifier.weight(1f), singleLine = true)
                    Button(onClick = { viewModel.searchGitHubSkills(query) }, modifier = Modifier.testTag("skills_search_button")) {
                        Text("Search")
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = directUrl,
                    onValueChange = { directUrl = it },
                    label = { Text("owner/repo or SKILL.md URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { if (directUrl.isNotBlank()) viewModel.inspectSkillFromUrl(directUrl, false) }) {
                        Text("Inspect SKILL.md")
                    }
                    OutlinedButton(onClick = { if (directUrl.isNotBlank()) viewModel.inspectSkillFromUrl(directUrl, true) }) {
                        Text("Inspect ZIP")
                    }
                    OutlinedButton(onClick = { showPasteDialog = true }) {
                        Text("Paste MD")
                    }
                }
            }
        }

        if (searchResults.isNotEmpty()) {
            item { SectionLabel("GitHub Results (${searchResults.size})") }
            items(searchResults, key = { it.id }) { candidate ->
                HairlinePanel {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(candidate.fullName, style = MaterialTheme.typography.titleSmall)
                            Text(candidate.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("★ ${candidate.stars} · ${candidate.license} · ${candidate.updatedAt}", style = MaterialTheme.typography.labelSmall)
                        }
                        OutlinedButton(onClick = { viewModel.inspectSkillFromUrl(candidate.rawSkillMdUrl, false) }) {
                            Text("Review")
                        }
                    }
                }
            }
        }

        item { SectionLabel("Installed Skills (${installedSkills.size})") }
        items(installedSkills, key = { it.id }) { skill ->
            HairlinePanel {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${skill.name} v${skill.version}", style = MaterialTheme.typography.titleSmall)
                        Text(skill.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("By ${skill.author} · ${skill.license} · Risk: ${skill.securityStatus}", style = MaterialTheme.typography.labelSmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { viewModel.toggleSkillFavorite(skill) }) {
                            Icon(
                                if (skill.isFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                                contentDescription = "Favorite skill",
                                tint = if (skill.isFavorite) AmberWarn else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = skill.isEnabled, onCheckedChange = { viewModel.toggleSkill(skill) })
                        IconButton(onClick = { viewModel.uninstallSkill(skill) }) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Uninstall skill")
                        }
                    }
                }
            }
        }
    }

    // Security Review Gate Dialog before Installation
    preview?.let { p ->
        val riskColor = when (p.securityReport.riskLevel) {
            SecurityRiskLevel.CRITICAL, SecurityRiskLevel.HIGH -> CoralError
            SecurityRiskLevel.MEDIUM -> AmberWarn
            SecurityRiskLevel.LOW -> EmeraldPrimary
        }
        AlertDialog(
            onDismissRequest = viewModel::dismissSkillPreview,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.Security, contentDescription = null, tint = riskColor)
                    Text("Skill Security Review")
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${p.parsed.name} v${p.parsed.version} (${p.parsed.license})", style = MaterialTheme.typography.titleSmall)
                    StatusPill("Risk: ${p.securityReport.riskLevel.name}", riskColor)
                    Text(p.securityReport.summary, style = MaterialTheme.typography.bodySmall)
                    p.securityReport.findings.forEach { f ->
                        Text("• [${f.severity}] ${f.category}: ${f.detail}", style = MaterialTheme.typography.labelSmall, color = riskColor)
                    }
                    if (p.scripts.isNotEmpty()) {
                        Text("Scripts (${p.scripts.size}): ${p.scripts.joinToString { it.first }} — Never executed automatically.", style = MaterialTheme.typography.labelSmall)
                    }
                }
            },
            confirmButton = {
                Button(onClick = { viewModel.confirmInstallSkill(p) }) {
                    Text("Approve & Install")
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissSkillPreview) { Text("Reject") }
            }
        )
    }

    if (showPasteDialog) {
        AlertDialog(
            onDismissRequest = { showPasteDialog = false },
            title = { Text("Import SKILL.md") },
            text = {
                OutlinedTextField(
                    value = rawSkillPaste,
                    onValueChange = { rawSkillPaste = it },
                    placeholder = { Text("---\nname: my-skill\ndescription: ...\n---\n# Instructions") },
                    minLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.inspectSkillFromMarkdown(rawSkillPaste)
                        showPasteDialog = false
                    },
                    enabled = rawSkillPaste.isNotBlank()
                ) { Text("Inspect") }
            },
            dismissButton = { TextButton(onClick = { showPasteDialog = false }) { Text("Cancel") } }
        )
    }
}

@Composable
fun PluginsAndMcpPane(viewModel: WorkstationViewModel) {
    val plugins by viewModel.plugins.collectAsStateWithLifecycle()
    val mcpServers by viewModel.mcpServers.collectAsStateWithLifecycle()
    val mcpOutput by viewModel.mcpToolOutput.collectAsStateWithLifecycle()

    var showInstallPlugin by remember { mutableStateOf(false) }
    var showAddMcp by remember { mutableStateOf(false) }
    var selectedPluginForPerms by remember { mutableStateOf<PluginEntity?>(null) }
    var invokingMcp by remember { mutableStateOf<MCPServerEntity?>(null) }

    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            SectionLabel(
                text = "MCP Servers (${mcpServers.size})",
                trailing = {
                    OutlinedButton(onClick = { showAddMcp = true }, modifier = Modifier.testTag("add_mcp_button")) {
                        Text("+ Add MCP Server")
                    }
                }
            )
        }
        items(mcpServers, key = { it.id }) { srv ->
            val tools = remember(srv.toolsJson) { viewModel.parseMcpTools(srv) }
            val statusCol = when (srv.connectionStatus) {
                "CONNECTED" -> EmeraldPrimary
                "CONNECTING" -> AmberWarn
                "ERROR" -> CoralError
                else -> CyanAccent
            }
            HairlinePanel {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(srv.name, style = MaterialTheme.typography.titleSmall)
                        Text("${srv.transport} · ${srv.endpointUrl}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    StatusPill(srv.connectionStatus, statusCol)
                }
                srv.lastError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = CoralError) }
                Text("Discovered tools: ${tools.size}", style = MaterialTheme.typography.labelSmall)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { viewModel.connectMcpServer(srv) }) { Text("Handshake") }
                    if (tools.isNotEmpty()) {
                        OutlinedButton(onClick = { invokingMcp = srv }) { Text("Call Tool") }
                    }
                    IconButton(onClick = { viewModel.deleteMcpServer(srv.id) }) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete MCP server")
                    }
                }
            }
        }

        mcpOutput?.let { out ->
            item {
                SectionLabel("Last MCP Tool Output")
                MonoCodeBlock(code = out, language = "json")
            }
        }

        item {
            SectionLabel(
                text = "Plugin Ecosystem (${plugins.size})",
                trailing = {
                    OutlinedButton(onClick = { showInstallPlugin = true }) { Text("+ Install Manifest") }
                }
            )
        }
        items(plugins, key = { it.id }) { plugin ->
            HairlinePanel {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${plugin.name} v${plugin.version}", style = MaterialTheme.typography.titleSmall)
                        Text(plugin.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        plugin.lastTestResult?.let { Text("Test: $it", style = MaterialTheme.typography.labelSmall, color = CyanAccent) }
                    }
                    Switch(checked = plugin.isEnabled, onCheckedChange = { viewModel.togglePlugin(plugin) })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { selectedPluginForPerms = plugin }) { Text("Permissions") }
                    TextButton(onClick = { viewModel.testPlugin(plugin) }) { Text("Test") }
                    TextButton(onClick = { viewModel.removePlugin(plugin.id) }) { Text("Remove", color = CoralError) }
                }
            }
        }
    }

    if (showAddMcp) {
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("http://127.0.0.1:3000/mcp") }
        var auth by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddMcp = false },
            title = { Text("Register MCP Server (JSON-RPC 2.0)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Server Name") })
                    OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("HTTP/SSE Endpoint URL") })
                    OutlinedTextField(value = auth, onValueChange = { auth = it }, label = { Text("Optional Bearer Auth Header") })
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.registerMcpServer(name, url, auth)
                        showAddMcp = false
                    },
                    enabled = name.isNotBlank() && url.isNotBlank()
                ) { Text("Register & Connect") }
            },
            dismissButton = { TextButton(onClick = { showAddMcp = false }) { Text("Cancel") } }
        )
    }

    if (showInstallPlugin) {
        var jsonDraft by remember {
            mutableStateOf(
                """
                {
                  "name": "Local Webhook Notifier",
                  "version": "1.0.0",
                  "author": "Owner",
                  "description": "Sends workflow events to an authorized HTTP endpoint.",
                  "sourceType": "LOCAL",
                  "endpoint": "",
                  "permissions": ["NETWORK", "WORKFLOW"]
                }
                """.trimIndent()
            )
        }
        AlertDialog(
            onDismissRequest = { showInstallPlugin = false },
            title = { Text("Install Plugin Manifest") },
            text = {
                OutlinedTextField(value = jsonDraft, onValueChange = { jsonDraft = it }, minLines = 6, modifier = Modifier.fillMaxWidth())
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.installPluginJson(jsonDraft)
                    showInstallPlugin = false
                }) { Text("Validate & Install") }
            },
            dismissButton = { TextButton(onClick = { showInstallPlugin = false }) { Text("Cancel") } }
        )
    }

    selectedPluginForPerms?.let { plugin ->
        val perms by viewModel.observePluginPermissions(plugin.id).collectAsStateWithLifecycle(initialValue = emptyList())
        AlertDialog(
            onDismissRequest = { selectedPluginForPerms = null },
            title = { Text("${plugin.name} Permissions") },
            text = {
                Column {
                    if (perms.isEmpty()) Text("No explicit permissions declared.")
                    perms.forEach { p ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = p.isGranted, onCheckedChange = { viewModel.togglePluginPermission(p) })
                            Text(p.permissionKey, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { selectedPluginForPerms = null }) { Text("Done") } }
        )
    }

    invokingMcp?.let { srv ->
        val tools = viewModel.parseMcpTools(srv)
        var toolName by remember { mutableStateOf(tools.firstOrNull()?.name.orEmpty()) }
        var argsJson by remember { mutableStateOf("{}") }
        AlertDialog(
            onDismissRequest = { invokingMcp = null },
            title = { Text("Invoke MCP Tool (${srv.name})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = toolName, onValueChange = { toolName = it }, label = { Text("Tool Name") })
                    OutlinedTextField(value = argsJson, onValueChange = { argsJson = it }, label = { Text("Arguments JSON") }, minLines = 3)
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.invokeMcpTool(srv, toolName, argsJson)
                    invokingMcp = null
                }) { Text("Execute") }
            },
            dismissButton = { TextButton(onClick = { invokingMcp = null }) { Text("Cancel") } }
        )
    }
}
