package com.example.modules.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        UserSettingsEntity::class,
        AIProviderEntity::class,
        AIModelEntity::class,
        ConversationEntity::class,
        MessageEntity::class,
        ProjectEntity::class,
        ProjectFileEntity::class,
        AgentEntity::class,
        AgentTeamEntity::class,
        AgentTaskEntity::class,
        TaskCheckpointEntity::class,
        SkillEntity::class,
        SkillVersionEntity::class,
        PluginEntity::class,
        PluginPermissionEntity::class,
        MCPServerEntity::class,
        WorkflowEntity::class,
        WorkflowNodeEntity::class,
        WorkflowExecutionEntity::class,
        ToolDefinitionEntity::class,
        ToolExecutionEntity::class,
        MemoryEntryEntity::class,
        NotificationEntity::class,
        ExecutionLogEntity::class,
        ResourceSnapshotEntity::class,
        APIUsageEntity::class,
        BackupEntity::class,
        CloudWorkspaceEntity::class,
        CloudExecutionLogEntity::class,
        ProjectMemoryProfileEntity::class,
        WorkflowScheduleEntity::class,
        QueuedPromptEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class DevOSDatabase : RoomDatabase() {
    abstract fun settingsDao(): SettingsDao
    abstract fun aiProviderDao(): AIProviderDao
    abstract fun chatDao(): ChatDao
    abstract fun projectDao(): ProjectDao
    abstract fun agentDao(): AgentDao
    abstract fun extensionDao(): ExtensionDao
    abstract fun workflowDao(): WorkflowDao
    abstract fun memoryAndTelemetryDao(): MemoryAndTelemetryDao
    abstract fun cloudDao(): CloudDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_messages_conversationId ON messages(conversationId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_memory_scope ON memory_entries(scope, scopeId)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `cloud_workspaces` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `serverUrl` TEXT NOT NULL,
                        `encryptedAuthToken` TEXT NOT NULL,
                        `tokenPreview` TEXT NOT NULL,
                        `workspaceId` TEXT NOT NULL,
                        `containerImage` TEXT NOT NULL,
                        `envVarsEncryptedJson` TEXT NOT NULL,
                        `isConnected` INTEGER NOT NULL,
                        `lastLatencyMs` INTEGER NOT NULL,
                        `lastSyncAt` INTEGER,
                        `lastError` TEXT,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `cloud_execution_logs` (
                        `id` TEXT NOT NULL,
                        `workspaceId` TEXT NOT NULL,
                        `projectId` TEXT,
                        `operation` TEXT NOT NULL,
                        `commandOrPath` TEXT NOT NULL,
                        `exitCode` INTEGER NOT NULL,
                        `outputLog` TEXT NOT NULL,
                        `artifactUrl` TEXT,
                        `durationMs` INTEGER NOT NULL,
                        `status` TEXT NOT NULL,
                        `executedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `project_memory_profiles` (
                        `projectId` TEXT NOT NULL,
                        `languagesJson` TEXT NOT NULL,
                        `frameworksJson` TEXT NOT NULL,
                        `dependenciesJson` TEXT NOT NULL,
                        `buildConfigSummary` TEXT NOT NULL,
                        `knownBugsJson` TEXT NOT NULL,
                        `decisionsSummary` TEXT NOT NULL,
                        `lastBuildStatus` TEXT NOT NULL,
                        `completionPct` INTEGER NOT NULL,
                        `lastIndexedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`projectId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `workflow_schedules` (
                        `id` TEXT NOT NULL,
                        `workflowId` TEXT NOT NULL,
                        `triggerType` TEXT NOT NULL,
                        `intervalMinutes` INTEGER NOT NULL,
                        `isEnabled` INTEGER NOT NULL,
                        `lastRunAt` INTEGER,
                        `lastStatus` TEXT NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `user_settings` ADD COLUMN `allowLowBatteryExecution` INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE `user_settings` ADD COLUMN `endlessModeDefault` INTEGER NOT NULL DEFAULT 1")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `queued_prompts` (
                        `id` TEXT NOT NULL,
                        `conversationId` TEXT NOT NULL,
                        `projectId` TEXT,
                        `title` TEXT NOT NULL,
                        `promptText` TEXT NOT NULL,
                        `researchFilePathsJson` TEXT NOT NULL,
                        `endlessMode` INTEGER NOT NULL,
                        `status` TEXT NOT NULL,
                        `currentIteration` INTEGER NOT NULL,
                        `lastStepSummary` TEXT NOT NULL,
                        `error` TEXT,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        fun build(context: Context): DevOSDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                DevOSDatabase::class.java,
                "devos_workstation.db"
            )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()
        }

        fun buildInMemory(context: Context): DevOSDatabase {
            return Room.inMemoryDatabaseBuilder(
                context.applicationContext,
                DevOSDatabase::class.java
            ).allowMainThreadQueries().build()
        }
    }
}
