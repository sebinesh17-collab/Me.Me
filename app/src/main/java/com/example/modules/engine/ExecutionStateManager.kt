package com.example.modules.engine

import com.example.modules.core.database.ExecutionCycleLogEntity
import com.example.modules.core.database.ExecutionDao
import com.example.modules.core.database.ExecutionSessionEntity
import com.example.modules.core.database.ExecutionTaskEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import java.util.UUID

data class QueueProgressSummary(
    val total: Int,
    val completed: Int,
    val running: Int,
    val pending: Int,
    val paused: Int,
    val failed: Int,
    val blocked: Int,
    val cancelled: Int
) {
    val remaining: Int get() = pending + running + paused + blocked + failed
    val isAllFinishedCleanly: Boolean get() = total > 0 && completed == total
}

class PersistentTaskQueue(
    private val executionDao: ExecutionDao
) {
    private val queueMutex = Mutex()

    fun observeTasks(sessionId: String): Flow<List<ExecutionTaskEntity>> =
        executionDao.observeTasksForSession(sessionId)

    suspend fun getTasks(sessionId: String): List<ExecutionTaskEntity> =
        executionDao.getTasksForSessionOnce(sessionId)

    suspend fun enqueueInitialPlan(sessionId: String, plannedTasks: List<ExecutionTaskEntity>): List<ExecutionTaskEntity> =
        queueMutex.withLock {
            val existing = executionDao.getTasksForSessionOnce(sessionId)
            val existingKeys = existing.map { normalizeKey(it.title, it.category) }.toMutableSet()
            val toInsert = mutableListOf<ExecutionTaskEntity>()
            var nextOrder = (existing.maxOfOrNull { it.sequenceOrder } ?: -1) + 1

            for (task in plannedTasks) {
                val key = normalizeKey(task.title, task.category)
                if (key in existingKeys) continue
                existingKeys.add(key)
                toInsert.add(
                    task.copy(
                        sessionId = sessionId,
                        sequenceOrder = if (task.sequenceOrder >= 0 && existing.isEmpty()) task.sequenceOrder else nextOrder++
                    )
                )
            }
            if (toInsert.isNotEmpty()) {
                executionDao.upsertTasks(toInsert)
            }
            executionDao.getTasksForSessionOnce(sessionId)
        }

    suspend fun appendDynamicTask(task: ExecutionTaskEntity, allowDuplicateTitle: Boolean = false): ExecutionTaskEntity =
        queueMutex.withLock {
            val existing = executionDao.getTasksForSessionOnce(task.sessionId)
            if (!allowDuplicateTitle) {
                val match = existing.firstOrNull {
                    normalizeKey(it.title, it.category) == normalizeKey(task.title, task.category) &&
                        it.status in setOf("PENDING", "RUNNING", "PAUSED")
                }
                if (match != null) return@withLock match
            }
            val nextOrder = (existing.maxOfOrNull { it.sequenceOrder } ?: -1) + 1
            val finalTask = task.copy(sequenceOrder = nextOrder, updatedAt = System.currentTimeMillis())
            executionDao.upsertTask(finalTask)
            finalTask
        }

    suspend fun nextExecutableTask(sessionId: String): ExecutionTaskEntity? = queueMutex.withLock {
        val all = executionDao.getTasksForSessionOnce(sessionId)
        val completedIds = all.filter { it.status == "COMPLETED" }.map { it.id }.toSet()

        // Prefer already-PENDING or PAUSED tasks whose dependencies are satisfied
        val candidates = all.filter { it.status == "PENDING" || it.status == "PAUSED" }
        for (task in candidates) {
            val deps = parseIdList(task.dependsOnIdsJson)
            if (deps.all { it in completedIds }) {
                return@withLock task
            }
        }
        // Fallback: retryable FAILED task if nothing else is ready
        all.firstOrNull { it.status == "FAILED" && it.retryCount < it.maxRetries }
    }

    suspend fun markRunning(taskId: String): ExecutionTaskEntity? = queueMutex.withLock {
        val task = executionDao.getTask(taskId) ?: return@withLock null
        val updated = task.copy(status = "RUNNING", errorMessage = null, updatedAt = System.currentTimeMillis())
        executionDao.upsertTask(updated)
        updated
    }

    suspend fun markCompleted(taskId: String, summary: String, verificationNote: String = "Verified"): ExecutionTaskEntity? =
        queueMutex.withLock {
            val task = executionDao.getTask(taskId) ?: return@withLock null
            val updated = task.copy(
                status = "COMPLETED",
                resultSummary = summary.take(1200),
                errorMessage = null,
                verificationNote = verificationNote,
                updatedAt = System.currentTimeMillis()
            )
            executionDao.upsertTask(updated)
            updated
        }

    suspend fun markFailedForRetry(taskId: String, error: String): ExecutionTaskEntity? = queueMutex.withLock {
        val task = executionDao.getTask(taskId) ?: return@withLock null
        val nextRetry = task.retryCount + 1
        val canRetry = nextRetry <= task.maxRetries
        val updated = task.copy(
            status = if (canRetry) "PENDING" else "FAILED",
            retryCount = nextRetry,
            errorMessage = error.take(600),
            updatedAt = System.currentTimeMillis()
        )
        executionDao.upsertTask(updated)
        updated
    }

    suspend fun addDependency(taskId: String, prerequisiteTaskId: String) = queueMutex.withLock {
        val task = executionDao.getTask(taskId) ?: return@withLock
        val deps = parseIdList(task.dependsOnIdsJson).toMutableList()
        if (prerequisiteTaskId !in deps && prerequisiteTaskId != taskId) {
            deps.add(prerequisiteTaskId)
            executionDao.upsertTask(
                task.copy(
                    dependsOnIdsJson = JSONArray(deps).toString(),
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun pauseActiveTasks(sessionId: String) = queueMutex.withLock {
        val tasks = executionDao.getTasksForSessionOnce(sessionId)
        val now = System.currentTimeMillis()
        val toUpdate = tasks.filter { it.status == "RUNNING" }.map {
            it.copy(status = "PAUSED", updatedAt = now)
        }
        if (toUpdate.isNotEmpty()) executionDao.upsertTasks(toUpdate)
    }

    suspend fun requeueInterruptedTasks(sessionId: String): Int = queueMutex.withLock {
        val tasks = executionDao.getTasksForSessionOnce(sessionId)
        val now = System.currentTimeMillis()
        val toFix = tasks.filter { it.status == "RUNNING" || it.status == "PAUSED" }.map {
            it.copy(status = "PENDING", updatedAt = now)
        }
        if (toFix.isNotEmpty()) executionDao.upsertTasks(toFix)
        toFix.size
    }

    suspend fun summarize(sessionId: String): QueueProgressSummary {
        val all = executionDao.getTasksForSessionOnce(sessionId)
        return summarizeList(all)
    }

    fun summarizeList(all: List<ExecutionTaskEntity>): QueueProgressSummary = QueueProgressSummary(
        total = all.size,
        completed = all.count { it.status == "COMPLETED" },
        running = all.count { it.status == "RUNNING" },
        pending = all.count { it.status == "PENDING" },
        paused = all.count { it.status == "PAUSED" },
        failed = all.count { it.status == "FAILED" },
        blocked = all.count { it.status == "BLOCKED" },
        cancelled = all.count { it.status == "CANCELLED" }
    )

    private fun parseIdList(jsonStr: String): List<String> = runCatching {
        val arr = JSONArray(jsonStr)
        (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
    }.getOrDefault(emptyList())

    private fun normalizeKey(title: String, category: String): String =
        "${category.uppercase()}:${title.trim().lowercase().replace(Regex("\\s+"), " ")}"
}

class ExecutionStateManager(
    private val executionDao: ExecutionDao
) {
    val taskQueue = PersistentTaskQueue(executionDao)

    fun observeSessions(): Flow<List<ExecutionSessionEntity>> = executionDao.observeSessions()
    fun observeLatestSessionForConversation(conversationId: String): Flow<ExecutionSessionEntity?> =
        executionDao.observeLatestSessionForConversation(conversationId)

    fun observeTasks(sessionId: String): Flow<List<ExecutionTaskEntity>> = executionDao.observeTasksForSession(sessionId)
    fun observeCycleLogs(sessionId: String): Flow<List<ExecutionCycleLogEntity>> = executionDao.observeCycleLogs(sessionId)

    suspend fun createSession(
        conversationId: String,
        projectId: String?,
        rootRequest: String,
        maxCycles: Int,
        endlessMode: Boolean
    ): ExecutionSessionEntity {
        val session = ExecutionSessionEntity(
            id = "exec_" + UUID.randomUUID().toString().take(10),
            conversationId = conversationId,
            projectId = projectId,
            rootRequest = rootRequest,
            status = "ACTIVE",
            currentPhase = "DECOMPOSE",
            currentCycle = 0,
            maxCycles = maxCycles,
            endlessMode = endlessMode,
            activeAgentId = "agent_main_manager",
            activeAgentName = "Project Manager Agent",
            nextRecommendedAction = "Analyze request and decompose into specialized tasks"
        )
        executionDao.upsertSession(session)
        return session
    }

    suspend fun getSession(sessionId: String): ExecutionSessionEntity? = executionDao.getSession(sessionId)

    suspend fun getLatestRecoverableSessions(): List<ExecutionSessionEntity> =
        executionDao.getRecoverableSessionsOnce()

    suspend fun updateSession(session: ExecutionSessionEntity) {
        executionDao.upsertSession(session.copy(updatedAt = System.currentTimeMillis()))
    }

    suspend fun pauseSession(sessionId: String, reason: String = "Paused") {
        taskQueue.pauseActiveTasks(sessionId)
        val existing = executionDao.getSession(sessionId) ?: return
        executionDao.upsertSession(
            existing.copy(
                status = "PAUSED",
                lastCycleSummary = reason,
                nextRecommendedAction = "Resume interrupted session from checkpoint",
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun cancelSession(sessionId: String, reason: String = "Cancelled by owner") {
        taskQueue.pauseActiveTasks(sessionId)
        val existing = executionDao.getSession(sessionId) ?: return
        executionDao.upsertSession(
            existing.copy(
                status = "CANCELLED",
                lastCycleSummary = reason,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun markSessionCompleted(sessionId: String, report: String, summary: String) {
        val existing = executionDao.getSession(sessionId) ?: return
        executionDao.upsertSession(
            existing.copy(
                status = "COMPLETED",
                currentPhase = "REPORT",
                verificationPassed = true,
                finalReport = report,
                lastCycleSummary = summary,
                nextRecommendedAction = "Completed",
                lastError = null,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun markSessionFailed(sessionId: String, error: String) {
        val existing = executionDao.getSession(sessionId) ?: return
        executionDao.upsertSession(
            existing.copy(
                status = "FAILED",
                lastError = error.take(600),
                lastCycleSummary = "Failed: ${error.take(180)}",
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun appendCycleLog(
        sessionId: String,
        cycleNumber: Int,
        phase: String,
        agentId: String?,
        agentName: String,
        modelName: String,
        toolName: String?,
        actionSummary: String,
        toolResultSummary: String,
        errorsAndWarnings: String,
        nextRecommendedAction: String,
        status: String,
        durationMs: Long
    ): ExecutionCycleLogEntity {
        val log = ExecutionCycleLogEntity(
            id = "cyc_${sessionId}_${cycleNumber}_${UUID.randomUUID().toString().take(6)}",
            sessionId = sessionId,
            cycleNumber = cycleNumber,
            phase = phase,
            agentId = agentId,
            agentName = agentName,
            modelName = modelName,
            toolName = toolName,
            actionSummary = actionSummary.take(400),
            toolResultSummary = toolResultSummary.take(600),
            errorsAndWarnings = errorsAndWarnings.take(400),
            nextRecommendedAction = nextRecommendedAction.take(260),
            status = status,
            durationMs = durationMs
        )
        executionDao.insertCycleLog(log)
        return log
    }

    suspend fun getCycleLogs(sessionId: String): List<ExecutionCycleLogEntity> =
        executionDao.getCycleLogsOnce(sessionId)
}
