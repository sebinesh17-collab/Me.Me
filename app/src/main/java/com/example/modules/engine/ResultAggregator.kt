package com.example.modules.engine

import com.example.modules.chat.AgentToolTrace
import com.example.modules.core.database.ExecutionCycleLogEntity
import com.example.modules.core.database.ExecutionTaskEntity

class ResultAggregator {
    private val allTraces = mutableListOf<AgentToolTrace>()
    private val modifiedFiles = LinkedHashSet<String>()
    private val cycleSummaries = mutableListOf<String>()

    var lastWriteTimestampMs: Long = 0L
        private set
    var lastCleanDiagnosticsTimestampMs: Long = 0L
        private set
    var lastVerifiedBuildTimestampMs: Long = 0L
        private set
    var createdAgentsCount: Int = 0
        private set
    var createdWorkflowsCount: Int = 0
        private set

    fun recordTrace(trace: AgentToolTrace, touchedPathsFromBatch: List<String> = emptyList()) {
        allTraces.add(trace)
        val tool = trace.toolName.lowercase()
        if (trace.status == "SUCCESS") {
            when (tool) {
                "write_file", "patch_file" -> {
                    trace.filePath?.let { modifiedFiles.add(it) }
                    lastWriteTimestampMs = System.currentTimeMillis()
                }
                "batch_write_files" -> {
                    touchedPathsFromBatch.forEach { modifiedFiles.add(it) }
                    trace.filePath?.let { modifiedFiles.add(it) }
                    lastWriteTimestampMs = System.currentTimeMillis()
                }
                "run_diagnostics" -> {
                    lastCleanDiagnosticsTimestampMs = System.currentTimeMillis()
                }
                "build_and_verify_app" -> {
                    lastCleanDiagnosticsTimestampMs = System.currentTimeMillis()
                    lastVerifiedBuildTimestampMs = System.currentTimeMillis()
                }
                "create_agent" -> createdAgentsCount++
                "create_workflow" -> createdWorkflowsCount++
            }
        }
    }

    fun recordCycleSummary(summary: String) {
        if (summary.isNotBlank()) cycleSummaries.add(summary)
    }

    fun getAllTraces(): List<AgentToolTrace> = allTraces.toList()
    fun getModifiedFiles(): List<String> = modifiedFiles.toList()
    fun getRecentCycleDigests(limit: Int = 8): String =
        cycleSummaries.takeLast(limit).joinToString("\n") { "- $it" }

    fun hasVerificationSinceLastWrite(): Boolean {
        if (lastWriteTimestampMs == 0L) return true
        return lastCleanDiagnosticsTimestampMs >= lastWriteTimestampMs
    }

    fun buildFinalCompletionReport(
        rootRequest: String,
        architectureSummary: String,
        tasks: List<ExecutionTaskEntity>,
        cycleLogs: List<ExecutionCycleLogEntity>,
        verification: VerificationOutcome,
        totalTokens: Int,
        totalCostUsd: Double
    ): String = buildString {
        append("## Autonomous Engineering Completion Report\n\n")
        append("**Objective:** ${rootRequest.take(300)}\n")
        if (architectureSummary.isNotBlank()) {
            append("**Architecture:** $architectureSummary\n")
        }
        append("**Verification Status:** ${if (verification.passed) "PASSED (0 workspace errors)" else "PARTIAL (${verification.reason})"}\n")
        append("**Cycles Executed:** ${cycleLogs.size} | **Tasks Completed:** ${tasks.count { it.status == "COMPLETED" }}/${tasks.size}\n")
        if (totalTokens > 0) {
            append("**Token Usage:** $totalTokens tokens (\$${"%.4f".format(totalCostUsd)})\n")
        }

        if (modifiedFiles.isNotEmpty()) {
            append("\n### Files Created / Modified (${modifiedFiles.size})\n")
            modifiedFiles.take(40).forEach { f -> append("- `$f`\n") }
            if (modifiedFiles.size > 40) append("- ... and ${modifiedFiles.size - 40} more file(s)\n")
        }

        append("\n### Task Checklist\n")
        tasks.take(30).forEach { t ->
            val icon = when (t.status) {
                "COMPLETED" -> "[DONE]"
                "FAILED" -> "[FAILED]"
                "PAUSED" -> "[PAUSED]"
                else -> "[${t.status}]"
            }
            append("- $icon **${t.title}** (${t.assignedAgentName})")
            if (t.resultSummary.isNotBlank()) append(" — ${t.resultSummary.lines().first().take(120)}")
            append("\n")
        }
        if (tasks.size > 30) {
            append("- ... plus ${tasks.size - 30} additional completed task(s).\n")
        }

        if (verification.issues.isNotEmpty()) {
            append("\n### Diagnostics & Notes\n")
            verification.issues.take(10).forEach { append("- $it\n") }
        }
    }
}
