package com.example.modules.notification

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import com.example.modules.designsystem.CompactHeaderBar
import com.example.modules.designsystem.HairlinePanel
import com.example.modules.designsystem.SectionLabel
import com.example.modules.designsystem.StatusPill
import com.example.modules.resource.ThermalState
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.EmeraldPrimary

@Composable
fun ControlCenterScreen(
    viewModel: WorkstationViewModel,
    onBack: () -> Unit
) {
    val resource by viewModel.resourceState.collectAsStateWithLifecycle()
    val storage by viewModel.storageBreakdown.collectAsStateWithLifecycle()
    val agents by viewModel.agents.collectAsStateWithLifecycle()
    val tasks by viewModel.tasks.collectAsStateWithLifecycle()
    val cloudWorkspaces by viewModel.cloudWorkspaces.collectAsStateWithLifecycle()
    val memoryProfiles by viewModel.projectMemoryProfiles.collectAsStateWithLifecycle()
    val bgStatus by viewModel.backgroundEngineStatus.collectAsStateWithLifecycle()
    val notifications by viewModel.notifications.collectAsStateWithLifecycle()
    val logs by viewModel.logs.collectAsStateWithLifecycle()
    val usage by viewModel.usageHistory.collectAsStateWithLifecycle()

    val activeAgentsCount = agents.count { it.status == "RUNNING" || it.status == "AWAITING_APPROVAL" }
    val idleAgentsCount = (agents.size - activeAgentsCount).coerceAtLeast(0)
    val runningCount = tasks.count { it.status == "RUNNING" }
    val queuedCount = tasks.count { it.status == "QUEUED" }
    val pausedCount = tasks.count { it.status == "PAUSED" || it.status == "AWAITING_APPROVAL" }
    val completedCount = tasks.count { it.status == "COMPLETED" }
    val failedCount = tasks.count { it.status == "FAILED" }

    val thermalColor = when (resource.thermalState) {
        ThermalState.NORMAL -> EmeraldPrimary
        ThermalState.WARM, ThermalState.RECOVERY -> AmberWarn
        ThermalState.HOT, ThermalState.CRITICAL -> CoralError
    }

    Column(modifier = Modifier.fillMaxSize()) {
        CompactHeaderBar(
            title = "Real-Time Monitor & Control",
            subtitle = resource.policyMessage,
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                }
            },
            actions = {
                TextButton(onClick = viewModel::refreshStorageAndTelemetry) { Text("Refresh") }
            }
        )

        LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                SectionLabel("Autonomous Execution & Background Engine")
                Spacer(Modifier.height(6.dp))
                HairlinePanel {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Agents: $activeAgentsCount active · $idleAgentsCount idle", style = MaterialTheme.typography.titleSmall, color = CyanAccent)
                        StatusPill(
                            if (bgStatus.foregroundServiceActive) "FGS ACTIVE" else "FGS STANDBY",
                            if (bgStatus.foregroundServiceActive) EmeraldPrimary else CyanAccent
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Tasks — Running: $runningCount · Queued: $queuedCount · Paused/Approval: $pausedCount · Done: $completedCount · Failed: $failedCount",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "Background Service: ${bgStatus.activeSummary} · WorkManager: ${bgStatus.workerStatus}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = viewModel::pauseAllExecution, modifier = Modifier.testTag("control_pause_all")) {
                            Text("Pause All")
                        }
                        OutlinedButton(onClick = viewModel::resumeSafeTasks, modifier = Modifier.testTag("control_resume_all")) {
                            Text("Resume")
                        }
                        OutlinedButton(onClick = viewModel::triggerBackgroundQueueNow, modifier = Modifier.testTag("control_run_worker")) {
                            Text("Run Queue")
                        }
                        Button(
                            onClick = viewModel::emergencyStopAll,
                            colors = ButtonDefaults.buttonColors(containerColor = CoralError),
                            modifier = Modifier.testTag("control_emergency_stop")
                        ) {
                            Text("Stop")
                        }
                    }
                }
            }

            item {
                SectionLabel("Compute, Memory, Thermal & Network")
                Spacer(Modifier.height(6.dp))
                HairlinePanel {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("CPU Est: ${resource.cpuLoadPercent}% · Net: ${resource.networkTransport}", style = MaterialTheme.typography.bodyMedium)
                        StatusPill("${resource.thermalState.label} (${resource.batteryTempC}°C)", thermalColor)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "System RAM: ${resource.availableRamMb} MB free / ${resource.totalRamMb} MB total" +
                            if (resource.isLowRamSystem) " (Low-RAM sequential cap ${resource.concurrencyCap})" else "",
                        style = MaterialTheme.typography.bodySmall
                    )
                    val ramUsedFraction = if (resource.totalRamMb > 0) {
                        ((resource.totalRamMb - resource.availableRamMb).toFloat() / resource.totalRamMb).coerceIn(0f, 1f)
                    } else 0f
                    LinearProgressIndicator(progress = { ramUsedFraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                    Text(
                        "JVM Heap: ${resource.appHeapUsedMb}/${resource.appHeapMaxMb} MB · Battery: ${resource.batteryPercent}% " +
                            if (resource.isCharging) "(Charging)" else "(Discharging)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item {
                SectionLabel("Cloud Workspaces & Project Memory Index")
                Spacer(Modifier.height(6.dp))
                HairlinePanel {
                    val primaryCloud = cloudWorkspaces.firstOrNull { it.isConnected } ?: cloudWorkspaces.firstOrNull()
                    val cloudLabel = primaryCloud?.let {
                        "${it.name}: " + if (it.isConnected) "ONLINE (${it.lastLatencyMs}ms)" else "OFFLINE"
                    } ?: "Not configured (DevTools -> Cloud)"
                    Text("Cloud Workspace: $cloudLabel", style = MaterialTheme.typography.bodySmall, color = CyanAccent)
                    Spacer(Modifier.height(4.dp))
                    if (memoryProfiles.isEmpty()) {
                        Text("No projects indexed yet.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        memoryProfiles.take(4).forEach { prof ->
                            Text(
                                "• ${prof.projectId}: ${prof.lastBuildStatus} · ${prof.completionPct}% · ${prof.languagesJson}",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }
            }

            if (tasks.isNotEmpty()) {
                item { SectionLabel("Task Timeline (${tasks.size})") }
                items(tasks.take(8), key = { it.id }) { task ->
                    val statusColor = when (task.status) {
                        "COMPLETED" -> EmeraldPrimary
                        "RUNNING" -> CyanAccent
                        "AWAITING_APPROVAL", "PAUSED" -> AmberWarn
                        "FAILED", "CANCELLED" -> CoralError
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    HairlinePanel {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(task.title, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Step ${task.currentStep}/${task.totalSteps} · Retries ${task.retryCount} · ${task.checkpointSummary}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            StatusPill(task.status, statusColor)
                        }
                        if (task.status == "FAILED" || task.status == "AWAITING_APPROVAL") {
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (task.status == "FAILED") {
                                    OutlinedButton(onClick = { viewModel.retryAgentTask(task.id) }) { Text("Retry") }
                                }
                                if (task.status == "AWAITING_APPROVAL") {
                                    Button(onClick = { viewModel.approveTask(task.id) }) { Text("Approve") }
                                }
                            }
                        }
                    }
                }
            }

            storage?.let { s ->
                item {
                    SectionLabel("Storage Guardian")
                    Spacer(Modifier.height(6.dp))
                    HairlinePanel {
                        Text("Internal Free: ${s.freeInternalBytes / (1024 * 1024)} MB", style = MaterialTheme.typography.titleSmall, color = CyanAccent)
                        Text(
                            "Projects: ${s.projectsBytes / 1024} KB · Skills: ${s.skillsBytes / 1024} KB · DB: ${s.databaseBytes / 1024} KB",
                            style = MaterialTheme.typography.labelSmall
                        )
                        Text(
                            "Cache: ${s.cacheBytes / 1024} KB · Temp: ${s.tempBytes / 1024} KB · Backups: ${s.backupsBytes / 1024} KB · Duplicates: ${s.duplicateFilesCount}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = viewModel::cleanCaches, modifier = Modifier.testTag("storage_clean_caches")) {
                                Text("Clean Cache & Temp")
                            }
                            OutlinedButton(onClick = viewModel::rotateLogs) { Text("Rotate Logs") }
                        }
                    }
                }
            }

            item {
                SectionLabel("API Usage Summary (${usage.size} calls)")
                HairlinePanel {
                    val ok = usage.count { it.success }
                    val totalTokens = usage.sumOf { it.promptTokens + it.completionTokens }
                    val totalCost = usage.sumOf { it.estimatedCostUsd }
                    Text("Success: $ok/${usage.size} · Tokens: $totalTokens · Est. Cost: $${"%.4f".format(totalCost)}", style = MaterialTheme.typography.bodySmall)
                }
            }

            if (notifications.isNotEmpty()) {
                item { SectionLabel("Alerts & Approvals (${notifications.size})") }
                items(notifications.take(10), key = { it.id }) { n ->
                    HairlinePanel(onClick = { viewModel.markNotificationRead(n.id) }) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(n.title, style = MaterialTheme.typography.titleSmall)
                            StatusPill(n.category, if (n.requiresAction) AmberWarn else CyanAccent)
                        }
                        Text(n.message, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            if (logs.isNotEmpty()) {
                item { SectionLabel("Recent Execution Logs") }
                items(logs.take(15), key = { it.id }) { log ->
                    HairlinePanel {
                        Text("[${log.level}] ${log.sourceModule}: ${log.message}", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
fun MemoryScreen(
    viewModel: WorkstationViewModel,
    onBack: () -> Unit
) {
    val memories by viewModel.memories.collectAsStateWithLifecycle()
    var search by remember { mutableStateOf("") }
    var showAdd by remember { mutableStateOf(false) }

    val filtered = remember(memories, search) {
        if (search.isBlank()) memories
        else memories.filter {
            it.title.contains(search, true) || it.content.contains(search, true) || it.keywords.contains(search, true)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        CompactHeaderBar(
            title = "Memory & Knowledge Base",
            subtitle = "${memories.size} indexed entries (progressive retrieval)",
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                }
            },
            actions = {
                TextButton(onClick = viewModel::compressProjectMemories) { Text("Compress") }
                IconButton(onClick = { showAdd = true }) {
                    Icon(Icons.Outlined.Add, contentDescription = "Add memory")
                }
            }
        )

        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            placeholder = { Text("Search scoped memory...") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(12.dp)
        )

        LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(filtered, key = { it.id }) { entry ->
                HairlinePanel {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(entry.title, style = MaterialTheme.typography.titleSmall)
                            Text("${entry.scope} · importance ${entry.importance}", style = MaterialTheme.typography.labelSmall, color = CyanAccent)
                        }
                        IconButton(onClick = { viewModel.deleteMemory(entry.id) }) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete memory")
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(entry.content, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    if (showAdd) {
        var title by remember { mutableStateOf("") }
        var content by remember { mutableStateOf("") }
        var scope by remember { mutableStateOf("KNOWLEDGE") }
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text("Add Memory Entry") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = scope, onValueChange = { scope = it }, label = { Text("Scope (PROJECT/AGENT/KNOWLEDGE)") })
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") })
                    OutlinedTextField(value = content, onValueChange = { content = it }, label = { Text("Content") }, minLines = 3)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.addMemory(scope, title, content)
                        showAdd = false
                    },
                    enabled = title.isNotBlank() && content.isNotBlank()
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text("Cancel") } }
        )
    }
}
