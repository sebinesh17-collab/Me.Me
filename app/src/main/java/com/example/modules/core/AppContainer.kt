package com.example.modules.core

import android.content.Context
import com.example.modules.agent.BuiltInAgents
import com.example.modules.aiprovider.AIProviderClient
import com.example.modules.analytics.AnalyticsRepository
import com.example.modules.background.NotificationChannels
import com.example.modules.background.TaskRecoveryWorker
import com.example.modules.chat.ChatRepository
import com.example.modules.core.database.DevOSDatabase
import com.example.modules.core.database.UserSettingsEntity
import com.example.modules.git.GitHubApiClient
import com.example.modules.git.LocalGitWorkspaceEngine
import com.example.modules.mcp.McpClientManager
import com.example.modules.memory.BackupManager
import com.example.modules.memory.MemoryAndKnowledgeRepository
import com.example.modules.modelrouter.ModelRouter
import com.example.modules.orchestrator.AgentOrchestrator
import com.example.modules.plugins.PluginManager
import com.example.modules.project.ProjectWorkspaceManager
import com.example.modules.resource.ResourcePolicyEngine
import com.example.modules.resource.StorageGuardian
import com.example.modules.security.KeystoreCryptoManager
import com.example.modules.skillmarketplace.GitHubSkillMarketplace
import com.example.modules.terminal.LocalTerminalEngine
import com.example.modules.terminal.TermuxBridge
import com.example.modules.workflow.WorkflowEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

class AppContainer(val context: Context) {
    val database: DevOSDatabase = DevOSDatabase.build(context)
    val cryptoManager = KeystoreCryptoManager()

    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()

    val aiProviderClient = AIProviderClient(okHttpClient, cryptoManager)
    val modelRouter = ModelRouter()
    val analyticsRepository = AnalyticsRepository(database.aiProviderDao())
    val chatRepository = ChatRepository(database.chatDao(), database.aiProviderDao(), aiProviderClient)

    val resourcePolicyEngine = ResourcePolicyEngine(context, database.settingsDao(), database.memoryAndTelemetryDao())
    val storageGuardian = StorageGuardian(context, database.memoryAndTelemetryDao())

    val gitEngine = LocalGitWorkspaceEngine()
    val githubApiClient = GitHubApiClient(okHttpClient)
    val projectManager = ProjectWorkspaceManager(context, database.projectDao(), gitEngine)

    val agentOrchestrator = AgentOrchestrator(
        agentDao = database.agentDao(),
        providerDao = database.aiProviderDao(),
        settingsDao = database.settingsDao(),
        telemetryDao = database.memoryAndTelemetryDao(),
        aiClient = aiProviderClient,
        modelRouter = modelRouter,
        resourcePolicyEngine = resourcePolicyEngine,
        projectsBaseDir = File(context.filesDir, "projects")
    )

    val skillMarketplace = GitHubSkillMarketplace(context, okHttpClient, database.extensionDao())
    val pluginManager = PluginManager(database.extensionDao(), okHttpClient)
    val mcpClientManager = McpClientManager(database.extensionDao(), okHttpClient, cryptoManager)

    val workflowEngine = WorkflowEngine(
        workflowDao = database.workflowDao(),
        providerDao = database.aiProviderDao(),
        settingsDao = database.settingsDao(),
        telemetryDao = database.memoryAndTelemetryDao(),
        aiClient = aiProviderClient,
        modelRouter = modelRouter,
        httpClient = okHttpClient
    )

    val terminalEngine = LocalTerminalEngine(gitEngine, resourcePolicyEngine)
    val termuxBridge = TermuxBridge(context)

    val memoryRepository = MemoryAndKnowledgeRepository(database.memoryAndTelemetryDao())
    val backupManager = BackupManager(
        context = context,
        projectDao = database.projectDao(),
        agentDao = database.agentDao(),
        extensionDao = database.extensionDao(),
        workflowDao = database.workflowDao(),
        telemetryDao = database.memoryAndTelemetryDao()
    )

    private val initScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun bootstrapDefaults() {
        initScope.launch {
            if (database.settingsDao().getSettingsOnce() == null) {
                database.settingsDao().upsert(UserSettingsEntity())
            }
            if (database.agentDao().getAgentsOnce().isEmpty()) {
                database.agentDao().upsertAgents(BuiltInAgents.all())
            }
            // Refresh device telemetry once at startup
            resourcePolicyEngine.refreshTelemetry()
        }
    }
}
