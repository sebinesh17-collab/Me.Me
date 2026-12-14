package com.example.modules.workflow

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.modules.core.WorkstationViewModel
import com.example.modules.core.database.WorkflowNodeEntity
import com.example.modules.designsystem.CompactHeaderBar
import com.example.modules.designsystem.EmptyWorkstationState
import com.example.modules.designsystem.HairlinePanel
import com.example.modules.designsystem.MonoCodeBlock
import com.example.modules.designsystem.SectionLabel
import com.example.modules.designsystem.StatusPill
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.EmeraldPrimary
import kotlin.math.roundToInt

@Composable
fun WorkflowsScreen(viewModel: WorkstationViewModel) {
    val workflows by viewModel.workflows.collectAsStateWithLifecycle()
    val executions by viewModel.workflowExecutions.collectAsStateWithLifecycle()
    val schedules by viewModel.workflowSchedules.collectAsStateWithLifecycle()
    val editingWorkflow by viewModel.editingWorkflow.collectAsStateWithLifecycle()

    var showNewDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }

    if (editingWorkflow != null) {
        WorkflowVisualEditor(viewModel = viewModel)
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        CompactHeaderBar(
            title = "Workflows",
            subtitle = "${workflows.size} automation graphs · ${executions.size} recent runs",
            actions = {
                TextButton(
                    onClick = { showImportDialog = true },
                    modifier = Modifier.testTag("workflow_import_button")
                ) {
                    Icon(Icons.Outlined.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("Import")
                }
                TextButton(
                    onClick = { showNewDialog = true },
                    modifier = Modifier.testTag("workflow_create_button")
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("New")
                }
            }
        )

        if (workflows.isEmpty()) {
            EmptyWorkstationState(
                icon = Icons.Outlined.AccountTree,
                title = "Visual Workflow Automation",
                message = "Create node-based automation graphs combining AI models, sub-agents, parallel branches, retries, conditionals, memory, and approvals.",
                actionLabel = "Create Starter Workflow",
                onAction = { viewModel.createStarterWorkflow("Code Audit Pipeline", "Start -> AI Model -> Memory -> End") },
                modifier = Modifier.weight(1f)
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(workflows, key = { it.id }) { wf ->
                    val sched = schedules.firstOrNull { it.workflowId == wf.id }
                    val isScheduled = sched?.isEnabled == true
                    HairlinePanel(onClick = { viewModel.openWorkflowEditor(wf) }) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(wf.name, style = MaterialTheme.typography.titleSmall)
                                Text(wf.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            StatusPill(wf.lastStatus, if (wf.lastStatus == "COMPLETED") EmeraldPrimary else CyanAccent)
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(onClick = { viewModel.duplicateWorkflow(wf) }) {
                                Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                                Text("Duplicate")
                            }
                            FilterChip(
                                selected = isScheduled,
                                onClick = { viewModel.scheduleWorkflow(wf, 60L, !isScheduled) },
                                label = { Text(if (isScheduled) "Scheduled 60m" else "Schedule", style = MaterialTheme.typography.labelSmall) },
                                leadingIcon = { Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(14.dp)) }
                            )
                            IconButton(onClick = { viewModel.deleteWorkflow(wf.id) }) {
                                Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete workflow")
                            }
                        }
                    }
                }

                if (executions.isNotEmpty()) {
                    item { SectionLabel("Recent Workflow Runs (${executions.size})") }
                    items(executions.take(8), key = { it.id }) { exec ->
                        val wfName = workflows.firstOrNull { it.id == exec.workflowId }?.name ?: exec.workflowId
                        HairlinePanel {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(wfName, style = MaterialTheme.typography.titleSmall)
                                    exec.errorDetails?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = CoralError) }
                                }
                                StatusPill(
                                    exec.status,
                                    when (exec.status) {
                                        "COMPLETED" -> EmeraldPrimary
                                        "AWAITING_APPROVAL" -> AmberWarn
                                        "FAILED" -> CoralError
                                        else -> CyanAccent
                                    }
                                )
                            }
                            if (exec.status == "AWAITING_APPROVAL") {
                                Spacer(Modifier.height(6.dp))
                                Button(
                                    onClick = { viewModel.approveAndResumeWorkflow(exec) },
                                    modifier = Modifier.testTag("workflow_approve_exec_${exec.id}")
                                ) {
                                    Icon(Icons.Outlined.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text("Approve & Resume")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showNewDialog) {
        var name by remember { mutableStateOf("") }
        var desc by remember { mutableStateOf("AI + Memory automation") }
        AlertDialog(
            onDismissRequest = { showNewDialog = false },
            title = { Text("Create Workflow") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Workflow Name") })
                    OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text("Description") })
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.createStarterWorkflow(name, desc)
                        showNewDialog = false
                    },
                    enabled = name.isNotBlank()
                ) { Text("Create & Edit") }
            },
            dismissButton = { TextButton(onClick = { showNewDialog = false }) { Text("Cancel") } }
        )
    }

    if (showImportDialog) {
        var rawJson by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text("Import Workflow JSON") },
            text = {
                OutlinedTextField(
                    value = rawJson,
                    onValueChange = { rawJson = it },
                    label = { Text("Paste exported workflow JSON") },
                    minLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.importWorkflowJson(rawJson)
                        showImportDialog = false
                    },
                    enabled = rawJson.isNotBlank()
                ) { Text("Import") }
            },
            dismissButton = { TextButton(onClick = { showImportDialog = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun WorkflowVisualEditor(viewModel: WorkstationViewModel) {
    val wf by viewModel.editingWorkflow.collectAsStateWithLifecycle()
    val nodes by viewModel.editingNodes.collectAsStateWithLifecycle()
    val edges by viewModel.editingEdges.collectAsStateWithLifecycle()
    val traces by viewModel.nodeTraces.collectAsStateWithLifecycle()

    var showNodePicker by remember { mutableStateOf(false) }
    var linkingFromNodeId by remember { mutableStateOf<String?>(null) }
    var inspectingNode by remember { mutableStateOf<WorkflowNodeEntity?>(null) }
    var stepByStepDebug by remember { mutableStateOf(false) }
    var exportedJson by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current

    val validation = remember(nodes, edges) { viewModel.validateEditingWorkflow() }
    val density = LocalDensity.current

    Column(modifier = Modifier.fillMaxSize()) {
        CompactHeaderBar(
            title = wf?.name ?: "Workflow Editor",
            subtitle = "${nodes.size} nodes · ${edges.size} connections" +
                if (!validation.isValid) " · ${validation.errors.firstOrNull()}" else "",
            navigationIcon = {
                IconButton(onClick = viewModel::closeWorkflowEditor) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back to workflows")
                }
            },
            actions = {
                IconButton(onClick = { exportedJson = viewModel.exportEditingWorkflowJson() }) {
                    Icon(Icons.Outlined.Download, contentDescription = "Export JSON")
                }
                Box {
                    OutlinedButton(onClick = { showNodePicker = true }, modifier = Modifier.testTag("workflow_add_node_button")) {
                        Text("+ Node")
                    }
                    DropdownMenu(expanded = showNodePicker, onDismissRequest = { showNodePicker = false }) {
                        WorkflowNodeType.entries.forEach { t ->
                            DropdownMenuItem(
                                text = { Text("${t.label} (${t.category})") },
                                onClick = {
                                    viewModel.addWorkflowNode(t)
                                    showNodePicker = false
                                }
                            )
                        }
                    }
                }
                Button(
                    onClick = { viewModel.runEditingWorkflow(stepByStepDebug) },
                    modifier = Modifier.testTag("workflow_run_button")
                ) {
                    Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("Run")
                }
            }
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = stepByStepDebug,
                onClick = { stepByStepDebug = !stepByStepDebug },
                label = { Text("Step Debug", style = MaterialTheme.typography.labelSmall) }
            )
            if (linkingFromNodeId != null) {
                StatusPill("Tap destination node to connect (tap same to cancel)", AmberWarn)
            }
            if (!validation.isValid) {
                StatusPill(validation.errors.first(), CoralError)
            }
        }

        // Interactive Node Canvas
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
        ) {
            val gridColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
            val edgeColor = CyanAccent.copy(alpha = 0.7f)
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stepPx = with(density) { 28.dp.toPx() }
                var x = 0f
                while (x < size.width) {
                    drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), 1f)
                    x += stepPx
                }
                var y = 0f
                while (y < size.height) {
                    drawLine(gridColor, Offset(0f, y), Offset(size.width, y), 1f)
                    y += stepPx
                }
                val nodeW = with(density) { 150.dp.toPx() }
                val nodeH = with(density) { 68.dp.toPx() }
                edges.forEach { edge ->
                    val from = nodes.firstOrNull { it.id == edge.fromNodeId }
                    val to = nodes.firstOrNull { it.id == edge.toNodeId }
                    if (from != null && to != null) {
                        drawLine(
                            color = edgeColor,
                            start = Offset(from.posX + nodeW, from.posY + nodeH / 2f),
                            end = Offset(to.posX, to.posY + nodeH / 2f),
                            strokeWidth = 3f
                        )
                    }
                }
            }

            nodes.forEach { node ->
                val trace = traces[node.id]
                val borderCol = when (trace?.status) {
                    "ACTIVE" -> AmberWarn
                    "COMPLETED" -> EmeraldPrimary
                    "FAILED" -> CoralError
                    else -> if (linkingFromNodeId == node.id) CyanAccent else MaterialTheme.colorScheme.outline
                }
                Column(
                    modifier = Modifier
                        .offset { IntOffset(node.posX.roundToInt(), node.posY.roundToInt()) }
                        .width(150.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.5.dp, borderCol, RoundedCornerShape(8.dp))
                        .pointerInput(node.id) {
                            detectDragGestures(
                                onDragEnd = { viewModel.persistWorkflowEdits() }
                            ) { change, dragAmount ->
                                change.consume()
                                viewModel.moveWorkflowNode(node.id, dragAmount.x, dragAmount.y)
                            }
                        }
                        .clickable {
                            val fromId = linkingFromNodeId
                            if (fromId != null) {
                                if (fromId != node.id) viewModel.connectWorkflowNodes(fromId, node.id)
                                linkingFromNodeId = null
                            } else {
                                inspectingNode = node
                            }
                        }
                        .padding(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(node.nodeType, style = MaterialTheme.typography.labelSmall, color = CyanAccent)
                        IconButton(
                            onClick = { linkingFromNodeId = node.id },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(Icons.Outlined.Link, contentDescription = "Connect node", modifier = Modifier.size(14.dp))
                        }
                    }
                    Text(node.label, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                    trace?.let {
                        Text(
                            "${it.status} · ${it.durationMs}ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = borderCol
                        )
                    }
                }
            }
        }
    }

    inspectingNode?.let { node ->
        var labelDraft by remember(node.id) { mutableStateOf(node.label) }
        var configDraft by remember(node.id) { mutableStateOf(node.configJson) }
        val trace = traces[node.id]
        AlertDialog(
            onDismissRequest = { inspectingNode = null },
            title = { Text("Node: ${node.nodeType}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = labelDraft, onValueChange = { labelDraft = it }, label = { Text("Label") })
                    OutlinedTextField(
                        value = configDraft,
                        onValueChange = { configDraft = it },
                        label = { Text("Config JSON") },
                        minLines = 3
                    )
                    trace?.let {
                        Text("Trace (${it.status}): ${it.outputSummary.ifBlank { it.error.orEmpty() }}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.updateWorkflowNodeConfig(node.id, labelDraft, configDraft)
                    inspectingNode = null
                }) { Text("Save") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        viewModel.removeWorkflowNode(node.id)
                        inspectingNode = null
                    }) { Text("Delete", color = CoralError) }
                    TextButton(onClick = { inspectingNode = null }) { Text("Close") }
                }
            }
        )
    }

    exportedJson?.let { raw ->
        AlertDialog(
            onDismissRequest = { exportedJson = null },
            title = { Text("Exported Workflow JSON") },
            text = { MonoCodeBlock(code = raw.take(3000), language = "json") },
            confirmButton = {
                Button(onClick = {
                    clipboard.setText(AnnotatedString(raw))
                    viewModel.showToast("Copied workflow JSON to clipboard")
                    exportedJson = null
                }) { Text("Copy") }
            },
            dismissButton = { TextButton(onClick = { exportedJson = null }) { Text("Close") } }
        )
    }
}
