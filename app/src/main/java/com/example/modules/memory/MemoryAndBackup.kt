package com.example.modules.memory

import android.content.Context
import com.example.modules.core.database.AgentDao
import com.example.modules.core.database.ExtensionDao
import com.example.modules.core.database.MemoryAndTelemetryDao
import com.example.modules.core.database.MemoryEntryEntity
import com.example.modules.core.database.ProjectDao
import com.example.modules.core.database.BackupEntity
import com.example.modules.core.database.WorkflowDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class MemoryAndKnowledgeRepository(
    private val telemetryDao: MemoryAndTelemetryDao
) {
    fun observeRecentMemories(): Flow<List<MemoryEntryEntity>> = telemetryDao.observeMemoryEntries()

    suspend fun retrieveProgressiveContext(query: String, scope: String? = null, scopeId: String? = null, limit: Int = 8): List<MemoryEntryEntity> {
        val scoped = if (!scope.isNullOrBlank() && !scopeId.isNullOrBlank()) {
            telemetryDao.getScopedMemory(scope, scopeId, limit)
        } else emptyList()
        val matched = if (query.isNotBlank()) {
            telemetryDao.searchMemoryProgressive(query.trim().take(48), limit)
        } else emptyList()
        return (scoped + matched).distinctBy { it.id }.take(limit)
    }

    suspend fun saveMemory(
        scope: String,
        scopeId: String,
        title: String,
        content: String,
        keywords: String = "",
        importance: Int = 5
    ): MemoryEntryEntity {
        val entry = MemoryEntryEntity(
            id = "mem_" + UUID.randomUUID().toString().take(8),
            scope = scope,
            scopeId = scopeId,
            title = title.trim(),
            content = content.trim(),
            keywords = keywords.ifBlank { title },
            importance = importance.coerceIn(1, 10)
        )
        telemetryDao.upsertMemory(entry)
        return entry
    }

    suspend fun updateMemory(entry: MemoryEntryEntity) = telemetryDao.upsertMemory(entry.copy(updatedAt = System.currentTimeMillis()))
    suspend fun deleteMemory(id: String) = telemetryDao.deleteMemory(id)

    suspend fun compressScopeMemories(scope: String, scopeId: String): Int {
        val entries = telemetryDao.getScopedMemory(scope, scopeId, 20).filter { !it.isCompressed }
        if (entries.size < 3) return 0
        val digest = entries.joinToString("\n") { "- ${it.title}: ${it.content.take(160)}" }
        val summary = MemoryEntryEntity(
            id = "mem_cmp_${UUID.randomUUID().toString().take(8)}",
            scope = scope,
            scopeId = scopeId,
            title = "Compressed $scope Context (${entries.size} entries)",
            content = digest.take(2500),
            keywords = "compressed $scope",
            importance = 7,
            isCompressed = true
        )
        telemetryDao.upsertMemory(summary)
        entries.drop(1).forEach { telemetryDao.deleteMemory(it.id) }
        return entries.size
    }
}

class BackupManager(
    private val context: Context,
    private val projectDao: ProjectDao,
    private val agentDao: AgentDao,
    private val extensionDao: ExtensionDao,
    private val workflowDao: WorkflowDao,
    private val telemetryDao: MemoryAndTelemetryDao
) {
    private val backupsDir = File(context.filesDir, "backups").apply { mkdirs() }

    fun observeBackups(): Flow<List<BackupEntity>> = telemetryDao.observeBackups()

    suspend fun createWorkspaceBackup(name: String): BackupEntity = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("schemaVersion", 1)
            put("createdAt", System.currentTimeMillis())
            put("note", "API keys are intentionally excluded from plaintext backups for Keystore security.")
            put("agentsCount", agentDao.getAgentsOnce().size)
            put("memories", JSONArray().apply {
                telemetryDao.searchMemoryProgressive("", 100).forEach { m ->
                    put(JSONObject().apply {
                        put("id", m.id)
                        put("scope", m.scope)
                        put("scopeId", m.scopeId)
                        put("title", m.title)
                        put("content", m.content)
                        put("keywords", m.keywords)
                    })
                }
            })
        }
        val safeName = name.ifBlank { "devos_backup" }.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val file = File(backupsDir, "${safeName}_${System.currentTimeMillis()}.json")
        file.writeText(payload.toString(2))
        val entity = BackupEntity(
            id = "bkp_" + UUID.randomUUID().toString().take(8),
            name = name.ifBlank { file.name },
            filePath = file.absolutePath,
            sizeBytes = file.length(),
            includesSecrets = false
        )
        telemetryDao.insertBackup(entity)
        entity
    }

    suspend fun deleteBackup(backup: BackupEntity) = withContext(Dispatchers.IO) {
        File(backup.filePath).delete()
        telemetryDao.deleteBackup(backup.id)
    }

    suspend fun restoreMemoriesFromJson(rawJson: String): Int = withContext(Dispatchers.IO) {
        val obj = JSONObject(rawJson)
        val arr = obj.optJSONArray("memories") ?: return@withContext 0
        var count = 0
        for (i in 0 until arr.length()) {
            val m = arr.getJSONObject(i)
            telemetryDao.upsertMemory(
                MemoryEntryEntity(
                    id = m.optString("id").ifBlank { UUID.randomUUID().toString() },
                    scope = m.optString("scope", "KNOWLEDGE"),
                    scopeId = m.optString("scopeId", "global"),
                    title = m.optString("title", "Restored Entry"),
                    content = m.optString("content"),
                    keywords = m.optString("keywords")
                )
            )
            count++
        }
        count
    }
}
