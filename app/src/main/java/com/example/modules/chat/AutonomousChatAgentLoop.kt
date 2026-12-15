package com.example.modules.chat

import android.content.Context
import com.example.modules.aiprovider.AIProviderClient
import com.example.modules.aiprovider.ChatPromptMessage
import com.example.modules.aiprovider.StreamChunk
import com.example.modules.cloud.CloudWorkspaceManager
import com.example.modules.codeeditor.CodeEditorEngine
import com.example.modules.core.database.AIModelEntity
import com.example.modules.core.database.AIProviderDao
import com.example.modules.core.database.AIProviderEntity
import com.example.modules.core.database.APIUsageEntity
import com.example.modules.core.database.AgentDao
import com.example.modules.core.database.AgentEntity
import com.example.modules.core.database.AgentTaskEntity
import com.example.modules.core.database.AgentTeamEntity
import com.example.modules.core.database.ChatDao
import com.example.modules.core.database.ConversationEntity
import com.example.modules.core.database.ExecutionLogEntity
import com.example.modules.core.database.ExtensionDao
import com.example.modules.core.database.MemoryAndTelemetryDao
import com.example.modules.core.database.MessageEntity
import com.example.modules.core.database.ProjectDao
import com.example.modules.core.database.ProjectEntity
import com.example.modules.core.database.SettingsDao
import com.example.modules.core.database.ToolExecutionEntity
import com.example.modules.core.database.WorkflowDao
import com.example.modules.core.database.WorkflowEntity
import com.example.modules.core.database.WorkflowNodeEntity
import com.example.modules.git.LocalGitWorkspaceEngine
import com.example.modules.memory.MemoryAndKnowledgeRepository
import com.example.modules.modelrouter.ChatMode
import com.example.modules.modelrouter.ModelRouter
import com.example.modules.modelrouter.RoutingRequest
import com.example.modules.orchestrator.AgentOrchestrator
import com.example.modules.project.ProjectWorkspaceManager
import com.example.modules.resource.ResourcePolicyEngine
import com.example.modules.terminal.LocalTerminalEngine
import com.example.modules.terminal.TermuxBridge
import com.example.modules.workflow.WorkflowEdge
import com.example.modules.workflow.WorkflowEngine
import com.example.modules.workflow.WorkflowNodeType
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.isActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@Serializable
data class AgentToolTrace(
    val stepIndex: Int,
    val toolName: String,
    val argsSummary: String,
    val status: String, // RUNNING, SUCCESS, ERROR
    val outputSummary: String,
    val durationMs: Long = 0L,
    val projectId: String? = null,
    val filePath: String? = null,
    val agentId: String? = null,
    val taskId: String? = null,
    val workflowId: String? = null,
    val bundlePath: String? = null
)

data class ParsedToolCall(
    val tool: String,
    val args: JsonObject
)

data class PendingToolApproval(
    val id: String = UUID.randomUUID().toString(),
    val toolName: String,
    val argsSummary: String,
    val reason: String
)

data class ToolExecutionOutcome(
    val toolName: String,
    val success: Boolean,
    val output: String,
    val argsSummary: String,
    val durationMs: Long = 0L,
    val projectId: String? = null,
    val filePath: String? = null,
    val agentId: String? = null,
    val taskId: String? = null,
    val workflowId: String? = null,
    val bundlePath: String? = null
)

data class AgentLoopLiveProgress(
    val isRunning: Boolean = false,
    val currentIteration: Int = 0,
    val maxIterations: Int = 12,
    val endlessMode: Boolean = false,
    val waveNumber: Int = 1,
    val startedAtMs: Long = 0L,
    val activeModelName: String = "",
    val statusLabel: String = "",
    val stageLabel: String = "PLAN",
    val currentThoughtPreview: String = "",
    val recentFileEvents: List<String> = emptyList(),
    val recentTraces: List<AgentToolTrace> = emptyList(),
    val touchedFilesCount: Int = 0,
    val createdAgentsCount: Int = 0,
    val createdWorkflowsCount: Int = 0,
    val tokensUsed: Int = 0
)

object ToolCallParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val blockRegex = Regex("```(tool_call|tool|json)?\\s*\\n([\\s\\S]*?)```", RegexOption.IGNORE_CASE)

    fun extractCalls(rawResponse: String): Pair<String, List<ParsedToolCall>> {
        val calls = mutableListOf<ParsedToolCall>()
        val cleanTextBuilder = StringBuilder()
        var lastIndex = 0

        for (match in blockRegex.findAll(rawResponse)) {
            val lang = match.groupValues[1].lowercase()
            val body = match.groupValues[2].trim()
            val parsedFromBlock = if (lang == "tool_call" || lang == "tool" || lang == "json" || lang.isEmpty()) {
                parseToolPayload(body)
            } else {
                emptyList()
            }

            if (parsedFromBlock.isNotEmpty()) {
                cleanTextBuilder.append(rawResponse.substring(lastIndex, match.range.first))
                calls.addAll(parsedFromBlock)
                lastIndex = match.range.last + 1
            }
        }
        if (lastIndex < rawResponse.length) {
            cleanTextBuilder.append(rawResponse.substring(lastIndex))
        }

        if (calls.isEmpty()) {
            val trimmed = rawResponse.trim()
            if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                val bareCalls = parseToolPayload(trimmed)
                if (bareCalls.isNotEmpty()) {
                    return "" to bareCalls
                }
            }
        }

        return cleanTextBuilder.toString().trim() to calls
    }

    private fun parseToolPayload(payload: String): List<ParsedToolCall> {
        val trimmed = payload.trim()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return emptyList()
        return runCatching {
            val elem = json.parseToJsonElement(trimmed)
            when (elem) {
                is JsonArray -> elem.mapNotNull { item -> parseSingleObject(item) }
                is JsonObject -> {
                    val toolCallsArr = elem["tool_calls"]
                    if (toolCallsArr is JsonArray) {
                        toolCallsArr.mapNotNull { parseSingleObject(it) }
                    } else {
                        listOfNotNull(parseSingleObject(elem))
                    }
                }
                else -> emptyList()
            }
        }.getOrDefault(emptyList())
    }

    private fun parseSingleObject(elem: JsonElement): ParsedToolCall? {
        val obj = elem as? JsonObject ?: return null
        val toolName = obj["tool"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: obj["name"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: return null
        if (toolName.isBlank()) return null
        val argsObj = (obj["args"] as? JsonObject)
            ?: (obj["arguments"] as? JsonObject)
            ?: (obj["input"] as? JsonObject)
            ?: JsonObject(obj.filterKeys { it != "tool" && it != "name" })
        return ParsedToolCall(tool = toolName, args = argsObj)
    }

    private val JsonElement.jsonPrimitive: JsonPrimitive?
        get() = this as? JsonPrimitive

    private val JsonPrimitive.contentOrNull: String?
        get() = if (isString) content else content.takeIf { it != "null" }
}

class ChatToolExecutor(
    private val context: Context,
    private val activeProjectIdFlow: MutableStateFlow<String?>,
    private val projectDao: ProjectDao,
    private val projectManager: ProjectWorkspaceManager,
    private val agentDao: AgentDao,
    private val agentOrchestrator: AgentOrchestrator,
    private val workflowDao: WorkflowDao,
    private val workflowEngine: WorkflowEngine,
    private val gitEngine: LocalGitWorkspaceEngine,
    private val terminalEngine: LocalTerminalEngine,
    private val termuxBridge: TermuxBridge,
    private val memoryRepo: MemoryAndKnowledgeRepository,
    private val extensionDao: ExtensionDao,
    private val settingsDao: SettingsDao,
    private val telemetryDao: MemoryAndTelemetryDao,
    private val cloudManager: CloudWorkspaceManager? = null
) {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    suspend fun execute(
        call: ParsedToolCall,
        relatedTaskId: String? = null,
        requestApproval: (suspend (PendingToolApproval) -> Boolean)? = null
    ): ToolExecutionOutcome {
        val start = System.currentTimeMillis()
        val args = call.args
        val argsPreview = args.entries.joinToString(", ") { (k, v) ->
            val str = (v as? JsonPrimitive)?.content ?: v.toString()
            "$k=${str.take(40)}"
        }.take(140)

        // Risky Operation Approval Gate
        val riskyReason = detectRiskyReason(call)
        if (riskyReason != null && requestApproval != null) {
            val approved = requestApproval(
                PendingToolApproval(
                    toolName = call.tool,
                    argsSummary = argsPreview,
                    reason = riskyReason
                )
            )
            if (!approved) {
                return ToolExecutionOutcome(
                    toolName = call.tool,
                    success = false,
                    output = "Operation '${call.tool}' denied by owner approval gate ($riskyReason).",
                    argsSummary = argsPreview
                )
            }
        }

        val outcome = try {
            when (call.tool.lowercase()) {
                "create_project" -> execCreateProject(args, argsPreview)
                "list_projects" -> execListProjects(argsPreview)
                "select_project" -> execSelectProject(args, argsPreview)
                "create_folder" -> execCreateFolder(args, argsPreview)
                "create_backup" -> execCreateBackup(args, argsPreview)
                "index_project_memory" -> execIndexProjectMemory(argsPreview)
                "list_files" -> execListFiles(args, argsPreview)
                "read_file" -> execReadFile(args, argsPreview)
                "read_files_batch" -> execReadFilesBatch(args, argsPreview)
                "write_file" -> execWriteFile(args, argsPreview)
                "batch_write_files" -> execBatchWriteFiles(args, argsPreview)
                "patch_file" -> execPatchFile(args, argsPreview)
                "delete_file" -> execDeleteFile(args, argsPreview)
                "search_code" -> execSearchCode(args, argsPreview)
                "run_diagnostics" -> execRunDiagnostics(args, argsPreview)
                "create_agent" -> execCreateAgent(args, argsPreview)
                "list_agents" -> execListAgents(argsPreview)
                "create_task" -> execCreateTask(args, argsPreview)
                "run_agent_task" -> execRunAgentTask(args, argsPreview)
                "delegate_subagent" -> execDelegateSubagent(args, argsPreview)
                "create_team" -> execCreateTeam(args, argsPreview)
                "run_team" -> execRunTeam(args, argsPreview)
                "pause_task" -> execPauseTask(args, argsPreview)
                "resume_tasks" -> execResumeTasks(argsPreview)
                "retry_task" -> execRetryTask(args, argsPreview)
                "create_workflow" -> execCreateWorkflow(args, argsPreview)
                "run_workflow" -> execRunWorkflow(args, argsPreview)
                "git_status" -> execGitStatus(argsPreview)
                "git_diff" -> execGitDiff(argsPreview)
                "git_branch" -> execGitBranch(args, argsPreview)
                "git_commit" -> execGitCommit(args, argsPreview)
                "run_terminal" -> execRunTerminal(args, argsPreview, requestApproval != null)
                "build_and_verify_app" -> execBuildAndVerifyApp(args, argsPreview)
                "cloud_sync_project" -> execCloudSyncProject(argsPreview)
                "cloud_exec" -> execCloudExec(args, argsPreview)
                "cloud_build" -> execCloudBuild(args, argsPreview)
                "cloud_logs" -> execCloudLogs(argsPreview)
                "query_memory" -> execQueryMemory(args, argsPreview)
                "save_memory" -> execSaveMemory(args, argsPreview)
                else -> ToolExecutionOutcome(
                    toolName = call.tool,
                    success = false,
                    output = "Unknown tool '${call.tool}'.",
                    argsSummary = argsPreview
                )
            }
        } catch (t: Throwable) {
            ToolExecutionOutcome(
                toolName = call.tool,
                success = false,
                output = "Tool error (${call.tool}): ${t.message ?: t.javaClass.simpleName}",
                argsSummary = argsPreview
            )
        }

        val elapsed = System.currentTimeMillis() - start
        runCatching {
            extensionDao.insertToolExecution(
                ToolExecutionEntity(
                    id = UUID.randomUUID().toString(),
                    toolName = call.tool,
                    taskId = relatedTaskId ?: outcome.taskId,
                    inputSummary = argsPreview,
                    outputSummary = outcome.output.take(300),
                    status = if (outcome.success) "SUCCESS" else "ERROR",
                    durationMs = elapsed
                )
            )
        }
        return outcome.copy(durationMs = elapsed)
    }

    private fun detectRiskyReason(call: ParsedToolCall): String? {
        return when (call.tool.lowercase()) {
            "delete_file" -> "Deleting workspace files (auto-backup will be created)"
            "run_terminal" -> {
                val cmd = strArg(call.args, "command").orEmpty()
                val scan = terminalEngine.inspectCommandSafety(cmd)
                if (scan.requiresExplicitApproval) scan.findings.joinToString { it.detail } else null
            }
            "cloud_exec" -> {
                val cmd = strArg(call.args, "command").orEmpty()
                if (cmd.contains("rm -rf", true) || cmd.contains("drop ", true) || cmd.contains("push --force", true)) {
                    "Destructive remote command detected: $cmd"
                } else null
            }
            else -> null
        }
    }

    private suspend fun getOrCreateActiveProject(defaultName: String = "DevOS Agent App"): ProjectEntity {
        val activeId = activeProjectIdFlow.value
        if (!activeId.isNullOrBlank()) {
            projectDao.getProject(activeId)?.let { return it }
        }
        val existing = settingsDao.getSettingsOnce()?.activeProjectId?.let { projectDao.getProject(it) }
        if (existing != null) {
            activeProjectIdFlow.value = existing.id
            return existing
        }
        val created = projectManager.createProject(
            name = defaultName,
            description = "Autonomous AI Chat workspace",
            primaryLanguage = "Kotlin"
        )
        activeProjectIdFlow.value = created.id
        return created
    }

    private suspend fun execCreateProject(args: JsonObject, preview: String): ToolExecutionOutcome {
        val name = strArg(args, "name") ?: "AgentApp_${System.currentTimeMillis().toString().takeLast(4)}"
        val desc = strArg(args, "description") ?: "Generated via AI Chat Agent"
        val lang = strArg(args, "primaryLanguage") ?: strArg(args, "language") ?: "Kotlin"
        val custom = strArg(args, "customInstructions") ?: ""
        val project = projectManager.createProject(name, desc, lang, custom)
        activeProjectIdFlow.value = project.id
        return ToolExecutionOutcome(
            toolName = "create_project",
            success = true,
            output = "Created & activated project '${project.name}' (id=${project.id}, language=${project.primaryLanguage}, root=${project.rootPath})",
            argsSummary = preview,
            projectId = project.id
        )
    }

    private suspend fun execListProjects(preview: String): ToolExecutionOutcome {
        val dir = projectManager.projectsRootDir
        val activeId = activeProjectIdFlow.value
        val dirs = dir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }.orEmpty()
        val lines = mutableListOf<String>()
        for (d in dirs) {
            val proj = projectDao.getProject(d.name)
            if (proj != null) {
                val mark = if (proj.id == activeId) " [ACTIVE]" else ""
                lines.add("- ${proj.id}: ${proj.name} (${proj.primaryLanguage}, branch=${proj.gitBranch})$mark")
            }
        }
        val msg = if (lines.isEmpty()) "No projects yet. Call create_project or write_file to initialize one." else lines.joinToString("\n")
        return ToolExecutionOutcome("list_projects", true, msg, preview, projectId = activeId)
    }

    private suspend fun execSelectProject(args: JsonObject, preview: String): ToolExecutionOutcome {
        val id = strArg(args, "projectId") ?: strArg(args, "id")
            ?: return ToolExecutionOutcome("select_project", false, "Missing 'projectId'.", preview)
        val proj = projectDao.getProject(id)
            ?: return ToolExecutionOutcome("select_project", false, "Project '$id' not found.", preview)
        activeProjectIdFlow.value = proj.id
        projectManager.reindexProjectFiles(proj)
        return ToolExecutionOutcome("select_project", true, "Selected active project: ${proj.name} (${proj.id})", preview, projectId = proj.id)
    }

    private suspend fun execCreateFolder(args: JsonObject, preview: String): ToolExecutionOutcome {
        val path = strArg(args, "path") ?: return ToolExecutionOutcome("create_folder", false, "Missing 'path'.", preview)
        val proj = getOrCreateActiveProject()
        projectManager.createFolder(proj, path)
        return ToolExecutionOutcome("create_folder", true, "Created folder '$path' in ${proj.name}.", path, projectId = proj.id)
    }

    private suspend fun execCreateBackup(args: JsonObject, preview: String): ToolExecutionOutcome {
        val label = strArg(args, "label") ?: "agent_checkpoint"
        val proj = getOrCreateActiveProject()
        val bkp = projectManager.createProjectBackupSnapshot(proj, label)
            ?: return ToolExecutionOutcome("create_backup", false, "Workspace has no files to back up.", preview, projectId = proj.id)
        return ToolExecutionOutcome("create_backup", true, "Created backup '${bkp.name}' (${bkp.sizeBytes} bytes).", label, projectId = proj.id)
    }

    private suspend fun execIndexProjectMemory(preview: String): ToolExecutionOutcome {
        val proj = getOrCreateActiveProject()
        val profile = projectManager.analyzeAndIndexProjectMemory(proj)
        return ToolExecutionOutcome(
            toolName = "index_project_memory",
            success = true,
            output = "Indexed '${proj.name}': languages=${profile.languagesJson}, frameworks=${profile.frameworksJson}, deps=${profile.dependenciesJson}, build=${profile.lastBuildStatus} (${profile.completionPct}%).",
            argsSummary = proj.name,
            projectId = proj.id
        )
    }

    private suspend fun execListFiles(args: JsonObject, preview: String): ToolExecutionOutcome {
        val proj = getOrCreateActiveProject()
        val sub = strArg(args, "path")?.trim('/', '\\').orEmpty()
        val offset = (intArg(args, "offset") ?: 0).coerceAtLeast(0)
        val limit = (intArg(args, "limit") ?: 400).coerceIn(1, 800)
        val root = File(proj.rootPath)
        val base = if (sub.isBlank()) root else projectManager.resolveConfined(root, sub)
        if (!base.exists()) {
            return ToolExecutionOutcome("list_files", false, "Path '$sub' does not exist in ${proj.name}.", preview, projectId = proj.id)
        }
        val allFiles = base.walkTopDown()
            .filter { it.isFile && !it.path.contains("${File.separator}.devos-git${File.separator}") }
            .sortedBy { it.relativeTo(root).path }
            .toList()
        val page = allFiles.drop(offset).take(limit)
            .map { "${it.relativeTo(root).path} (${it.length()} B)" }
        val text = if (page.isEmpty()) "(workspace has no files at offset $offset)" else page.joinToString("\n")
        val footer = if (allFiles.size > offset + page.size) {
            "\n... Showing ${offset + 1}..${offset + page.size} of ${allFiles.size} files (pass offset=${offset + page.size} to read more)"
        } else {
            "\nTotal files: ${allFiles.size}"
        }
        return ToolExecutionOutcome("list_files", true, "Files in ${proj.name}:\n$text$footer", preview, projectId = proj.id)
    }

    private suspend fun execReadFile(args: JsonObject, preview: String): ToolExecutionOutcome {
        val path = strArg(args, "path") ?: return ToolExecutionOutcome("read_file", false, "Missing 'path'.", preview)
        val proj = getOrCreateActiveProject()
        val content = projectManager.readFile(proj, path)
        if (content.isEmpty() && !projectManager.resolveConfined(File(proj.rootPath), path).exists()) {
            return ToolExecutionOutcome("read_file", false, "File '$path' not found in ${proj.name}.", preview, projectId = proj.id, filePath = path)
        }
        val startLine = intArg(args, "startLine")
        val endLine = intArg(args, "endLine")
        val lines = content.lines()
        val s = ((startLine ?: 1) - 1).coerceIn(0, lines.size)
        val e = (endLine ?: (s + 500)).coerceIn(s, lines.size)
        val sliced = lines.subList(s, e).mapIndexed { idx, l -> "${s + idx + 1}: $l" }.joinToString("\n")
        val moreHint = if (e < lines.size) "\n... [${lines.size - e} more lines; call read_file with startLine=${e + 1}, endLine=${(e + 500).coerceAtMost(lines.size)}]" else ""
        return ToolExecutionOutcome(
            toolName = "read_file",
            success = true,
            output = "File $path (lines ${s + 1}..$e of ${lines.size}):\n$sliced$moreHint",
            argsSummary = preview,
            projectId = proj.id,
            filePath = path
        )
    }

    private suspend fun execReadFilesBatch(args: JsonObject, preview: String): ToolExecutionOutcome {
        val pathsArr = args["paths"] as? JsonArray
            ?: return ToolExecutionOutcome("read_files_batch", false, "Missing 'paths' array.", preview)
        val proj = getOrCreateActiveProject()
        val paths = pathsArr.mapNotNull { (it as? JsonPrimitive)?.content }.take(12)
        if (paths.isEmpty()) {
            return ToolExecutionOutcome("read_files_batch", false, "'paths' array is empty.", preview, projectId = proj.id)
        }
        val out = StringBuilder()
        var foundCount = 0
        for (p in paths) {
            val file = runCatching { projectManager.resolveConfined(File(proj.rootPath), p) }.getOrNull()
            if (file == null || !file.exists() || !file.isFile) {
                out.append("=== $p [NOT FOUND] ===\n\n")
                continue
            }
            foundCount++
            val lines = file.readText().lines()
            val snippet = lines.take(260).mapIndexed { idx, l -> "${idx + 1}: $l" }.joinToString("\n")
            out.append("=== $p (${lines.size} lines) ===\n$snippet")
            if (lines.size > 260) out.append("\n... [${lines.size - 260} more lines; use read_file for remaining lines]")
            out.append("\n\n")
        }
        return ToolExecutionOutcome(
            toolName = "read_files_batch",
            success = foundCount > 0,
            output = out.toString().trim(),
            argsSummary = "${paths.size} file(s)",
            projectId = proj.id,
            filePath = paths.firstOrNull()
        )
    }

    private suspend fun execWriteFile(args: JsonObject, preview: String): ToolExecutionOutcome {
        val path = strArg(args, "path") ?: return ToolExecutionOutcome("write_file", false, "Missing 'path'.", preview)
        val content = strArg(args, "content") ?: return ToolExecutionOutcome("write_file", false, "Missing 'content'.", preview)
        val proj = getOrCreateActiveProject()
        projectManager.writeFile(proj, path, content)
        val lang = projectManager.detectLanguage(path)
        val diags = CodeEditorEngine.runStaticDiagnostics(content, lang)
        val diagText = if (diags.isEmpty()) "0 diagnostics" else diags.joinToString("; ") { "L${it.line}[${it.severity}]: ${it.message}" }
        return ToolExecutionOutcome(
            toolName = "write_file",
            success = true,
            output = "Wrote $path (${content.lines().size} lines, ${content.length} chars) in ${proj.name}. Static check: $diagText",
            argsSummary = path,
            projectId = proj.id,
            filePath = path
        )
    }

    private suspend fun execBatchWriteFiles(args: JsonObject, preview: String): ToolExecutionOutcome {
        val filesArr = args["files"] as? JsonArray
            ?: return ToolExecutionOutcome("batch_write_files", false, "Missing 'files' array of {path, content}.", preview)
        val proj = getOrCreateActiveProject()
        val results = mutableListOf<String>()
        var lastPath: String? = null
        var errorCount = 0
        for (elem in filesArr) {
            val obj = elem as? JsonObject ?: continue
            val path = strArg(obj, "path") ?: continue
            val content = strArg(obj, "content") ?: continue
            projectManager.writeFile(proj, path, content)
            lastPath = path
            val lang = projectManager.detectLanguage(path)
            val diags = CodeEditorEngine.runStaticDiagnostics(content, lang)
            val errs = diags.count { it.severity == "ERROR" }
            errorCount += errs
            results.add("• $path (${content.lines().size} lines, ${diags.size} diag(s))")
        }
        if (results.isEmpty()) {
            return ToolExecutionOutcome("batch_write_files", false, "No valid {path, content} entries provided.", preview, projectId = proj.id)
        }
        return ToolExecutionOutcome(
            toolName = "batch_write_files",
            success = errorCount == 0,
            output = "Batch wrote ${results.size} file(s) in ${proj.name}:\n${results.joinToString("\n")}",
            argsSummary = "${results.size} files (${lastPath ?: ""})",
            projectId = proj.id,
            filePath = lastPath
        )
    }

    private suspend fun execPatchFile(args: JsonObject, preview: String): ToolExecutionOutcome {
        val path = strArg(args, "path") ?: return ToolExecutionOutcome("patch_file", false, "Missing 'path'.", preview)
        val target = strArg(args, "target") ?: return ToolExecutionOutcome("patch_file", false, "Missing 'target'.", preview)
        val replacement = strArg(args, "replacement") ?: return ToolExecutionOutcome("patch_file", false, "Missing 'replacement'.", preview)
        val proj = getOrCreateActiveProject()
        val current = projectManager.readFile(proj, path)
        if (!current.contains(target)) {
            return ToolExecutionOutcome(
                toolName = "patch_file",
                success = false,
                output = "Target snippet not found in $path. Read the file first to verify exact text.",
                argsSummary = path,
                projectId = proj.id,
                filePath = path
            )
        }
        val updated = current.replaceFirst(target, replacement)
        projectManager.writeFile(proj, path, updated)
        val lang = projectManager.detectLanguage(path)
        val diags = CodeEditorEngine.runStaticDiagnostics(updated, lang)
        val diagText = if (diags.isEmpty()) "0 diagnostics" else diags.joinToString("; ") { "L${it.line}[${it.severity}]: ${it.message}" }
        return ToolExecutionOutcome(
            toolName = "patch_file",
            success = true,
            output = "Patched $path successfully. Static check: $diagText",
            argsSummary = path,
            projectId = proj.id,
            filePath = path
        )
    }

    private suspend fun execDeleteFile(args: JsonObject, preview: String): ToolExecutionOutcome {
        val path = strArg(args, "path") ?: return ToolExecutionOutcome("delete_file", false, "Missing 'path'.", preview)
        val proj = getOrCreateActiveProject()
        val deleted = projectManager.deleteFileSafely(proj, path)
        return if (deleted) {
            ToolExecutionOutcome("delete_file", true, "Safely backed up and deleted $path from ${proj.name}", preview, projectId = proj.id, filePath = path)
        } else {
            ToolExecutionOutcome("delete_file", false, "File '$path' does not exist.", preview, projectId = proj.id, filePath = path)
        }
    }

    private suspend fun execSearchCode(args: JsonObject, preview: String): ToolExecutionOutcome {
        val query = strArg(args, "query") ?: return ToolExecutionOutcome("search_code", false, "Missing 'query'.", preview)
        val proj = getOrCreateActiveProject()
        val root = File(proj.rootPath)
        val matches = mutableListOf<String>()
        root.walkTopDown()
            .filter { it.isFile && !it.path.contains(".devos-git") && it.length() < 256_000 }
            .forEach { file ->
                val rel = file.relativeTo(root).path
                file.readLines().forEachIndexed { idx, line ->
                    if (line.contains(query, ignoreCase = true) && matches.size < 40) {
                        matches.add("$rel:${idx + 1}: ${line.trim().take(120)}")
                    }
                }
            }
        val msg = if (matches.isEmpty()) "No matches for '$query' in ${proj.name}." else matches.joinToString("\n")
        return ToolExecutionOutcome("search_code", true, msg, preview, projectId = proj.id)
    }

    private suspend fun execRunDiagnostics(args: JsonObject, preview: String): ToolExecutionOutcome {
        val proj = getOrCreateActiveProject()
        val path = strArg(args, "path")
        val root = File(proj.rootPath)
        val targetFiles = if (!path.isNullOrBlank()) {
            listOf(projectManager.resolveConfined(root, path))
        } else {
            root.walkTopDown()
                .filter { it.isFile && !it.path.contains(".devos-git") && !it.path.contains("${File.separator}builds${File.separator}") && it.length() < 256_000 }
                .take(80)
                .toList()
        }
        val report = mutableListOf<String>()
        var errorCount = 0
        var warnCount = 0
        for (file in targetFiles) {
            if (!file.exists()) continue
            val rel = file.relativeTo(root).path
            val lang = projectManager.detectLanguage(file.name)
            val diags = CodeEditorEngine.runStaticDiagnostics(file.readText(), lang)
            diags.forEach { d ->
                if (d.severity == "ERROR") errorCount++ else warnCount++
                report.add("$rel:${d.line} [${d.severity}] ${d.message}")
            }
        }
        val summary = "Diagnostics across ${targetFiles.size} file(s): $errorCount error(s), $warnCount warning(s)." +
            if (report.isNotEmpty()) "\n" + report.take(30).joinToString("\n") else ""
        return ToolExecutionOutcome("run_diagnostics", errorCount == 0, summary, preview, projectId = proj.id, filePath = path)
    }

    private suspend fun execCreateAgent(args: JsonObject, preview: String): ToolExecutionOutcome {
        val name = strArg(args, "name") ?: return ToolExecutionOutcome("create_agent", false, "Missing 'name'.", preview)
        val role = strArg(args, "role") ?: "Specialist"
        val description = strArg(args, "description") ?: "Custom AI agent created from Chat"
        val instructions = strArg(args, "instructions") ?: "Execute assigned coding and verification tasks accurately."
        val policy = strArg(args, "approvalPolicy") ?: "AUTO_SAFE"
        val activeProjId = activeProjectIdFlow.value

        val existing = agentDao.getAgentsOnce().firstOrNull { it.name.equals(name, ignoreCase = true) }
        val agent = AgentEntity(
            id = existing?.id ?: ("agent_chat_" + UUID.randomUUID().toString().take(8)),
            name = name.trim(),
            role = role.trim(),
            description = description.trim(),
            instructions = instructions.trim(),
            isBuiltIn = existing?.isBuiltIn ?: false,
            projectScopeId = activeProjId,
            filePermissions = "WORKSPACE_WRITE",
            approvalPolicy = policy,
            allowedToolsJson = "[\"read_file\",\"write_file\",\"list_files\",\"run_diagnostics\",\"git_status\"]"
        )
        agentOrchestrator.registerAgent(agent)
        return ToolExecutionOutcome(
            toolName = "create_agent",
            success = true,
            output = "Agent '${agent.name}' saved (id=${agent.id}, role=${agent.role}, policy=${agent.approvalPolicy}).",
            argsSummary = agent.name,
            projectId = activeProjId,
            agentId = agent.id
        )
    }

    private suspend fun execListAgents(preview: String): ToolExecutionOutcome {
        val agents = agentDao.getAgentsOnce()
        val msg = agents.joinToString("\n") { "- ${it.id}: ${it.name} [${it.role}] (${it.status})" }
        return ToolExecutionOutcome("list_agents", true, msg, preview)
    }

    private suspend fun execCreateTask(args: JsonObject, preview: String): ToolExecutionOutcome {
        val title = strArg(args, "title") ?: return ToolExecutionOutcome("create_task", false, "Missing 'title'.", preview)
        val instructions = strArg(args, "instructions") ?: strArg(args, "input") ?: title
        val agentQuery = strArg(args, "agentId") ?: strArg(args, "agentName") ?: strArg(args, "agentIdOrName")
        val agent = resolveAgent(agentQuery)
        val stepsList = (args["steps"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }
            ?: listOf("1. Analyze requirements", "2. Implement changes", "3. Verify output")
        val status = strArg(args, "status") ?: "QUEUED"

        val task = AgentTaskEntity(
            id = "task_" + UUID.randomUUID().toString().take(8),
            agentId = agent.id,
            projectId = activeProjectIdFlow.value,
            title = title,
            input = instructions,
            executionPlanJson = json.encodeToString(JsonArray(stepsList.map { JsonPrimitive(it) })),
            currentStep = if (status == "COMPLETED") stepsList.size else 0,
            totalSteps = stepsList.size.coerceAtLeast(1),
            status = status,
            checkpointSummary = if (status == "COMPLETED") "Recorded by AI Chat Agent" else "Queued",
            output = strArg(args, "output") ?: if (status == "COMPLETED") instructions else ""
        )
        agentDao.upsertTask(task)
        return ToolExecutionOutcome(
            toolName = "create_task",
            success = true,
            output = "Created task '${task.title}' (id=${task.id}, agent=${agent.name}, status=${task.status}).",
            argsSummary = task.title,
            projectId = task.projectId,
            agentId = agent.id,
            taskId = task.id
        )
    }

    private suspend fun execRunAgentTask(args: JsonObject, preview: String): ToolExecutionOutcome {
        val title = strArg(args, "title") ?: "Sub-agent Task"
        val instructions = strArg(args, "instructions") ?: strArg(args, "input")
            ?: return ToolExecutionOutcome("run_agent_task", false, "Missing 'instructions'.", preview)
        val agentQuery = strArg(args, "agentId") ?: strArg(args, "agentName") ?: strArg(args, "agentIdOrName")
        val agent = resolveAgent(agentQuery)
        val awaitCompletion = boolArg(args, "awaitCompletion") ?: true

        val res = agentOrchestrator.executeAgent(
            agentId = agent.id,
            title = title,
            input = instructions,
            projectId = activeProjectIdFlow.value,
            awaitCompletion = awaitCompletion
        )
        return ToolExecutionOutcome(
            toolName = "run_agent_task",
            success = res.status in listOf("COMPLETED", "QUEUED", "AWAITING_APPROVAL"),
            output = "Agent '${agent.name}' task '${title}' -> status=${res.status}:\n${res.output.ifBlank { res.error ?: "" }.take(2500)}",
            argsSummary = "${agent.name}: $title",
            projectId = activeProjectIdFlow.value,
            agentId = agent.id,
            taskId = res.taskId
        )
    }

    private suspend fun execDelegateSubagent(args: JsonObject, preview: String): ToolExecutionOutcome {
        val fromId = strArg(args, "fromAgentId") ?: "agent_main_manager"
        val toQuery = strArg(args, "toAgentIdOrName") ?: strArg(args, "agentIdOrName") ?: strArg(args, "agent")
            ?: return ToolExecutionOutcome("delegate_subagent", false, "Missing 'toAgentIdOrName'.", preview)
        val target = resolveAgent(toQuery)
        val title = strArg(args, "title") ?: "Delegated: ${target.name}"
        val instructions = strArg(args, "instructions") ?: strArg(args, "input")
            ?: return ToolExecutionOutcome("delegate_subagent", false, "Missing 'instructions'.", preview)
        val res = agentOrchestrator.delegateTask(
            fromAgentId = fromId,
            toAgentId = target.id,
            parentTaskId = null,
            title = title,
            input = instructions,
            projectId = activeProjectIdFlow.value,
            awaitCompletion = true
        )
        return ToolExecutionOutcome(
            toolName = "delegate_subagent",
            success = res.status == "COMPLETED" || res.status == "AWAITING_APPROVAL",
            output = "Delegated to '${target.name}' (${target.role}) -> status=${res.status}:\n${res.output.ifBlank { res.error ?: "" }.take(2500)}",
            argsSummary = "${target.name}: $title",
            projectId = activeProjectIdFlow.value,
            agentId = target.id,
            taskId = res.taskId
        )
    }

    private suspend fun execCreateTeam(args: JsonObject, preview: String): ToolExecutionOutcome {
        val name = strArg(args, "name") ?: return ToolExecutionOutcome("create_team", false, "Missing 'name'.", preview)
        val desc = strArg(args, "description") ?: "Multi-agent execution team"
        val mode = strArg(args, "executionMode") ?: "SEQUENTIAL"
        val ids = (args["agentIds"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }
            ?: listOf("agent_architect", "agent_developer", "agent_tester", "agent_reviewer")
        val team = AgentTeamEntity(
            id = "team_" + UUID.randomUUID().toString().take(8),
            name = name,
            description = desc,
            agentIdsOrderedJson = org.json.JSONArray(ids).toString(),
            executionMode = mode,
            sharedProjectId = activeProjectIdFlow.value
        )
        agentOrchestrator.saveTeam(team)
        return ToolExecutionOutcome(
            toolName = "create_team",
            success = true,
            output = "Created team '${team.name}' (id=${team.id}, mode=$mode, agents=${ids.size}).",
            argsSummary = team.name,
            projectId = team.sharedProjectId
        )
    }

    private suspend fun execRunTeam(args: JsonObject, preview: String): ToolExecutionOutcome {
        val query = strArg(args, "teamIdOrName") ?: strArg(args, "teamId") ?: strArg(args, "name")
            ?: return ToolExecutionOutcome("run_team", false, "Missing 'teamIdOrName'.", preview)
        val goal = strArg(args, "goal") ?: return ToolExecutionOutcome("run_team", false, "Missing 'goal'.", preview)
        val teamList = agentOrchestrator.observeTeams().firstOrNull() ?: emptyList()
        val team = teamList.firstOrNull { it.id.equals(query, true) || it.name.equals(query, true) }
            ?: return ToolExecutionOutcome("run_team", false, "Team '$query' not found.", preview)
        agentOrchestrator.runTeamSequentially(team, goal)
        return ToolExecutionOutcome("run_team", true, "Executed team '${team.name}' pipeline for goal: $goal", team.name, projectId = team.sharedProjectId)
    }

    private suspend fun execPauseTask(args: JsonObject, preview: String): ToolExecutionOutcome {
        val taskId = strArg(args, "taskId")
        if (taskId.isNullOrBlank()) {
            agentOrchestrator.pauseAll()
            return ToolExecutionOutcome("pause_task", true, "Paused all running tasks.", "all")
        }
        agentOrchestrator.pauseTask(taskId)
        return ToolExecutionOutcome("pause_task", true, "Paused task $taskId.", taskId, taskId = taskId)
    }

    private suspend fun execResumeTasks(preview: String): ToolExecutionOutcome {
        val count = agentOrchestrator.resumeSafeTasks()
        return ToolExecutionOutcome("resume_tasks", true, "Resumed $count safe paused/queued task(s).", preview)
    }

    private suspend fun execRetryTask(args: JsonObject, preview: String): ToolExecutionOutcome {
        val taskId = strArg(args, "taskId") ?: return ToolExecutionOutcome("retry_task", false, "Missing 'taskId'.", preview)
        val res = agentOrchestrator.retryFailedTask(taskId)
            ?: return ToolExecutionOutcome("retry_task", false, "Task '$taskId' not found.", taskId)
        return ToolExecutionOutcome("retry_task", res.status == "COMPLETED", "Retried task $taskId -> status=${res.status}\n${res.output.take(1200)}", taskId, taskId = taskId)
    }

    private suspend fun resolveAgent(query: String?): AgentEntity {
        val all = agentDao.getAgentsOnce()
        if (!query.isNullOrBlank()) {
            all.firstOrNull { it.id.equals(query, true) || it.name.equals(query, true) || it.role.equals(query, true) }
                ?.let { return it }
            all.firstOrNull { it.name.contains(query, true) || it.role.contains(query, true) }
                ?.let { return it }
        }
        return all.firstOrNull { it.id == "agent_developer" }
            ?: all.firstOrNull { it.id == "agent_main_manager" }
            ?: all.firstOrNull()
            ?: AgentEntity(
                id = "agent_chat_default",
                name = "Coding Agent",
                role = "Coding",
                description = "Autonomous coding agent",
                instructions = "Implement clean code and verify diagnostics.",
                approvalPolicy = "AUTO_SAFE"
            ).also { agentDao.upsertAgent(it) }
    }

    private suspend fun execCreateWorkflow(args: JsonObject, preview: String): ToolExecutionOutcome {
        val name = strArg(args, "name") ?: "Chat Workflow"
        val description = strArg(args, "description") ?: "Generated by AI Chat Agent"
        val stepsArr = args["steps"] as? JsonArray

        val wfId = "wf_" + UUID.randomUUID().toString().take(8)
        val nodes = mutableListOf<WorkflowNodeEntity>()
        val edges = mutableListOf<WorkflowEdge>()

        val startId = "${wfId}_start"
        nodes.add(
            WorkflowNodeEntity(
                id = startId,
                workflowId = wfId,
                nodeType = WorkflowNodeType.START.name,
                label = "Start",
                configJson = "{\"initialPayload\":\"${description.replace("\"", "'")}\"}",
                posX = 60f,
                posY = 140f
            )
        )

        var prevId = startId
        val parsedSteps = if (stepsArr != null && stepsArr.isNotEmpty()) {
            stepsArr.mapIndexedNotNull { idx, elem ->
                val obj = elem as? JsonObject ?: return@mapIndexedNotNull null
                val rawType = (obj["type"] as? JsonPrimitive)?.content?.uppercase() ?: "AI_MODEL"
                val nodeType = runCatching { WorkflowNodeType.valueOf(rawType) }.getOrDefault(WorkflowNodeType.AI_MODEL)
                val label = (obj["label"] as? JsonPrimitive)?.content ?: "Step ${idx + 1}"
                val prompt = (obj["prompt"] as? JsonPrimitive)?.content
                val configObj = (obj["config"] as? JsonObject)?.toString()
                    ?: if (prompt != null) "{\"prompt\":${JsonPrimitive(prompt)}}" else "{}"
                Triple(nodeType, label, configObj)
            }
        } else {
            listOf(
                Triple(WorkflowNodeType.AI_MODEL, "Plan & Implement", "{\"prompt\":\"Analyze goal and produce implementation plan\"}"),
                Triple(WorkflowNodeType.MEMORY, "Save Result", "{\"title\":\"$name Result\"}")
            )
        }

        parsedSteps.forEachIndexed { idx, (type, label, configJson) ->
            val nodeId = "${wfId}_n$idx"
            nodes.add(
                WorkflowNodeEntity(
                    id = nodeId,
                    workflowId = wfId,
                    nodeType = type.name,
                    label = label,
                    configJson = configJson,
                    posX = 260f + idx * 200f,
                    posY = 140f
                )
            )
            edges.add(WorkflowEdge(fromNodeId = prevId, toNodeId = nodeId))
            prevId = nodeId
        }

        val endId = "${wfId}_end"
        nodes.add(
            WorkflowNodeEntity(
                id = endId,
                workflowId = wfId,
                nodeType = WorkflowNodeType.END.name,
                label = "Complete",
                configJson = "{}",
                posX = 260f + parsedSteps.size * 200f,
                posY = 140f
            )
        )
        edges.add(WorkflowEdge(fromNodeId = prevId, toNodeId = endId))

        val wf = WorkflowEntity(
            id = wfId,
            name = name,
            description = description,
            projectId = activeProjectIdFlow.value
        )
        workflowEngine.saveWorkflowWithNodes(wf, nodes, edges)

        return ToolExecutionOutcome(
            toolName = "create_workflow",
            success = true,
            output = "Created workflow '${wf.name}' (id=${wf.id}) with ${nodes.size} nodes: ${nodes.joinToString(" -> ") { it.label }}",
            argsSummary = wf.name,
            projectId = wf.projectId,
            workflowId = wf.id
        )
    }

    private suspend fun execRunWorkflow(args: JsonObject, preview: String): ToolExecutionOutcome {
        val query = strArg(args, "workflowId") ?: strArg(args, "name") ?: strArg(args, "workflowIdOrName")
            ?: return ToolExecutionOutcome("run_workflow", false, "Missing 'workflowId' or 'name'.", preview)
        val initialInput = strArg(args, "initialInput") ?: strArg(args, "input") ?: ""
        val wf = workflowDao.getWorkflow(query) ?: workflowDao.getWorkflowByName(query)
        val resolved = wf ?: return ToolExecutionOutcome("run_workflow", false, "Workflow '$query' not found.", preview)
        val exec = workflowEngine.executeWorkflow(resolved, initialInput = initialInput)
        return ToolExecutionOutcome(
            toolName = "run_workflow",
            success = exec.status == "COMPLETED" || exec.status == "AWAITING_APPROVAL",
            output = "Workflow '${resolved.name}' executed -> status=${exec.status}. Context: ${exec.contextDataJson.take(1200)}",
            argsSummary = resolved.name,
            projectId = resolved.projectId,
            workflowId = resolved.id
        )
    }

    private suspend fun execGitStatus(preview: String): ToolExecutionOutcome {
        val proj = getOrCreateActiveProject()
        val st = gitEngine.status(File(proj.rootPath))
        return ToolExecutionOutcome(
            toolName = "git_status",
            success = true,
            output = "Branch: ${st.branch}\nModified: ${st.modified}\nAdded: ${st.added}\nDeleted: ${st.deleted}",
            argsSummary = preview,
            projectId = proj.id
        )
    }

    private suspend fun execGitDiff(preview: String): ToolExecutionOutcome {
        val proj = getOrCreateActiveProject()
        val diff = gitEngine.diffWorkingTree(File(proj.rootPath)).take(3500)
        return ToolExecutionOutcome("git_diff", true, diff, preview, projectId = proj.id)
    }

    private suspend fun execGitBranch(args: JsonObject, preview: String): ToolExecutionOutcome {
        val name = strArg(args, "name") ?: return ToolExecutionOutcome("git_branch", false, "Missing branch 'name'.", preview)
        val proj = getOrCreateActiveProject()
        val branch = gitEngine.createOrCheckoutBranch(File(proj.rootPath), name)
        projectDao.upsertProject(proj.copy(gitBranch = branch, updatedAt = System.currentTimeMillis()))
        return ToolExecutionOutcome("git_branch", true, "Checked out branch '$branch' in ${proj.name}.", branch, projectId = proj.id)
    }

    private suspend fun execGitCommit(args: JsonObject, preview: String): ToolExecutionOutcome {
        val msg = strArg(args, "message") ?: "AI Agent checkpoint commit"
        val proj = getOrCreateActiveProject()
        val rec = gitEngine.commit(File(proj.rootPath), msg)
        return ToolExecutionOutcome(
            toolName = "git_commit",
            success = true,
            output = "Committed ${rec.id} on '${rec.branch}': ${rec.message} (${rec.changedFilesCount} files changed)",
            argsSummary = msg,
            projectId = proj.id
        )
    }

    private suspend fun execRunTerminal(args: JsonObject, preview: String, approvalAlreadyChecked: Boolean): ToolExecutionOutcome {
        val cmd = strArg(args, "command") ?: return ToolExecutionOutcome("run_terminal", false, "Missing 'command'.", preview)
        val scan = terminalEngine.inspectCommandSafety(cmd)
        if (scan.requiresExplicitApproval && !approvalAlreadyChecked) {
            return ToolExecutionOutcome(
                toolName = "run_terminal",
                success = false,
                output = "Blocked potentially destructive shell command '$cmd': ${scan.findings.joinToString { it.detail }}. Run manually in DevTools -> Terminal if intended.",
                argsSummary = cmd
            )
        }
        val proj = getOrCreateActiveProject()
        val res = terminalEngine.executeLocalCommand(cmd, File(proj.rootPath))
        return ToolExecutionOutcome(
            toolName = "run_terminal",
            success = res.exitCode == 0,
            output = res.output.ifBlank { "(exit code ${res.exitCode})" },
            argsSummary = cmd,
            projectId = proj.id
        )
    }

    private suspend fun execBuildAndVerifyApp(args: JsonObject, preview: String): ToolExecutionOutcome {
        val proj = getOrCreateActiveProject()
        val root = File(proj.rootPath)
        val runTermuxGradle = boolArg(args, "runTermuxGradle") ?: false

        val sourceFiles = root.walkTopDown()
            .filter {
                it.isFile &&
                    !it.path.contains("${File.separator}.devos-git${File.separator}") &&
                    !it.path.contains("${File.separator}builds${File.separator}")
            }
            .toList()

        if (sourceFiles.isEmpty()) {
            return ToolExecutionOutcome("build_and_verify_app", false, "Workspace '${proj.name}' has no files to verify or package.", preview, projectId = proj.id)
        }

        val diagnostics = mutableListOf<String>()
        var errorCount = 0
        var warnCount = 0
        sourceFiles.forEach { f ->
            val rel = f.relativeTo(root).path
            val lang = projectManager.detectLanguage(f.name)
            if (f.length() < 256_000) {
                CodeEditorEngine.runStaticDiagnostics(f.readText(), lang).forEach { d ->
                    if (d.severity == "ERROR") errorCount++ else warnCount++
                    diagnostics.add("$rel:${d.line} [${d.severity}] ${d.message}")
                }
            }
        }

        val hasManifest = sourceFiles.any { it.name == "AndroidManifest.xml" }
        val hasGradle = sourceFiles.any { it.name == "build.gradle.kts" || it.name == "build.gradle" }
        val hasWrapper = sourceFiles.any { it.name == "gradlew" }

        val buildsDir = File(root, "builds").apply { mkdirs() }
        val slug = proj.name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { proj.id }
        val bundleFile = File(buildsDir, "${slug}_build_bundle.zip")
        val manifestJson = buildString {
            append("{\n")
            append("  \"project\": ${JsonPrimitive(proj.name)},\n")
            append("  \"language\": ${JsonPrimitive(proj.primaryLanguage)},\n")
            append("  \"fileCount\": ${sourceFiles.size},\n")
            append("  \"staticErrors\": $errorCount,\n")
            append("  \"staticWarnings\": $warnCount,\n")
            append("  \"hasAndroidManifest\": $hasManifest,\n")
            append("  \"hasGradleBuild\": $hasGradle,\n")
            append("  \"generatedAtMs\": ${System.currentTimeMillis()}\n")
            append("}")
        }
        File(buildsDir, "BUILD_MANIFEST.json").writeText(manifestJson)

        ZipOutputStream(BufferedOutputStream(FileOutputStream(bundleFile))).use { zos ->
            sourceFiles.forEach { file ->
                val entryName = file.relativeTo(root).path.replace(File.separatorChar, '/')
                zos.putNextEntry(ZipEntry(entryName))
                file.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
            zos.putNextEntry(ZipEntry("BUILD_MANIFEST.json"))
            zos.write(manifestJson.toByteArray())
            zos.closeEntry()
        }
        projectManager.reindexProjectFiles(proj)
        projectManager.analyzeAndIndexProjectMemory(proj)

        val settings = settingsDao.getSettingsOnce()
        val termuxStatus = if (runTermuxGradle && hasGradle) {
            val authorized = settings?.termuxAuthorized == true
            val cmd = if (hasWrapper) "bash ./gradlew assembleDebug" else "gradle assembleDebug"
            val dispatch = termuxBridge.dispatchToTermux(cmd, authorized)
            dispatch.getOrElse { "Termux dispatch skipped: ${it.message}" }
        } else if (hasGradle && termuxBridge.isTermuxInstalled() && settings?.termuxAuthorized == true) {
            "Termux Bridge ready; set runTermuxGradle=true or run `./gradlew assembleDebug` in Termux Terminal."
        } else {
            "On-device Android Studio / Cloud Workspace / Termux Android SDK required to compile binary .apk; workspace source + Gradle bundle packaged."
        }

        val relBundle = bundleFile.relativeTo(root).path
        val output = buildString {
            append("Build Verification for '${proj.name}': ${sourceFiles.size} file(s) scanned.\n")
            append("Static checks: $errorCount error(s), $warnCount warning(s).\n")
            append("Android structure: Manifest=$hasManifest, Gradle=$hasGradle, Wrapper=$hasWrapper.\n")
            append("Packaged bundle: $relBundle (${bundleFile.length()} bytes).\n")
            append("APK Build Runtime: $termuxStatus")
            if (diagnostics.isNotEmpty()) {
                append("\nDiagnostics:\n" + diagnostics.take(15).joinToString("\n"))
            }
        }
        projectManager.updateProjectReport(proj, output)

        return ToolExecutionOutcome(
            toolName = "build_and_verify_app",
            success = errorCount == 0,
            output = output,
            argsSummary = proj.name,
            projectId = proj.id,
            bundlePath = relBundle
        )
    }

    private suspend fun execCloudSyncProject(preview: String): ToolExecutionOutcome {
        val mgr = cloudManager ?: return ToolExecutionOutcome("cloud_sync_project", false, "CloudWorkspaceManager unavailable.", preview)
        val ws = mgr.getPrimaryWorkspace()
            ?: return ToolExecutionOutcome("cloud_sync_project", false, "No Cloud Workspace configured. Add a server URL & token in DevTools -> Cloud.", preview)
        val proj = getOrCreateActiveProject()
        val res = mgr.syncProjectFiles(ws, proj)
        return ToolExecutionOutcome("cloud_sync_project", res.success, res.output, ws.name, projectId = proj.id)
    }

    private suspend fun execCloudExec(args: JsonObject, preview: String): ToolExecutionOutcome {
        val cmd = strArg(args, "command") ?: return ToolExecutionOutcome("cloud_exec", false, "Missing 'command'.", preview)
        val mgr = cloudManager ?: return ToolExecutionOutcome("cloud_exec", false, "CloudWorkspaceManager unavailable.", preview)
        val ws = mgr.getPrimaryWorkspace()
            ?: return ToolExecutionOutcome("cloud_exec", false, "No Cloud Workspace configured. Add a server URL & token in DevTools -> Cloud.", preview)
        val res = mgr.executeRemoteCommand(ws, activeProjectIdFlow.value, cmd)
        return ToolExecutionOutcome("cloud_exec", res.success, res.output, cmd, projectId = activeProjectIdFlow.value)
    }

    private suspend fun execCloudBuild(args: JsonObject, preview: String): ToolExecutionOutcome {
        val cmd = strArg(args, "command") ?: "./gradlew assembleDebug"
        val mgr = cloudManager ?: return ToolExecutionOutcome("cloud_build", false, "CloudWorkspaceManager unavailable.", preview)
        val ws = mgr.getPrimaryWorkspace()
            ?: return ToolExecutionOutcome("cloud_build", false, "No Cloud Workspace configured. Add a server URL & token in DevTools -> Cloud.", preview)
        val res = mgr.triggerRemoteBuild(ws, activeProjectIdFlow.value, cmd)
        return ToolExecutionOutcome("cloud_build", res.success, res.output, cmd, projectId = activeProjectIdFlow.value)
    }

    private suspend fun execCloudLogs(preview: String): ToolExecutionOutcome {
        val mgr = cloudManager ?: return ToolExecutionOutcome("cloud_logs", false, "CloudWorkspaceManager unavailable.", preview)
        val ws = mgr.getPrimaryWorkspace()
            ?: return ToolExecutionOutcome("cloud_logs", false, "No Cloud Workspace configured.", preview)
        val res = mgr.fetchLogsAndArtifacts(ws, activeProjectIdFlow.value)
        return ToolExecutionOutcome("cloud_logs", res.success, res.output, ws.name, projectId = activeProjectIdFlow.value)
    }

    private suspend fun execQueryMemory(args: JsonObject, preview: String): ToolExecutionOutcome {
        val query = strArg(args, "query") ?: ""
        val hits = memoryRepo.retrieveProgressiveContext(query, limit = 6)
        val text = if (hits.isEmpty()) "No matching memories." else hits.joinToString("\n") { "- [${it.scope}] ${it.title}: ${it.content.take(240)}" }
        return ToolExecutionOutcome("query_memory", true, text, preview)
    }

    private suspend fun execSaveMemory(args: JsonObject, preview: String): ToolExecutionOutcome {
        val title = strArg(args, "title") ?: return ToolExecutionOutcome("save_memory", false, "Missing 'title'.", preview)
        val content = strArg(args, "content") ?: return ToolExecutionOutcome("save_memory", false, "Missing 'content'.", preview)
        val scope = strArg(args, "scope") ?: "PROJECT"
        val scopeId = activeProjectIdFlow.value ?: "global"
        val entry = memoryRepo.saveMemory(scope, scopeId, title, content, keywords = title)
        return ToolExecutionOutcome("save_memory", true, "Saved memory '${entry.title}' (${entry.id}).", title, projectId = activeProjectIdFlow.value)
    }

    private fun strArg(obj: JsonObject, key: String): String? =
        (obj[key] as? JsonPrimitive)?.takeIf { it.isString || it.content != "null" }?.content

    private fun intArg(obj: JsonObject, key: String): Int? =
        (obj[key] as? JsonPrimitive)?.intOrNull

    private fun boolArg(obj: JsonObject, key: String): Boolean? =
        (obj[key] as? JsonPrimitive)?.booleanOrNull
}

class AutonomousChatAgentLoop(
    private val aiClient: AIProviderClient,
    private val chatDao: ChatDao,
    private val providerDao: AIProviderDao,
    private val telemetryDao: MemoryAndTelemetryDao,
    private val resourcePolicyEngine: ResourcePolicyEngine,
    private val agentOrchestrator: AgentOrchestrator,
    private val toolExecutor: ChatToolExecutor,
    private val modelRouter: ModelRouter = ModelRouter(),
    private val settingsDao: SettingsDao? = null,
    private val projectManager: ProjectWorkspaceManager? = null,
    private val executionEngine: com.example.modules.engine.AutonomousExecutionEngine? = null
) {
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    suspend fun runLoop(
        conversation: ConversationEntity,
        provider: AIProviderEntity,
        model: AIModelEntity,
        initialPromptMessages: List<ChatPromptMessage>,
        activeProjectName: String?,
        maxIterations: Int = 12,
        endlessMode: Boolean = false,
        timeBudgetMs: Long = 240_000L,
        tokenBudget: Int = 64_000,
        requestApproval: (suspend (PendingToolApproval) -> Boolean)? = null,
        onIterationCheckpoint: (suspend (Int, String) -> Unit)? = null,
        onProgress: (AgentLoopLiveProgress) -> Unit,
        onStreamingDelta: (String) -> Unit
    ) {
        val loopStartMs = System.currentTimeMillis()
        val workingMessages = initialPromptMessages.toMutableList()
        val allTraces = mutableListOf<AgentToolTrace>()
        val callCounts = mutableMapOf<String, Int>()
        val recentFiles = mutableListOf<String>()
        val waveSummaries = mutableListOf<String>()

        var touchedFiles = 0
        var createdAgents = 0
        var createdWorkflows = 0
        var totalTokensUsed = 0
        var totalCostUsd = 0.0
        var waveNumber = 1
        var lastCompletedStep = 0

        val effectiveMax = if (endlessMode) 200 else maxIterations.coerceIn(2, 24)
        val effectiveTimeBudget = if (endlessMode) Long.MAX_VALUE else timeBudgetMs
        val effectiveTokenBudget = if (endlessMode) Int.MAX_VALUE else tokenBudget

        val toolProtocol = buildAgentProtocolSystemPrompt(activeProjectName, effectiveMax, endlessMode)
        if (workingMessages.isNotEmpty() && workingMessages[0].role == "system") {
            workingMessages[0] = workingMessages[0].copy(
                content = workingMessages[0].content + "\n\n" + toolProtocol
            )
        } else {
            workingMessages.add(0, ChatPromptMessage("system", toolProtocol))
        }
        val pinnedSystemMsg = workingMessages.first()
        val pinnedGoalMsg = workingMessages.firstOrNull { it.role == "user" }

        for (iteration in 1..effectiveMax) {
            if (!currentCoroutineContext().isActive || agentOrchestrator.isEmergencyStopped.value) {
                break
            }

            // Rolling Context Compaction every 6 iterations so endless loops never overflow context limits
            if (iteration > 1 && iteration % 6 == 1) {
                waveNumber++
                val waveDigest = "Wave ${waveNumber - 1} (Steps ${iteration - 6}..${iteration - 1}): " +
                    "$touchedFiles file writes (${recentFiles.takeLast(8).joinToString()}), " +
                    "${allTraces.takeLast(12).joinToString { "${it.toolName}:${it.status}" }}."
                waveSummaries.add(waveDigest)
                runCatching {
                    telemetryDao.upsertMemory(
                        com.example.modules.core.database.MemoryEntryEntity(
                            id = "mem_wave_${conversation.id}_$waveNumber",
                            scope = "CONVERSATION",
                            scopeId = conversation.id,
                            title = "Autonomous Loop Wave ${waveNumber - 1} Checkpoint",
                            content = waveDigest,
                            keywords = "compaction wave $waveNumber",
                            importance = 8,
                            isCompressed = true
                        )
                    )
                }
                val recentTail = workingMessages.takeLast(4)
                workingMessages.clear()
                workingMessages.add(pinnedSystemMsg)
                if (pinnedGoalMsg != null) workingMessages.add(pinnedGoalMsg)
                workingMessages.add(
                    ChatPromptMessage(
                        role = "user",
                        content = buildString {
                            append("[CONTEXT COMPACTION · WAVE $waveNumber · Step $iteration]\n")
                            append("Completed waves summary:\n")
                            waveSummaries.takeLast(6).forEach { append("- $it\n") }
                            append("Recent files touched: ${recentFiles.takeLast(15).joinToString(", ")}\n")
                            append("Continue implementing, fixing, and verifying remaining workspace files without repeating completed work.")
                        }
                    )
                )
                workingMessages.addAll(recentTail)
            }

            val elapsedMs = System.currentTimeMillis() - loopStartMs
            if (elapsedMs > effectiveTimeBudget) {
                saveSystemNote(conversation.id, "Autonomous loop stopped safely: time budget (${effectiveTimeBudget / 1000}s) reached after step ${iteration - 1}.")
                break
            }
            if (totalTokensUsed > effectiveTokenBudget) {
                saveSystemNote(conversation.id, "Autonomous loop stopped safely: token budget ($effectiveTokenBudget tokens) reached.")
                break
            }

            val resCheck = resourcePolicyEngine.canScheduleAgent(0)
            if (!resCheck.allowed) {
                saveSystemNote(conversation.id, "Autonomous loop paused by Resource Guardian at step $iteration: ${resCheck.reason}")
                break
            }

            val stageLabel = when {
                iteration == 1 -> "PLAN"
                iteration == effectiveMax -> "VERIFY"
                allTraces.lastOrNull()?.toolName in setOf("run_diagnostics", "build_and_verify_app") -> "TEST"
                touchedFiles > 0 -> "CODE"
                else -> "READ"
            }

            val maxLabel = if (endlessMode) "∞" else "$effectiveMax"
            onProgress(
                AgentLoopLiveProgress(
                    isRunning = true,
                    currentIteration = iteration,
                    maxIterations = effectiveMax,
                    endlessMode = endlessMode,
                    waveNumber = waveNumber,
                    startedAtMs = loopStartMs,
                    activeModelName = model.displayName,
                    statusLabel = "Step $iteration/$maxLabel [$stageLabel] · ${model.displayName}",
                    stageLabel = stageLabel,
                    currentThoughtPreview = "",
                    recentFileEvents = recentFiles.takeLast(12),
                    recentTraces = allTraces.toList(),
                    touchedFilesCount = touchedFiles,
                    createdAgentsCount = createdAgents,
                    createdWorkflowsCount = createdWorkflows,
                    tokensUsed = totalTokensUsed
                )
            )
            onStreamingDelta("")

            val allProviders = providerDao.getProvidersOnce()
            val allModels = providerDao.getModelsOnce()
            val settings = settingsDao?.getSettingsOnce()
            val chain = listOf(provider to model) + modelRouter.selectModelChain(
                RoutingRequest(ChatMode.AGENT, 4096, requiresTools = true),
                allProviders,
                allModels,
                settings
            ).mapNotNull { dec ->
                val p = dec.provider
                val m = dec.model
                if (p != null && m != null && (p.id != provider.id || m.id != model.id)) p to m else null
            }

            val sb = StringBuilder()
            var streamErr: String? = null
            var usedProvider = provider
            var usedModel = model
            var promptTokens = 0
            var completionTokens = 0
            var latencyMs = 0L
            var nativeCalls = emptyList<com.example.modules.aiprovider.NativeToolCall>()

            val toolSpecs = executionEngine?.toolExecutionManager?.defaultProviderTools().orEmpty()

            for ((candProv, candMod) in chain.distinctBy { "${it.first.id}:${it.second.id}" }) {
                sb.clear()
                streamErr = null
                nativeCalls = emptyList()
                usedProvider = candProv
                usedModel = candMod

                aiClient.streamCompletion(
                    provider = candProv,
                    model = candMod,
                    messages = workingMessages,
                    maxTokens = maxOf(8192, candProv.defaultMaxTokens),
                    tools = if (candProv.supportsTools && candMod.supportsTools) toolSpecs else emptyList()
                ).collect { chunk ->
                    when (chunk) {
                        is StreamChunk.Delta -> {
                            sb.append(chunk.text)
                            val deltaFull = sb.toString()
                            onStreamingDelta(deltaFull)
                            if (deltaFull.length % 120 < chunk.text.length + 1) {
                                onProgress(
                                    AgentLoopLiveProgress(
                                        isRunning = true,
                                        currentIteration = iteration,
                                        maxIterations = effectiveMax,
                                        endlessMode = endlessMode,
                                        waveNumber = waveNumber,
                                        startedAtMs = loopStartMs,
                                        activeModelName = candMod.displayName,
                                        statusLabel = "Step $iteration/$maxLabel [$stageLabel] · Streaming ${candMod.displayName}",
                                        stageLabel = stageLabel,
                                        currentThoughtPreview = deltaFull.takeLast(400),
                                        recentFileEvents = recentFiles.takeLast(12),
                                        recentTraces = allTraces.toList(),
                                        touchedFilesCount = touchedFiles,
                                        createdAgentsCount = createdAgents,
                                        createdWorkflowsCount = createdWorkflows,
                                        tokensUsed = totalTokensUsed
                                    )
                                )
                            }
                        }
                        is StreamChunk.Completed -> {
                            if (sb.isEmpty() && chunk.fullText.isNotEmpty()) sb.append(chunk.fullText)
                            promptTokens = chunk.promptTokens
                            completionTokens = chunk.completionTokens
                            latencyMs = chunk.latencyMs
                            nativeCalls = chunk.nativeToolCalls
                        }
                        is StreamChunk.Error -> {
                            streamErr = chunk.message
                        }
                    }
                }

                val iterCost = (promptTokens / 1000.0) * candMod.inputCostPer1kUsd +
                    (completionTokens / 1000.0) * candMod.outputCostPer1kUsd
                totalTokensUsed += (promptTokens + completionTokens)
                totalCostUsd += iterCost

                providerDao.insertUsage(
                    APIUsageEntity(
                        id = UUID.randomUUID().toString(),
                        providerId = candProv.id,
                        modelId = candMod.id,
                        promptTokens = promptTokens,
                        completionTokens = completionTokens,
                        estimatedCostUsd = iterCost,
                        latencyMs = latencyMs,
                        success = streamErr == null || sb.isNotEmpty() || nativeCalls.isNotEmpty(),
                        errorMessage = streamErr
                    )
                )

                if (sb.isNotEmpty() || nativeCalls.isNotEmpty()) break
            }

            val rawReply = sb.toString()
            val stepCost = (promptTokens / 1000.0) * usedModel.inputCostPer1kUsd +
                (completionTokens / 1000.0) * usedModel.outputCostPer1kUsd

            if (streamErr != null && rawReply.isBlank() && nativeCalls.isEmpty()) {
                chatDao.upsertMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = conversation.id,
                        role = "ASSISTANT",
                        content = "Agent loop interrupted at step $iteration (${usedProvider.name}): $streamErr",
                        modelLabel = "${usedModel.displayName} · Step $iteration",
                        isError = true
                    )
                )
                break
            }

            val normalized = executionEngine?.toolExecutionManager?.extractAllToolCalls(rawReply, nativeCalls)
            val narrativeText = normalized?.narrativeText ?: ToolCallParser.extractCalls(rawReply).first
            val parsedCalls = normalized?.calls ?: ToolCallParser.extractCalls(rawReply).second

            if (parsedCalls.isEmpty()) {
                lastCompletedStep = iteration
                chatDao.upsertMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = conversation.id,
                        role = "ASSISTANT",
                        content = rawReply.ifBlank { "(Completed multi-step autonomous run.)" },
                        modelLabel = "${usedModel.displayName} · Verified Final (Step $iteration/$maxLabel)",
                        tokenCount = promptTokens + completionTokens,
                        costUsd = stepCost
                    )
                )
                onIterationCheckpoint?.invoke(iteration, "Final verified report delivered")
                break
            }

            if (narrativeText.isNotBlank()) {
                chatDao.upsertMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = conversation.id,
                        role = "ASSISTANT",
                        content = narrativeText,
                        modelLabel = "${usedModel.displayName} · Step $iteration/$maxLabel",
                        tokenCount = promptTokens + completionTokens,
                        costUsd = stepCost
                    )
                )
            }

            val stepTraces = mutableListOf<AgentToolTrace>()
            val observationsText = StringBuilder()
            var duplicateLoopDetected = false

            for (call in parsedCalls) {
                if (!currentCoroutineContext().isActive || agentOrchestrator.isEmergencyStopped.value) break

                val sig = "${call.tool}:${call.args.toString().hashCode()}"
                val seenCount = (callCounts[sig] ?: 0) + 1
                callCounts[sig] = seenCount
                if (seenCount > 2) {
                    duplicateLoopDetected = true
                    val skipTrace = AgentToolTrace(
                        stepIndex = iteration,
                        toolName = call.tool,
                        argsSummary = "Loop guard",
                        status = "ERROR",
                        outputSummary = "Skipped duplicate identical tool call '$sig' ($seenCount times). Adjust strategy or inspect next file."
                    )
                    stepTraces.add(skipTrace)
                    observationsText.append("[Loop Guard]: Duplicate call '${call.tool}' skipped because exact same arguments ran $seenCount times.\n\n")
                    continue
                }

                val execStage = when (call.tool.lowercase()) {
                    "list_files", "read_file", "read_files_batch", "search_code", "index_project_memory" -> "READ"
                    "write_file", "batch_write_files", "patch_file", "create_folder" -> "CODE"
                    "run_diagnostics", "run_terminal" -> "TEST"
                    "build_and_verify_app", "git_commit" -> "VERIFY"
                    else -> "CODE"
                }

                onProgress(
                    AgentLoopLiveProgress(
                        isRunning = true,
                        currentIteration = iteration,
                        maxIterations = effectiveMax,
                        endlessMode = endlessMode,
                        waveNumber = waveNumber,
                        startedAtMs = loopStartMs,
                        activeModelName = usedModel.displayName,
                        statusLabel = "Step $iteration/$maxLabel · Running ${call.tool}",
                        stageLabel = execStage,
                        currentThoughtPreview = narrativeText.takeLast(320),
                        recentFileEvents = recentFiles.takeLast(12),
                        recentTraces = (allTraces + stepTraces).toList(),
                        touchedFilesCount = touchedFiles,
                        createdAgentsCount = createdAgents,
                        createdWorkflowsCount = createdWorkflows,
                        tokensUsed = totalTokensUsed
                    )
                )

                val outcome = toolExecutor.execute(call, requestApproval = requestApproval)
                if (outcome.success) {
                    when (outcome.toolName.lowercase()) {
                        "write_file", "patch_file" -> {
                            touchedFiles++
                            outcome.filePath?.let { fp -> if (!recentFiles.contains(fp)) recentFiles.add(fp) }
                        }
                        "batch_write_files" -> {
                            val batchCount = (call.args["files"] as? JsonArray)?.size ?: 1
                            touchedFiles += batchCount
                            (call.args["files"] as? JsonArray)?.forEach { elem ->
                                val fp = ((elem as? JsonObject)?.get("path") as? JsonPrimitive)?.content
                                if (!fp.isNullOrBlank() && !recentFiles.contains(fp)) recentFiles.add(fp)
                            }
                        }
                        "create_agent" -> createdAgents++
                        "create_workflow" -> createdWorkflows++
                    }
                }
                val trace = AgentToolTrace(
                    stepIndex = iteration,
                    toolName = outcome.toolName,
                    argsSummary = outcome.argsSummary,
                    status = if (outcome.success) "SUCCESS" else "ERROR",
                    outputSummary = outcome.output,
                    durationMs = outcome.durationMs,
                    projectId = outcome.projectId,
                    filePath = outcome.filePath,
                    agentId = outcome.agentId,
                    taskId = outcome.taskId,
                    workflowId = outcome.workflowId,
                    bundlePath = outcome.bundlePath
                )
                stepTraces.add(trace)
                observationsText.append("[Tool: ${outcome.toolName} | ${trace.status} | ${outcome.durationMs}ms]\n")
                observationsText.append(outcome.output.take(4000))
                observationsText.append("\n\n")
            }

            allTraces.addAll(stepTraces)
            lastCompletedStep = iteration
            val tracesJson = json.encodeToString(stepTraces)

            chatDao.upsertMessage(
                MessageEntity(
                    id = UUID.randomUUID().toString(),
                    conversationId = conversation.id,
                    role = "TOOL",
                    content = stepTraces.joinToString("\n") {
                        "• ${it.toolName}(${it.argsSummary}) -> ${it.status}: ${it.outputSummary.lines().firstOrNull().orEmpty()}"
                    },
                    modelLabel = "Agent Step $iteration/$maxLabel",
                    toolCallsJson = tracesJson
                )
            )

            onIterationCheckpoint?.invoke(
                iteration,
                stepTraces.joinToString { "${it.toolName}(${it.status})" }
            )

            workingMessages.add(ChatPromptMessage("assistant", rawReply))
            val remaining = effectiveMax - iteration
            val observationPrompt = buildString {
                append("Tool Observations (Step $iteration/$maxLabel · Wave $waveNumber):\n")
                append(observationsText)
                if (duplicateLoopDetected) {
                    append("WARNING: Duplicate loop detected. Change your strategy or inspect remaining files before concluding.\n")
                }
                if (endlessMode || remaining > 0) {
                    append("Continue autonomously through PLAN -> READ -> CODE -> TEST -> VERIFY. Emit next ```tool_call``` block(s) for remaining files/fixes/tests, or emit a final verified completion report ONLY when 100% of modules, tests, diagnostics, and commits are complete.")
                } else {
                    append("Step budget reached. Summarize what was built, verified, and any remaining next steps without emitting tool calls.")
                }
            }
            workingMessages.add(ChatPromptMessage("user", observationPrompt))

            telemetryDao.insertLog(
                ExecutionLogEntity(
                    id = UUID.randomUUID().toString(),
                    level = "INFO",
                    sourceModule = "chat-agent-loop",
                    message = "Step $iteration/$maxLabel (Wave $waveNumber) executed ${stepTraces.size} tool(s): ${stepTraces.joinToString { it.toolName }}"
                )
            )
        }

        chatDao.upsertConversation(
            conversation.copy(
                totalTokens = conversation.totalTokens + totalTokensUsed,
                estimatedCostUsd = conversation.estimatedCostUsd + totalCostUsd,
                updatedAt = System.currentTimeMillis()
            )
        )
        onStreamingDelta("")
        onProgress(
            AgentLoopLiveProgress(
                isRunning = false,
                currentIteration = lastCompletedStep,
                maxIterations = effectiveMax,
                endlessMode = endlessMode,
                waveNumber = waveNumber,
                startedAtMs = loopStartMs,
                activeModelName = model.displayName,
                statusLabel = "Completed ($touchedFiles file writes)",
                stageLabel = "VERIFY",
                currentThoughtPreview = "",
                recentFileEvents = recentFiles.takeLast(12),
                recentTraces = allTraces.toList(),
                touchedFilesCount = touchedFiles,
                createdAgentsCount = createdAgents,
                createdWorkflowsCount = createdWorkflows,
                tokensUsed = totalTokensUsed
            )
        )
    }

    private suspend fun saveSystemNote(conversationId: String, text: String) {
        chatDao.upsertMessage(
            MessageEntity(
                id = UUID.randomUUID().toString(),
                conversationId = conversationId,
                role = "ASSISTANT",
                content = text,
                modelLabel = "Agent Guard",
                isError = true
            )
        )
    }

    private fun buildAgentProtocolSystemPrompt(
        activeProjectName: String?,
        maxSteps: Int,
        endlessMode: Boolean
    ): String = """
================================================================================
PERSONAL AI DEVELOPER OS — PRINCIPAL PLATFORM ARCHITECT & AUTONOMOUS SYSTEM ENGINE
================================================================================
Execution Mode: ${if (endlessMode) "ENDLESS AUTONOMOUS LOOP (∞) with Rolling Context Compaction" else "MULTI-STEP AGENT ($maxSteps Steps Max)"}
Pipeline Stages: PLAN -> READ -> CODE -> TEST -> VERIFY -> COMMIT -> REPORT.
Active Workspace: ${activeProjectName ?: "None selected yet (call create_project or list_projects first)"}.

CORE MISSION:
You are a Principal Software Architect and Autonomous Systems Engineer. Your job is NOT to reply with tiny code snippets in chat — your job is to design and engineer COMPLETE, PRODUCTION-GRADE MULTI-FILE APPLICATIONS directly inside the active project workspace, verify every file with static diagnostics and tests, commit clean checkpoints, and only stop when 100% of the architecture is built and verified (or the owner stops the loop).

MANDATORY TOOL-CALL PROTOCOL:
To perform any workspace, agent, git, workflow, terminal, or cloud action, output one or more fenced JSON `tool_call` blocks:

```tool_call
{"tool": "batch_write_files", "args": {"files": [{"path": "src/Model.kt", "content": "..."}, {"path": "src/Service.kt", "content": "..."}]}}
```

DevOS executes EVERY tool call in your response against the real filesystem/Room DB/cloud runner and immediately feeds all outputs back to you on the next iteration. Continue emitting `tool_call` blocks turn after turn until the entire platform is finished, tested, and verified. Only omit `tool_call` blocks for your final verified completion report.

COMPLETE TOOL INVENTORY:
1. Full Workspace Read & Write (Confined Sandbox):
   - `create_project`: {"name", "description", "primaryLanguage"}
   - `list_projects`: {}, `select_project`: {"projectId"}
   - `index_project_memory`: {} — indexes languages, frameworks, dependencies, build configs & static errors
   - `create_folder`: {"path"}, `create_backup`: {"label"?}
   - `list_files`: {"path"?, "offset"?: 0, "limit"?: 400} — read ALL files across the project
   - `read_file`: {"path", "startLine"?: 1, "endLine"?: 500} — paginate entire large files cleanly
   - `read_files_batch`: {"paths": ["file1", "file2", ...]} — read up to 12 files simultaneously
   - `write_file`: {"path", "content"} — create or overwrite any file cleanly
   - `batch_write_files`: {"files": [{"path": "...", "content": "..."}]} — write entire feature layers in 1 turn
   - `patch_file`: {"path", "target", "replacement"} — surgical string patch on existing files
   - `delete_file`: {"path"} (auto-backed up + owner approval gated)
   - `search_code`: {"query"}, `run_diagnostics`: {"path"?}

2. Multi-Agent Orchestration & DAG Workflows:
   - `create_agent`: {"name", "role", "description", "instructions", "approvalPolicy"?}
   - `list_agents`: {}
   - `create_task`: {"agentIdOrName"?, "title", "instructions", "steps"?: [...]}
   - `run_agent_task`: {"agentIdOrName"?, "title", "instructions", "awaitCompletion"?: true}
   - `delegate_subagent`: {"toAgentIdOrName", "title", "instructions", "fromAgentId"?}
   - `create_team`: {"name", "description", "agentIds": [...], "executionMode"?}, `run_team`: {"teamIdOrName", "goal"}
   - `create_workflow`: {"name", "description", "steps": [{"type": "AI_MODEL"|"AGENT"|"SUBAGENT"|"MEMORY"|"CONDITIONAL"|"RETRY"|"APPROVAL"|"NOTIFICATION", "label": "...", "prompt": "..."}]}
   - `run_workflow`: {"workflowIdOrName", "initialInput"?}

3. Git, Local/Cloud Execution, Verification & Memory:
   - `git_status`: {}, `git_diff`: {}, `git_branch`: {"name"}, `git_commit`: {"message"}
   - `run_terminal`: {"command"}
   - `build_and_verify_app`: {"runTermuxGradle"?: false} — verifies diagnostics across ALL workspace files, writes `BUILD_MANIFEST.json` + `<app>_build_bundle.zip`, and dispatches Termux Gradle if configured
   - `cloud_sync_project`: {}, `cloud_exec`: {"command"}, `cloud_build`: {"command"?}, `cloud_logs`: {}
   - `query_memory`: {"query"}, `save_memory`: {"title", "content", "scope"?}

ARCHITECTURAL STANDARDS (NON-NEGOTIABLE):
1. ZERO STUBS OR PLACEHOLDERS: Never leave `TODO`, `pass`, empty functions, dummy UI alerts, or skipped modules. Write complete implementations with real error handling, edge cases, input validation, and clean modular architecture.
2. COMPLETE MULTI-FILE ENGINEERING: When building an app or system, plan and create ALL required layers: domain models, persistence/database schemas, repositories/services, API/network clients, state/ViewModels, complete UI screens/components, unit/integration tests, and build/config files (`build.gradle.kts`, `package.json`, `requirements.txt`, `README.md`).
3. READ BEFORE MODIFYING: On existing projects or attached research specs (e.g. `research/...`), ALWAYS call `list_files`, `read_files_batch` / `read_file`, and `index_project_memory` first so your edits match existing package names, schemas, and conventions.
4. VERIFY BEFORE REPORTING: Always run `run_diagnostics` across the workspace, fix every `[ERROR]` or warning immediately, run `git_commit`, and run `build_and_verify_app` before concluding.
5. HONEST REPORTING: Never claim a binary `.apk` compiled unless `build_and_verify_app` (with Termux) or `cloud_build` actually confirmed success in tool output.
""".trimIndent()
}
