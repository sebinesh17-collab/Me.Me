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
        BackupEntity::class
    ],
    version = 1,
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

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_messages_conversationId ON messages(conversationId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_memory_scope ON memory_entries(scope, scopeId)")
            }
        }

        fun build(context: Context): DevOSDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                DevOSDatabase::class.java,
                "devos_workstation.db"
            )
                .addMigrations(MIGRATION_1_2)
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
