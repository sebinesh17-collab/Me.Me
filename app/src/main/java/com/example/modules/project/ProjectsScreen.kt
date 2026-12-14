package com.example.modules.project

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.modules.core.WorkstationViewModel
import com.example.modules.core.database.ProjectEntity
import com.example.modules.designsystem.CompactHeaderBar
import com.example.modules.designsystem.EmptyWorkstationState
import com.example.modules.designsystem.HairlinePanel
import com.example.modules.designsystem.SectionLabel
import com.example.modules.designsystem.StatusPill
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.EmeraldPrimary

@Composable
fun ProjectsScreen(
    viewModel: WorkstationViewModel,
    isExpandedWidth: Boolean,
    onOpenFileInEditor: (ProjectEntity, String) -> Unit
) {
    val projects by viewModel.projects.collectAsStateWithLifecycle()
    val selectedId by viewModel.selectedProjectId.collectAsStateWithLifecycle()
    val files by viewModel.activeProjectFiles.collectAsStateWithLifecycle()
    val memoryProfiles by viewModel.projectMemoryProfiles.collectAsStateWithLifecycle()

    var showCreateDialog by remember { mutableStateOf(false) }
    var autonomousDirective by remember {
        mutableStateOf("Analyze this project, find errors, improve its architecture, implement missing features, test changes, and prepare the completed output.")
    }

    val importFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.importFileIntoActiveProject(it) }
    }

    val activeProject = projects.firstOrNull { it.id == selectedId } ?: projects.firstOrNull()

    Column(modifier = Modifier.fillMaxSize()) {
        CompactHeaderBar(
            title = "Project Workspaces",
            subtitle = "${projects.size} isolated workspace(s)",
            actions = {
                TextButton(
                    onClick = { showCreateDialog = true },
                    modifier = Modifier.testTag("projects_create_button")
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("New Project")
                }
            }
        )

        if (projects.isEmpty()) {
            EmptyWorkstationState(
                icon = Icons.Outlined.FolderOpen,
                title = "No Project Workspaces",
                message = "Create an isolated workspace to edit files, run Git snapshots, and dispatch autonomous project execution.",
                actionLabel = "Create Project",
                onAction = { showCreateDialog = true },
                modifier = Modifier.weight(1f)
            )
        } else if (isExpandedWidth) {
            Row(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    modifier = Modifier.weight(0.4f).fillMaxHeight(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(projects, key = { it.id }) { proj ->
                        ProjectRowPanel(
                            project = proj,
                            isSelected = proj.id == activeProject?.id,
                            onSelect = { viewModel.selectProject(proj) },
                            onDelete = { viewModel.deleteProject(proj) }
                        )
                    }
                }
                Box(modifier = Modifier.weight(0.6f).fillMaxHeight()) {
                    activeProject?.let { proj ->
                        val memProfile = memoryProfiles.firstOrNull { it.projectId == proj.id }
                        ProjectDetailPane(
                            project = proj,
                            memoryProfile = memProfile,
                            files = files,
                            directive = autonomousDirective,
                            onDirectiveChange = { autonomousDirective = it },
                            onImportFile = { importFileLauncher.launch(arrayOf("*/*")) },
                            onOpenFile = { path -> onOpenFileInEditor(proj, path) },
                            onReindexMemory = viewModel::analyzeActiveProjectMemory,
                            onRunAutonomous = { viewModel.runAutonomousProjectPipeline(proj, autonomousDirective) }
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(projects, key = { it.id }) { proj ->
                    ProjectRowPanel(
                        project = proj,
                        isSelected = proj.id == activeProject?.id,
                        onSelect = { viewModel.selectProject(proj) },
                        onDelete = { viewModel.deleteProject(proj) }
                    )
                }
                activeProject?.let { proj ->
                    item("active_project_detail") {
                        val memProfile = memoryProfiles.firstOrNull { it.projectId == proj.id }
                        ProjectDetailPane(
                            project = proj,
                            memoryProfile = memProfile,
                            files = files,
                            directive = autonomousDirective,
                            onDirectiveChange = { autonomousDirective = it },
                            onImportFile = { importFileLauncher.launch(arrayOf("*/*")) },
                            onOpenFile = { path -> onOpenFileInEditor(proj, path) },
                            onReindexMemory = viewModel::analyzeActiveProjectMemory,
                            onRunAutonomous = { viewModel.runAutonomousProjectPipeline(proj, autonomousDirective) }
                        )
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        var name by remember { mutableStateOf("") }
        var desc by remember { mutableStateOf("") }
        var lang by remember { mutableStateOf("Kotlin") }
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("Create Isolated Workspace") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Project Name") },
                        modifier = Modifier.testTag("project_name_input")
                    )
                    OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text("Description") })
                    OutlinedTextField(value = lang, onValueChange = { lang = it }, label = { Text("Primary Language (Kotlin/Python/JS)") })
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.createProject(name, desc, lang)
                        showCreateDialog = false
                    },
                    enabled = name.isNotBlank(),
                    modifier = Modifier.testTag("project_confirm_create_button")
                ) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showCreateDialog = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ProjectRowPanel(
    project: ProjectEntity,
    isSelected: Boolean,
    onSelect: () -> Unit,
    onDelete: () -> Unit
) {
    HairlinePanel(
        borderColor = if (isSelected) EmeraldPrimary else MaterialTheme.colorScheme.outline,
        onClick = onSelect
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(project.name, style = MaterialTheme.typography.titleSmall)
                Text(
                    "${project.primaryLanguage} · branch ${project.gitBranch}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            StatusPill(if (isSelected) "ACTIVE" else "READY", if (isSelected) EmeraldPrimary else CyanAccent)
            IconButton(onClick = onDelete) {
                Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete project", modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun ProjectDetailPane(
    project: ProjectEntity,
    memoryProfile: com.example.modules.core.database.ProjectMemoryProfileEntity?,
    files: List<com.example.modules.core.database.ProjectFileEntity>,
    directive: String,
    onDirectiveChange: (String) -> Unit,
    onImportFile: () -> Unit,
    onOpenFile: (String) -> Unit,
    onReindexMemory: () -> Unit,
    onRunAutonomous: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionLabel(
            text = "Project Memory Index",
            trailing = {
                OutlinedButton(onClick = onReindexMemory) { Text("Re-Index") }
            }
        )
        HairlinePanel {
            if (memoryProfile == null) {
                Text("Tap Re-Index to scan languages, frameworks, dependencies, and static diagnostics.", style = MaterialTheme.typography.bodySmall)
            } else {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Completion: ${memoryProfile.completionPct}%", style = MaterialTheme.typography.titleSmall, color = CyanAccent)
                    StatusPill(memoryProfile.lastBuildStatus, EmeraldPrimary)
                }
                Spacer(Modifier.height(4.dp))
                Text("Languages: ${memoryProfile.languagesJson}", style = MaterialTheme.typography.labelSmall)
                if (memoryProfile.frameworksJson != "[]") {
                    Text("Frameworks: ${memoryProfile.frameworksJson}", style = MaterialTheme.typography.labelSmall)
                }
                Text(memoryProfile.buildConfigSummary, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (memoryProfile.knownBugsJson != "[]") {
                    Text("Known Diagnostics: ${memoryProfile.knownBugsJson.take(220)}", style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        SectionLabel("Autonomous Project Pipeline")
        HairlinePanel {
            OutlinedTextField(
                value = directive,
                onValueChange = onDirectiveChange,
                label = { Text("Autonomous Execution Directive") },
                minLines = 2,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = onRunAutonomous, modifier = Modifier.testTag("project_run_autonomous_button")) {
                Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                Text("Run Autonomous Project Execution")
            }
            if (!project.lastAutonomousReport.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Latest Build & Verification Report:",
                    style = MaterialTheme.typography.labelSmall,
                    color = EmeraldPrimary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = project.lastAutonomousReport,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        SectionLabel(
            text = "Workspace Files (${files.size})",
            trailing = {
                OutlinedButton(onClick = onImportFile) {
                    Icon(Icons.Outlined.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("Import File")
                }
            }
        )
        files.forEach { file ->
            HairlinePanel(onClick = { onOpenFile(file.relativePath) }) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(file.relativePath, style = MaterialTheme.typography.bodyMedium)
                        Text("${file.language} · ${file.sizeBytes} B · ${file.sha256}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(Icons.Outlined.Code, contentDescription = "Open in Code Editor", tint = CyanAccent)
                }
            }
        }
    }
}
