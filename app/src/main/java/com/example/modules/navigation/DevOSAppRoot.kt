package com.example.modules.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.modules.agent.AgentsScreen
import com.example.modules.chat.ChatScreen
import com.example.modules.chat.ChatViewModel
import com.example.modules.core.WorkstationViewModel
import com.example.modules.designsystem.StatusPill
import com.example.modules.notification.ControlCenterScreen
import com.example.modules.notification.MemoryScreen
import com.example.modules.project.ProjectsScreen
import com.example.modules.resource.ThermalState
import com.example.modules.security.SettingsScreen
import com.example.modules.workflow.WorkflowsScreen
import com.example.modules.workspace.DevToolsScreen
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.DevOSTheme
import com.example.ui.theme.EmeraldPrimary
import kotlinx.serialization.Serializable

@Serializable object RouteChat
@Serializable object RouteAgents
@Serializable object RouteProjects
@Serializable object RouteWorkflows
@Serializable object RouteDevTools
@Serializable object RouteControlCenter
@Serializable object RouteMemory
@Serializable object RouteSettings

enum class PrimaryTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
) {
    CHAT("Chat", Icons.Filled.Forum, Icons.Outlined.Forum, "nav_chat"),
    AGENTS("Agents", Icons.Filled.SmartToy, Icons.Outlined.SmartToy, "nav_agents"),
    PROJECTS("Projects", Icons.Filled.Folder, Icons.Outlined.Folder, "nav_projects"),
    WORKFLOWS("Workflows", Icons.Filled.AccountTree, Icons.Outlined.AccountTree, "nav_workflows"),
    DEVTOOLS("DevTools", Icons.Filled.Build, Icons.Outlined.Build, "nav_devtools")
}

