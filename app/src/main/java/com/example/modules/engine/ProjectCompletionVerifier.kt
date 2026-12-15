package com.example.modules.engine

import com.example.modules.codeeditor.CodeEditorEngine
import com.example.modules.core.database.ExecutionTaskEntity
import com.example.modules.core.database.ProjectEntity
import com.example.modules.project.ProjectWorkspaceManager
import java.io.File

data class VerificationOutcome(
    val passed: Boolean,
    val reason: String,
    val issues: List<String> = emptyList(),
    val affectedFiles: List<String> = emptyList(),
    val recommendedAction: String = ""
)

class ProjectCompletionVerifier(
    private val projectManager: ProjectWorkspaceManager
) {
    fun isPrematureCompletionClaim(rawText: String): Boolean {
        val lower = rawText.lowercase()
        val signals = listOf(
            "i'm done",
            "i am done",
            "task is complete",
            "project is complete",
            "all done",
            "completed everything",
            "finished all tasks",
            "nothing left to do"
        )
        return signals.any { lower.contains(it) }
    }

    suspend fun verify(
        tasks: List<ExecutionTaskEntity>,
        project: ProjectEntity?,
        requireWorkspaceFiles: Boolean = false
    ): VerificationOutcome {
        val issues = mutableListOf<String>()
        val affectedFiles = mutableListOf<String>()

        // 1. Check unfinished / failed tasks
        val pendingTasks = tasks.filter { it.status in setOf("PENDING", "RUNNING", "PAUSED", "BLOCKED") }
        val failedTasks = tasks.filter { it.status == "FAILED" }
        if (pendingTasks.isNotEmpty()) {
            issues.add("${pendingTasks.size} task(s) remain unfinished (next: '${pendingTasks.first().title}').")
        }
        if (failedTasks.isNotEmpty()) {
            issues.add("${failedTasks.size} task(s) failed and require recovery (e.g. '${failedTasks.first().title}').")
        }
        if (tasks.isEmpty()) {
            issues.add("No execution tasks were completed.")
        }

        // 2. Check workspace existence and static diagnostics across ALL workspace source files
        if (project != null) {
            val root = File(project.rootPath)
            val sourceFiles = if (root.exists()) {
                root.walkTopDown()
                    .filter {
                        it.isFile &&
                            !it.path.contains("${File.separator}.devos-git${File.separator}") &&
                            !it.path.contains("${File.separator}builds${File.separator}")
                    }
                    .toList()
            } else emptyList()

            if (requireWorkspaceFiles && sourceFiles.isEmpty()) {
                issues.add("Workspace '${project.name}' contains no files.")
            }

            var staticErrors = 0
            for (file in sourceFiles) {
                if (file.length() > 256_000) continue
                val rel = file.relativeTo(root).path
                val lang = projectManager.detectLanguage(file.name)
                val diags = CodeEditorEngine.runStaticDiagnostics(file.readText(), lang)
                diags.filter { it.severity == "ERROR" }.forEach { d ->
                    staticErrors++
                    affectedFiles.add(rel)
                    if (issues.size < 20) {
                        issues.add("$rel:${d.line} [ERROR] ${d.message}")
                    }
                }
            }
            if (staticErrors > 0) {
                return VerificationOutcome(
                    passed = false,
                    reason = "Workspace has $staticErrors static diagnostic error(s) that must be fixed.",
                    issues = issues,
                    affectedFiles = affectedFiles.distinct(),
                    recommendedAction = "Assign Debugging Agent to fix static errors in ${affectedFiles.distinct().take(3).joinToString()}"
                )
            }
        }

        if (issues.isNotEmpty()) {
            val nextTitle = pendingTasks.firstOrNull()?.title ?: failedTasks.firstOrNull()?.title ?: "Complete project"
            return VerificationOutcome(
                passed = false,
                reason = issues.first(),
                issues = issues,
                affectedFiles = affectedFiles.distinct(),
                recommendedAction = "Continue autonomous execution on: $nextTitle"
            )
        }

        return VerificationOutcome(
            passed = true,
            reason = "All ${tasks.size} task(s) completed with 0 workspace diagnostic errors.",
            issues = emptyList(),
            recommendedAction = "Deliver verified completion report"
        )
    }
}
