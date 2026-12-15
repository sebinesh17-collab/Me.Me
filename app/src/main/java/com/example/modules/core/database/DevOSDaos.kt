package com.example.modules.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SettingsDao {
    @Query("SELECT * FROM user_settings WHERE id = 1")
    fun observeSettings(): Flow<UserSettingsEntity?>

    @Query("SELECT * FROM user_settings WHERE id = 1")
    suspend fun getSettingsOnce(): UserSettingsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(settings: UserSettingsEntity)
}

@Dao
interface AIProviderDao {
    @Query("SELECT * FROM ai_providers ORDER BY name ASC")
    fun observeProviders(): Flow<List<AIProviderEntity>>

    @Query("SELECT * FROM ai_providers")
    suspend fun getProvidersOnce(): List<AIProviderEntity>

    @Query("SELECT * FROM ai_providers WHERE id = :id")
    suspend fun getById(id: String): AIProviderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(provider: AIProviderEntity)

    @Query("DELETE FROM ai_providers WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT * FROM ai_models ORDER BY displayName ASC")
    fun observeModels(): Flow<List<AIModelEntity>>

    @Query("SELECT * FROM ai_models")
    suspend fun getModelsOnce(): List<AIModelEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertModels(models: List<AIModelEntity>)

    @Query("DELETE FROM ai_models WHERE providerId = :providerId")
    suspend fun deleteModelsForProvider(providerId: String)

    @Query("SELECT * FROM api_usage ORDER BY recordedAt DESC LIMIT 200")
    fun observeUsage(): Flow<List<APIUsageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUsage(usage: APIUsageEntity)
}

