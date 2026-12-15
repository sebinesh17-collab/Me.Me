package com.example.modules.engine

import com.example.modules.chat.AgentLoopLiveProgress
import com.example.modules.chat.AgentToolTrace
import com.example.modules.core.database.ExecutionCycleLogEntity
import com.example.modules.core.database.ExecutionTaskEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LiveExecutionTelemetry(
    val sessionId: String? = null,
    val conversationId: String? = null,
    val phase: String = "IDLE", // PLAN, DECOMPOSE, ARCHITECT, SPAWN, EXECUTE, TEST, VERIFY, RECOVER, REPORT
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val endlessMode: Boolean = true,
    val currentCycle: Int = 0,
    val maxCycles: Int = 200,
    val waveNumber: Int = 1,
    val startedAtMs: Long = 0L,
    val activeAgentId: String? = null,
    val activeAgentName: String = "Project Manager Agent",
    val activeModelName: String = "",
    val activeToolName: String? = null,
    val currentActivity: String = "",
    val currentThoughtPreview: String = "",
    val completedTasksCount: Int = 0,
    val remainingTasksCount: Int = 0,
    val failedTasksCount: Int = 0,
    val totalTasksCount: Int = 0,
    val nextRecommendedAction: String = "",
    val lastError: String? = null,
    val touchedFilesCount: Int = 0,
    val recentFiles: List<String> = emptyList(),
    val recentTraces: List<AgentToolTrace> = emptyList(),
    val tasks: List<ExecutionTaskEntity> = emptyList(),
    val timeline: List<ExecutionCycleLogEntity> = emptyList(),
    val tokensUsed: Int = 0,
    val estimatedCostUsd: Double = 0.0
) {
    fun toLegacyLiveProgress(): AgentLoopLiveProgress = AgentLoopLiveProgress(
        isRunning = isRunning,
        currentIteration = currentCycle,
        maxIterations = maxCycles,
        endlessMode = endlessMode,
        waveNumber = waveNumber,
        startedAtMs = startedAtMs,
        activeModelName = activeModelName,
        statusLabel = currentActivity.ifBlank { "$phase · $activeAgentName" },
        stageLabel = phase,
        currentThoughtPreview = currentThoughtPreview,
        recentFileEvents = recentFiles.takeLast(12),
        recentTraces = recentTraces,
        touchedFilesCount = touchedFilesCount,
        createdAgentsCount = 0,
        createdWorkflowsCount = 0,
        tokensUsed = tokensUsed
    )
}

class ExecutionMonitor {
    private val _telemetry = MutableStateFlow(LiveExecutionTelemetry())
    val telemetry: StateFlow<LiveExecutionTelemetry> = _telemetry.asStateFlow()

    fun update(transform: (LiveExecutionTelemetry) -> LiveExecutionTelemetry) {
        _telemetry.value = transform(_telemetry.value)
    }

    fun publish(snapshot: LiveExecutionTelemetry) {
        _telemetry.value = snapshot
    }

    fun reset() {
        _telemetry.value = LiveExecutionTelemetry()
    }
}
