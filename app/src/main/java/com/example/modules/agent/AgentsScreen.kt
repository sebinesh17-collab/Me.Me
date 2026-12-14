package com.example.modules.agent

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.modules.core.WorkstationViewModel
import com.example.modules.core.database.AgentEntity
import com.example.modules.designsystem.CompactHeaderBar
import com.example.modules.designsystem.HairlinePanel
import com.example.modules.designsystem.StatusPill
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.EmeraldPrimary
import java.util.UUID

@Composable
fun AgentsScreen(viewModel: WorkstationViewModel) {
    val agents by viewModel.agents.collectAsStateWithLifecycle()
    val teams by viewModel.teams.collectAsStateWithLifecycle()
    val tasks by viewModel.tasks.collectAsStateWithLifecycle()
    val models by viewModel.models.collectAsStateWithLifecycle()

    var selectedTab by remember { mutableIntStateOf(0) }
    var runningAgentTarget by remember { mutableStateOf<AgentEntity?>(null) }
    var showCreateAgent by remember { mutableStateOf(false) }
    var showCreateTeam by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        CompactHeaderBar(
            title = "Autonomous Agents",
            subtitle = "${agents.size} agents · ${tasks.count { it.status == "RUNNING" }} active",
            actions = {
                TextButton(
                    onClick = { if (selectedTab == 1) showCreateTeam = true else showCreateAgent = true },
                    modifier = Modifier.testTag("agents_create_button")
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(if (selectedTab == 1) "New Team" else "New Agent")
                }
            }
        )

        TabRow(selectedTabIndex = selectedTab) {
            Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Agents (${agents.size})") })
            Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Teams (${teams.size})") })
            Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("Tasks (${tasks.size})") })
        }

        when (selectedTab) {
            0 -> LazyColumn(
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(agents, key = { it.id }) { agent ->
                    val statusColor = when (agent.status) {
                        "RUNNING" -> EmeraldPrimary
                        "AWAITING_APPROVAL", "PAUSED" -> AmberWarn
                        "ERROR" -> CoralError
                        else -> CyanAccent
                    }
                    val modelLabel = models.firstOrNull { it.id == agent.modelId }?.displayName ?: "Auto Router"
                    HairlinePanel {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(agent.name, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "${agent.role} · P${agent.priority} · $modelLabel · ${agent.approvalPolicy}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            StatusPill(label = agent.status, color = statusColor)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            agent.currentTaskSummary ?: agent.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(
                                onClick = { runningAgentTarget = agent },
                                modifier = Modifier.testTag("run_agent_${agent.id}")
                            ) {
                                Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text("Run Task")
                            }
                            if (!agent.isBuiltIn) {
                                IconButton(onClick = { viewModel.deleteCustomAgent(agent.id) }) {
                                    Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete custom agent")
                                }
                            }
                        }
                    }
                }
            }

            1 -> LazyColumn(
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(teams, key = { it.id }) { team ->
                    var goalInput by remember(team.id) { mutableStateOf("") }
                    HairlinePanel {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(team.name, style = MaterialTheme.typography.titleSmall)
                            StatusPill(team.status, if (team.status == "RUNNING") EmeraldPrimary else CyanAccent)
                        }
                        Text(team.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = goalInput,
                            onValueChange = { goalInput = it },
                            placeholder = { Text("Team goal (sequential low-RAM execution)...") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        Button(
                            onClick = {
                                if (goalInput.isNotBlank()) viewModel.runTeam(team, goalInput)
                            },
                            enabled = goalInput.isNotBlank()
                        ) {
                            Text("Execute Team Pipeline")
                        }
                    }
                }
            }

            2 -> LazyColumn(
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(tasks, key = { it.id }) { task ->
                    val col = when (task.status) {
                        "COMPLETED" -> EmeraldPrimary
                        "RUNNING" -> CyanAccent
                        "AWAITING_APPROVAL", "PAUSED" -> AmberWarn
                        "FAILED", "CANCELLED" -> CoralError
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    HairlinePanel {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(task.title, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Step ${task.currentStep}/${task.totalSteps} · ${task.checkpointSummary}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            StatusPill(task.status, col)
                        }
                        if (task.output.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                task.output.take(400),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 5,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        task.error?.let {
                            Spacer(Modifier.height(4.dp))
                            Text(it, style = MaterialTheme.typography.bodySmall, color = CoralError)
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (task.status == "AWAITING_APPROVAL") {
                                Button(onClick = { viewModel.approveTask(task.id) }) {
                                    Icon(Icons.Outlined.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text("Approve & Run")
                                }
                            }
                            if (task.status == "FAILED") {
                                OutlinedButton(
                                    onClick = { viewModel.retryAgentTask(task.id) },
                                    modifier = Modifier.testTag("retry_task_${task.id}")
                                ) {
                                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text("Retry")
                                }
                            }
                            if (task.status == "RUNNING") {
                                IconButton(onClick = { viewModel.pauseTask(task.id) }) {
                                    Icon(Icons.Outlined.Pause, contentDescription = "Pause task")
                                }
                            }
                            if (task.status in listOf("RUNNING", "PAUSED", "QUEUED", "AWAITING_APPROVAL")) {
                                IconButton(onClick = { viewModel.cancelTask(task.id) }) {
                                    Icon(Icons.Outlined.Stop, contentDescription = "Cancel task", tint = CoralError)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Run Agent Task Dialog
    runningAgentTarget?.let { agent ->
        var taskTitle by remember { mutableStateOf("Task for ${agent.name}") }
        var taskInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { runningAgentTarget = null },
            title = { Text("Run ${agent.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = taskTitle, onValueChange = { taskTitle = it }, label = { Text("Task Title") })
                    OutlinedTextField(
                        value = taskInput,
                        onValueChange = { taskInput = it },
                        label = { Text("Instructions / Prompt") },
                        minLines = 3
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.runAgentTask(agent, taskTitle, taskInput)
                        runningAgentTarget = null
                    },
                    enabled = taskInput.isNotBlank()
                ) { Text("Dispatch") }
            },
            dismissButton = {
                TextButton(onClick = { runningAgentTarget = null }) { Text("Cancel") }
            }
        )
    }

    // Custom Agent Builder Dialog
    if (showCreateAgent) {
        var name by remember { mutableStateOf("") }
        var role by remember { mutableStateOf("Specialist") }
        var desc by remember { mutableStateOf("") }
        var instructions by remember { mutableStateOf("") }
        var policy by remember { mutableStateOf("REQUIRE_FOR_WRITE") }
        var showPolicyMenu by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { showCreateAgent = false },
            title = { Text("Agent Builder") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Agent Name") })
                    OutlinedTextField(value = role, onValueChange = { role = it }, label = { Text("Role") })
                    OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text("Description") })
                    OutlinedTextField(value = instructions, onValueChange = { instructions = it }, label = { Text("System Instructions") }, minLines = 2)
                    OutlinedButton(onClick = { showPolicyMenu = true }) { Text("Policy: $policy") }
                    DropdownMenu(expanded = showPolicyMenu, onDismissRequest = { showPolicyMenu = false }) {
                        listOf("AUTO_SAFE", "REQUIRE_FOR_WRITE", "ALWAYS_ASK").forEach { p ->
                            DropdownMenuItem(text = { Text(p) }, onClick = { policy = p; showPolicyMenu = false })
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.saveCustomAgent(
                            AgentEntity(
                                id = "agent_custom_" + UUID.randomUUID().toString().take(8),
                                name = name.trim(),
                                role = role.trim(),
                                description = desc.trim(),
                                instructions = instructions.trim(),
                                approvalPolicy = policy
                            )
                        )
                        showCreateAgent = false
                    },
                    enabled = name.isNotBlank()
                ) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showCreateAgent = false }) { Text("Cancel") } }
        )
    }

    // Team Builder Dialog
    if (showCreateTeam) {
        var name by remember { mutableStateOf("") }
        var desc by remember { mutableStateOf("") }
        var parallelMode by remember { mutableStateOf(false) }
        val selectedIds = remember { mutableStateListOf<String>() }
        AlertDialog(
            onDismissRequest = { showCreateTeam = false },
            title = { Text("Agent Team Builder") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Team Name") })
                    OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text("Responsibilities") })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !parallelMode,
                            onClick = { parallelMode = false },
                            label = { Text("Sequential", style = MaterialTheme.typography.labelSmall) }
                        )
                        FilterChip(
                            selected = parallelMode,
                            onClick = { parallelMode = true },
                            label = { Text("Limited Parallel", style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                    Text("Select Agents (${agents.size} available):", style = MaterialTheme.typography.labelSmall)
                    LazyColumn(modifier = Modifier.height(160.dp)) {
                        items(agents, key = { it.id }) { a ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = a.id in selectedIds,
                                    onCheckedChange = { checked ->
                                        if (checked) selectedIds.add(a.id) else selectedIds.remove(a.id)
                                    }
                                )
                                Text("${a.name} (${a.role})", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.createTeam(
                            name = name,
                            description = desc,
                            orderedAgentIds = selectedIds.toList(),
                            executionMode = if (parallelMode) "LIMITED_PARALLEL" else "SEQUENTIAL"
                        )
                        showCreateTeam = false
                    },
                    enabled = name.isNotBlank() && selectedIds.isNotEmpty()
                ) { Text("Create Team") }
            },
            dismissButton = { TextButton(onClick = { showCreateTeam = false }) { Text("Cancel") } }
        )
    }
}