@Composable
fun DevOSAppRoot(
    chatViewModel: ChatViewModel,
    workstationViewModel: WorkstationViewModel,
    widthSizeClass: WindowWidthSizeClass
) {
    val settings by workstationViewModel.settings.collectAsStateWithLifecycle()
    val isUnlocked by workstationViewModel.isUnlocked.collectAsStateWithLifecycle()
    val resource by workstationViewModel.resourceState.collectAsStateWithLifecycle()
    val tasks by workstationViewModel.tasks.collectAsStateWithLifecycle()
    val queuedPrompts by workstationViewModel.queuedPrompts.collectAsStateWithLifecycle()
    val toast by workstationViewModel.toastMessage.collectAsStateWithLifecycle()

    val isExpanded = widthSizeClass != WindowWidthSizeClass.Compact
    val navController = rememberNavController()
    var currentPrimary by remember { mutableStateOf(PrimaryTab.CHAT) }
    var activeOverlayRoute by remember { mutableStateOf<String?>(null) }
    var devToolsInitialTab by remember { mutableIntStateOf(0) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(toast) {
        val msg = toast
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            workstationViewModel.clearToast()
        }
    }

    DevOSTheme(darkTheme = settings?.darkTheme ?: true) {
        if (!isUnlocked) {
            PinLockScreen(
                onVerify = { pin -> workstationViewModel.unlockWithPin(pin) }
            )
            return@DevOSTheme
        }

        val navigatePrimary: (PrimaryTab) -> Unit = { tab ->
            currentPrimary = tab
            activeOverlayRoute = null
            val dest: Any = when (tab) {
                PrimaryTab.CHAT -> RouteChat
                PrimaryTab.AGENTS -> RouteAgents
                PrimaryTab.PROJECTS -> RouteProjects
                PrimaryTab.WORKFLOWS -> RouteWorkflows
                PrimaryTab.DEVTOOLS -> RouteDevTools
            }
            navController.navigate(dest) {
                launchSingleTop = true
                restoreState = true
            }
        }

        val openSecondary: (String) -> Unit = { routeName ->
            activeOverlayRoute = routeName
            when (routeName) {
                "CONTROL" -> navController.navigate(RouteControlCenter) { launchSingleTop = true }
                "MEMORY" -> navController.navigate(RouteMemory) { launchSingleTop = true }
                "SETTINGS" -> navController.navigate(RouteSettings) { launchSingleTop = true }
            }
        }

        val closeSecondary: () -> Unit = {
            activeOverlayRoute = null
            navController.popBackStack()
        }

        if (activeOverlayRoute != null) {
            BackHandler { closeSecondary() }
        }

        val runningCount = tasks.count { it.status == "RUNNING" } +
            queuedPrompts.count { it.status in listOf("QUEUED", "RUNNING") }
        val thermalColor = when (resource.thermalState) {
            ThermalState.NORMAL -> EmeraldPrimary
            ThermalState.WARM, ThermalState.RECOVERY -> AmberWarn
            ThermalState.HOT, ThermalState.CRITICAL -> CoralError
        }

        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                Column(modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { openSecondary("CONTROL") }
                                .padding(horizontal = 4.dp, vertical = 4.dp)
                                .testTag("topbar_control_center_button")
                        ) {
                            Text("DevOS", style = MaterialTheme.typography.titleMedium, color = EmeraldPrimary)
                            StatusPill(
                                label = "${resource.batteryPercent}% · ${resource.availableRamMb}MB",
                                color = thermalColor
                            )
                            if (runningCount > 0) {
                                StatusPill("$runningCount 24/7", CyanAccent)
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { openSecondary("CONTROL") },
                                modifier = Modifier.testTag("topbar_monitor_icon")
                            ) {
                                Icon(Icons.Outlined.MonitorHeart, contentDescription = "Control Center & Monitor")
                            }
                            IconButton(
                                onClick = { openSecondary("MEMORY") },
                                modifier = Modifier.testTag("topbar_memory_icon")
                            ) {
                                Icon(Icons.Outlined.Memory, contentDescription = "Memory & Knowledge Base")
                            }
                            IconButton(
                                onClick = { openSecondary("SETTINGS") },
                                modifier = Modifier.testTag("topbar_settings_icon")
                            ) {
                                Icon(Icons.Outlined.Settings, contentDescription = "Settings & Providers")
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                }
            },
            bottomBar = {
                if (!isExpanded && activeOverlayRoute == null) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.navigationBarsPadding()
                    ) {
                        PrimaryTab.entries.forEach { tab ->
                            val selected = currentPrimary == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigatePrimary(tab) },
                                icon = {
                                    Icon(
                                        if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                },
                                label = { Text(tab.label, maxLines = 1) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                if (isExpanded && activeOverlayRoute == null) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        PrimaryTab.entries.forEach { tab ->
                            val selected = currentPrimary == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigatePrimary(tab) },
                                icon = {
                                    Icon(
                                        if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                    Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outline))
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    NavHost(navController = navController, startDestination = RouteChat) {
                        composable<RouteChat> {
                            ChatScreen(
                                viewModel = chatViewModel,
                                isExpandedWidth = isExpanded,
                                onOpenSnippetInEditor = { code, lang ->
                                    workstationViewModel.openSnippetInEditor(code, lang)
                                    devToolsInitialTab = 0
                                    navigatePrimary(PrimaryTab.DEVTOOLS)
                                },
                                onOpenProjectFile = { projectId, relPath ->
                                    workstationViewModel.openFileInProject(projectId, relPath)
                                    devToolsInitialTab = 0
                                    navigatePrimary(PrimaryTab.DEVTOOLS)
                                },
                                onOpenAgentsTab = { navigatePrimary(PrimaryTab.AGENTS) },
                                onOpenWorkflowsTab = { navigatePrimary(PrimaryTab.WORKFLOWS) },
                                onOpenProjectsTab = { navigatePrimary(PrimaryTab.PROJECTS) },
                                onOpenProviders = { openSecondary("SETTINGS") }
                            )
                        }
                        composable<RouteAgents> {
                            AgentsScreen(viewModel = workstationViewModel)
                        }
                        composable<RouteProjects> {
                            ProjectsScreen(
                                viewModel = workstationViewModel,
                                isExpandedWidth = isExpanded,
                                onOpenFileInEditor = { project, relPath ->
                                    workstationViewModel.openFileInEditor(project, relPath)
                                    devToolsInitialTab = 0
                                    navigatePrimary(PrimaryTab.DEVTOOLS)
                                }
                            )
                        }
                        composable<RouteWorkflows> {
                            WorkflowsScreen(viewModel = workstationViewModel)
                        }
                        composable<RouteDevTools> {
                            DevToolsScreen(
                                viewModel = workstationViewModel,
                                initialTab = devToolsInitialTab
                            )
                        }
                        composable<RouteControlCenter> {
                            ControlCenterScreen(viewModel = workstationViewModel, onBack = closeSecondary)
                        }
                        composable<RouteMemory> {
                            MemoryScreen(viewModel = workstationViewModel, onBack = closeSecondary)
                        }
                        composable<RouteSettings> {
                            SettingsScreen(viewModel = workstationViewModel, onBack = closeSecondary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PinLockScreen(onVerify: (String) -> Boolean) {
    var pin by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(Icons.Outlined.Lock, contentDescription = null, tint = EmeraldPrimary, modifier = Modifier.size(36.dp))
            Text("DevOS Owner Lock", style = MaterialTheme.typography.titleLarge)
            Text("Enter your owner PIN to unlock local workspaces and encrypted API keys.", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(
                value = pin,
                onValueChange = { pin = it; errorMsg = null },
                label = { Text("Owner PIN") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("pin_lock_input")
            )
            errorMsg?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = CoralError) }
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = {
                    if (!onVerify(pin)) {
                        errorMsg = "Incorrect PIN"
                        pin = ""
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("pin_lock_unlock_button")
            ) {
                Text("Unlock")
            }
        }
    }
}