@Dao
interface ChatDao {
    @Query("SELECT * FROM conversations ORDER BY isPinned DESC, updatedAt DESC")
    fun observeConversations(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE title LIKE '%' || :query || '%' ORDER BY updatedAt DESC")
    fun searchConversations(query: String): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE id = :id")
    suspend fun getConversation(id: String): ConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversation(conversation: ConversationEntity)

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun deleteConversation(id: String)

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAt ASC")
    fun observeMessages(conversationId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAt ASC")
    suspend fun getMessagesOnce(conversationId: String): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE isBookmarked = 1 ORDER BY createdAt DESC")
    fun observeBookmarkedMessages(): Flow<List<MessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessage(message: MessageEntity)

    @Query("DELETE FROM messages WHERE id = :id")
    suspend fun deleteMessage(id: String)

    @Query("DELETE FROM messages WHERE conversationId = :conversationId")
    suspend fun deleteMessagesForConversation(conversationId: String)

    @Query("SELECT * FROM queued_prompts ORDER BY createdAt ASC")
    fun observeQueuedPrompts(): Flow<List<QueuedPromptEntity>>

    @Query("SELECT * FROM queued_prompts WHERE status IN ('QUEUED', 'RUNNING', 'PAUSED') ORDER BY createdAt ASC")
    suspend fun getPendingQueuedPromptsOnce(): List<QueuedPromptEntity>

    @Query("SELECT * FROM queued_prompts WHERE id = :id")
    suspend fun getQueuedPrompt(id: String): QueuedPromptEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertQueuedPrompt(prompt: QueuedPromptEntity)

    @Query("DELETE FROM queued_prompts WHERE id = :id")
    suspend fun deleteQueuedPrompt(id: String)
}

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY isArchived ASC, updatedAt DESC")
    fun observeProjects(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects WHERE id = :id")
    suspend fun getProject(id: String): ProjectEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProject(project: ProjectEntity)

    @Query("DELETE FROM projects WHERE id = :id")
    suspend fun deleteProject(id: String)

    @Query("SELECT * FROM project_files WHERE projectId = :projectId ORDER BY relativePath ASC")
    fun observeProjectFiles(projectId: String): Flow<List<ProjectFileEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFiles(files: List<ProjectFileEntity>)

    @Query("DELETE FROM project_files WHERE projectId = :projectId")
    suspend fun clearProjectFiles(projectId: String)
}

@Dao
interface AgentDao {
    @Query("SELECT * FROM agents ORDER BY isBuiltIn DESC, name ASC")
    fun observeAgents(): Flow<List<AgentEntity>>

    @Query("SELECT * FROM agents")
    suspend fun getAgentsOnce(): List<AgentEntity>

    @Query("SELECT * FROM agents WHERE id = :id")
    suspend fun getAgent(id: String): AgentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAgent(agent: AgentEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAgents(agents: List<AgentEntity>)

    @Query("DELETE FROM agents WHERE id = :id AND isBuiltIn = 0")
    suspend fun deleteCustomAgent(id: String)

    @Query("SELECT * FROM agent_teams ORDER BY createdAt DESC")
    fun observeTeams(): Flow<List<AgentTeamEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTeam(team: AgentTeamEntity)

    @Query("DELETE FROM agent_teams WHERE id = :id")
    suspend fun deleteTeam(id: String)

    @Query("SELECT * FROM agent_tasks ORDER BY updatedAt DESC")
    fun observeTasks(): Flow<List<AgentTaskEntity>>

    @Query("SELECT * FROM agent_tasks WHERE status IN ('RUNNING', 'PAUSED', 'QUEUED', 'AWAITING_APPROVAL')")
    suspend fun getUnfinishedTasks(): List<AgentTaskEntity>

    @Query("SELECT * FROM agent_tasks WHERE id = :id")
    suspend fun getTask(id: String): AgentTaskEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTask(task: AgentTaskEntity)

    @Query("DELETE FROM agent_tasks WHERE id = :id")
    suspend fun deleteTask(id: String)

    @Query("SELECT * FROM task_checkpoints WHERE taskId = :taskId ORDER BY stepIndex DESC LIMIT 1")
    suspend fun getLatestCheckpoint(taskId: String): TaskCheckpointEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCheckpoint(checkpoint: TaskCheckpointEntity)
}

@Dao
interface ExtensionDao {
    @Query("SELECT * FROM skills ORDER BY isFavorite DESC, name ASC")
    fun observeSkills(): Flow<List<SkillEntity>>

    @Query("SELECT * FROM skills WHERE id = :id")
    suspend fun getSkill(id: String): SkillEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSkill(skill: SkillEntity)

    @Query("DELETE FROM skills WHERE id = :id")
    suspend fun deleteSkill(id: String)

    @Query("SELECT * FROM skill_versions WHERE skillId = :skillId ORDER BY recordedAt DESC")
    fun observeSkillVersions(skillId: String): Flow<List<SkillVersionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSkillVersion(version: SkillVersionEntity)

    @Query("SELECT * FROM plugins ORDER BY name ASC")
    fun observePlugins(): Flow<List<PluginEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlugin(plugin: PluginEntity)

    @Query("DELETE FROM plugins WHERE id = :id")
    suspend fun deletePlugin(id: String)

    @Query("SELECT * FROM plugin_permissions WHERE pluginId = :pluginId")
    fun observePluginPermissions(pluginId: String): Flow<List<PluginPermissionEntity>>

    @Query("SELECT * FROM plugin_permissions WHERE pluginId = :pluginId")
    suspend fun getPluginPermissionsOnce(pluginId: String): List<PluginPermissionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPermissions(permissions: List<PluginPermissionEntity>)

    @Query("SELECT * FROM mcp_servers ORDER BY name ASC")
    fun observeMcpServers(): Flow<List<MCPServerEntity>>

    @Query("SELECT * FROM mcp_servers WHERE id = :id")
    suspend fun getMcpServer(id: String): MCPServerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMcpServer(server: MCPServerEntity)

    @Query("DELETE FROM mcp_servers WHERE id = :id")
    suspend fun deleteMcpServer(id: String)

    @Query("SELECT * FROM tool_definitions ORDER BY name ASC")
    fun observeToolDefinitions(): Flow<List<ToolDefinitionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTools(tools: List<ToolDefinitionEntity>)

    @Query("SELECT * FROM tool_executions ORDER BY executedAt DESC LIMIT 100")
    fun observeToolExecutions(): Flow<List<ToolExecutionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertToolExecution(exec: ToolExecutionEntity)
}

@Dao
interface WorkflowDao {
    @Query("SELECT * FROM workflows ORDER BY updatedAt DESC")
    fun observeWorkflows(): Flow<List<WorkflowEntity>>

    @Query("SELECT * FROM workflows WHERE id = :id")
    suspend fun getWorkflow(id: String): WorkflowEntity?

    @Query("SELECT * FROM workflows WHERE LOWER(name) = LOWER(:name) LIMIT 1")
    suspend fun getWorkflowByName(name: String): WorkflowEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWorkflow(workflow: WorkflowEntity)

    @Query("DELETE FROM workflows WHERE id = :id")
    suspend fun deleteWorkflow(id: String)

    @Query("SELECT * FROM workflow_nodes WHERE workflowId = :workflowId")
    fun observeNodes(workflowId: String): Flow<List<WorkflowNodeEntity>>

    @Query("SELECT * FROM workflow_nodes WHERE workflowId = :workflowId")
    suspend fun getNodesOnce(workflowId: String): List<WorkflowNodeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNodes(nodes: List<WorkflowNodeEntity>)

    @Query("DELETE FROM workflow_nodes WHERE workflowId = :workflowId")
    suspend fun clearNodesForWorkflow(workflowId: String)

    @Query("SELECT * FROM workflow_executions ORDER BY startedAt DESC LIMIT 50")
    fun observeExecutions(): Flow<List<WorkflowExecutionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertExecution(execution: WorkflowExecutionEntity)
}

@Dao
interface MemoryAndTelemetryDao {
    @Query("SELECT * FROM memory_entries ORDER BY importance DESC, updatedAt DESC LIMIT 150")
    fun observeMemoryEntries(): Flow<List<MemoryEntryEntity>>

    @Query("SELECT * FROM memory_entries WHERE (title LIKE '%' || :query || '%' OR content LIKE '%' || :query || '%' OR keywords LIKE '%' || :query || '%') LIMIT :limit")
    suspend fun searchMemoryProgressive(query: String, limit: Int = 12): List<MemoryEntryEntity>

    @Query("SELECT * FROM memory_entries WHERE scope = :scope AND scopeId = :scopeId ORDER BY importance DESC, updatedAt DESC LIMIT :limit")
    suspend fun getScopedMemory(scope: String, scopeId: String, limit: Int = 12): List<MemoryEntryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMemory(entry: MemoryEntryEntity)

    @Query("DELETE FROM memory_entries WHERE id = :id")
    suspend fun deleteMemory(id: String)

    @Query("SELECT * FROM notifications ORDER BY createdAt DESC LIMIT 100")
    fun observeNotifications(): Flow<List<NotificationEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNotification(notification: NotificationEntity)

    @Query("UPDATE notifications SET isRead = 1 WHERE id = :id")
    suspend fun markNotificationRead(id: String)

    @Query("SELECT * FROM execution_logs ORDER BY timestamp DESC LIMIT 300")
    fun observeLogs(): Flow<List<ExecutionLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLog(log: ExecutionLogEntity)

    @Query("DELETE FROM execution_logs WHERE timestamp < :olderThan")
    suspend fun pruneOldLogs(olderThan: Long)

    @Query("SELECT * FROM resource_snapshots ORDER BY recordedAt DESC LIMIT 60")
    fun observeSnapshots(): Flow<List<ResourceSnapshotEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSnapshot(snapshot: ResourceSnapshotEntity)

    @Query("DELETE FROM resource_snapshots WHERE recordedAt < :olderThan")
    suspend fun pruneOldSnapshots(olderThan: Long)

    @Query("SELECT * FROM backups ORDER BY createdAt DESC")
    fun observeBackups(): Flow<List<BackupEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBackup(backup: BackupEntity)

    @Query("DELETE FROM backups WHERE id = :id")
    suspend fun deleteBackup(id: String)

    @Query("SELECT * FROM project_memory_profiles")
    fun observeProjectMemoryProfiles(): Flow<List<ProjectMemoryProfileEntity>>

    @Query("SELECT * FROM project_memory_profiles WHERE projectId = :projectId")
    suspend fun getProjectMemoryProfile(projectId: String): ProjectMemoryProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProjectMemoryProfile(profile: ProjectMemoryProfileEntity)
}

@Dao
interface CloudDao {
    @Query("SELECT * FROM cloud_workspaces ORDER BY createdAt DESC")
    fun observeWorkspaces(): Flow<List<CloudWorkspaceEntity>>

    @Query("SELECT * FROM cloud_workspaces ORDER BY createdAt DESC")
    suspend fun getWorkspacesOnce(): List<CloudWorkspaceEntity>

    @Query("SELECT * FROM cloud_workspaces WHERE id = :id")
    suspend fun getWorkspace(id: String): CloudWorkspaceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWorkspace(workspace: CloudWorkspaceEntity)

    @Query("DELETE FROM cloud_workspaces WHERE id = :id")
    suspend fun deleteWorkspace(id: String)

    @Query("SELECT * FROM cloud_execution_logs ORDER BY executedAt DESC LIMIT 120")
    fun observeLogs(): Flow<List<CloudExecutionLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLog(log: CloudExecutionLogEntity)

    @Query("SELECT * FROM workflow_schedules ORDER BY workflowId ASC")
    fun observeWorkflowSchedules(): Flow<List<WorkflowScheduleEntity>>

    @Query("SELECT * FROM workflow_schedules WHERE isEnabled = 1")
    suspend fun getEnabledSchedulesOnce(): List<WorkflowScheduleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSchedule(schedule: WorkflowScheduleEntity)

    @Query("DELETE FROM workflow_schedules WHERE id = :id")
    suspend fun deleteSchedule(id: String)
}

@Dao
interface ExecutionDao {
    @Query("SELECT * FROM execution_sessions ORDER BY updatedAt DESC LIMIT 50")
    fun observeSessions(): Flow<List<ExecutionSessionEntity>>

    @Query("SELECT * FROM execution_sessions WHERE conversationId = :conversationId ORDER BY updatedAt DESC LIMIT 1")
    fun observeLatestSessionForConversation(conversationId: String): Flow<ExecutionSessionEntity?>

    @Query("SELECT * FROM execution_sessions WHERE id = :id")
    suspend fun getSession(id: String): ExecutionSessionEntity?

    @Query("SELECT * FROM execution_sessions WHERE conversationId = :conversationId ORDER BY updatedAt DESC LIMIT 1")
    suspend fun getLatestSessionForConversation(conversationId: String): ExecutionSessionEntity?

    @Query("SELECT * FROM execution_sessions WHERE status IN ('ACTIVE', 'PAUSED') ORDER BY updatedAt DESC")
    suspend fun getRecoverableSessionsOnce(): List<ExecutionSessionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(session: ExecutionSessionEntity)

    @Query("SELECT * FROM execution_tasks WHERE sessionId = :sessionId ORDER BY sequenceOrder ASC, createdAt ASC")
    fun observeTasksForSession(sessionId: String): Flow<List<ExecutionTaskEntity>>

    @Query("SELECT * FROM execution_tasks WHERE sessionId = :sessionId ORDER BY sequenceOrder ASC, createdAt ASC")
    suspend fun getTasksForSessionOnce(sessionId: String): List<ExecutionTaskEntity>

    @Query("SELECT * FROM execution_tasks WHERE id = :id")
    suspend fun getTask(id: String): ExecutionTaskEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTask(task: ExecutionTaskEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTasks(tasks: List<ExecutionTaskEntity>)

    @Query("SELECT * FROM execution_cycle_logs WHERE sessionId = :sessionId ORDER BY cycleNumber ASC, createdAt ASC")
    fun observeCycleLogs(sessionId: String): Flow<List<ExecutionCycleLogEntity>>

    @Query("SELECT * FROM execution_cycle_logs WHERE sessionId = :sessionId ORDER BY cycleNumber ASC, createdAt ASC")
    suspend fun getCycleLogsOnce(sessionId: String): List<ExecutionCycleLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCycleLog(log: ExecutionCycleLogEntity)
}


