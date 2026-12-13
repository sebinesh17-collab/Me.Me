package com.example.modules.chat

import android.content.Context
import com.example.modules.aiprovider.AIProviderClient
import com.example.modules.aiprovider.ChatPromptMessage
import com.example.modules.aiprovider.StreamChunk
import com.example.modules.codeeditor.CodeEditorEngine
import com.example.modules.core.database.AIModelEntity
import com.example.modules.core.database.AIProviderDao
import com.example.modules.core.database.AIProviderEntity
import com.example.modules.core.database.AgentDao
import com.example.modules.core.database.AgentEntity
import com.example.modules.core.database.AgentTaskEntity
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
    val statusLabel: String = "",
    val recentTraces: List<AgentToolTrace> = emptyList(),
    val touchedFilesCount: Int = 0,
    val createdAgentsCount: Int = 0,
    val createdWorkflowsCount: Int = 0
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

        // Fallback: bare JSON object with "tool" field when model omitted code fences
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
    private val telemetryDao: MemoryAndTelemetryDao
) {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    suspend fun execute(call: ParsedToolCall, relatedTaskId: String? = null): ToolExecutionOutcome {
        val start = System.currentTimeMillis()
        val args = call.args
        val argsPreview = args.entries.joinToString(", ") { (k, v) ->
            val str = (v as? JsonPrimitive)?.content ?: v.toString()
            "$k=${str.take(40)}"
        }.take(140)

        val outcome = try {
            when (call.tool.lowercase()) {
                "create_project" -> execCreateProject(args, argsPreview)
                "list_projects" -> execListProjects(argsPreview)
                "select_project" -> execSelectProject(args, argsPreview)
                "list_files" -> execListFiles(args, argsPreview)
                "read_file" -> execReadFile(args, argsPreview)
                "write_file" -> execWriteFile(args, argsPreview)
                "patch_file" -> execPatchFile(args, argsPreview)
                "delete_file" -> execDeleteFile(args, argsPreview)
                "search_code" -> execSearchCode(args, argsPreview)
                "run_diagnostics" -> execRunDiagnostics(args, argsPreview)
                "create_agent" -> execCreateAgent(args, argsPreview)
                "list_agents" -> execListAgents(argsPreview)
                "create_task" -> execCreateTask(args, argsPreview)
                "run_agent_task" -> execRunAgentTask(args, argsPreview)
                "create_workflow" -> execCreateWorkflow(args, argsPreview)
                "run_workflow" -> execRunWorkflow(args, argsPreview)
                "git_status" -> execGitStatus(argsPreview)
                "git_diff" -> execGitDiff(argsPreview)
                "git_branch" -> execGitBranch(args, argsPreview)
                "git_commit" -> execGitCommit(args, argsPreview)
                "run_terminal" -> execRunTerminal(args, argsPreview)
                "build_and_verify_app" -> execBuildAndVerifyApp(args, argsPreview)
                "query_memory" -> execQueryMemory(args, argsPreview)
                "save_memory" -> execSaveMemory(args, argsPreview)
                else -> ToolExecutionOutcome(
                    toolName = call.tool,
                    success = false,
                    output = "Unknown tool '${call.tool}'. Available: create_project, list_projects, select_project, list_files, read_file, write_file, patch_file, delete_file, search_code, run_diagnostics, create_agent, list_agents, create_task, run_agent_task, create_workflow, run_workflow, git_status, git_diff, git_branch, git_commit, run_terminal, build_and_verify_app, query_memory, save_memory.",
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

    private suspend fun execListFiles(args: JsonObject, preview: String): ToolExecutionOutcome {
        val proj = getOrCreateActiveProject()
        val sub = strArg(args, "path")?.trim('/', '\\').orEmpty()
        val root = File(proj.rootPath)
        val base = if (sub.isBlank()) root else projectManager.resolveConfined(root, sub)
        if (!base.exists()) {
            return ToolExecutionOutcome("list_files", false, "Path '$sub' does not exist in ${proj.name}.", preview, projectId = proj.id)
        }
        val files = base.walkTopDown()
            .filter { it.isFile && !it.path.contains("${File.separator}.devos-git${File.separator}") }
            .take(150)
            .map { "${it.relativeTo(root).path} (${it.length()} B)" }
            .toList()
        val text = if (files.isEmpty()) "(workspace has no files)" else files.joinToString("\n")
        return ToolExecutionOutcome("list_files", true, "Files in ${proj.name}:\n$text", preview, projectId = proj.id)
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
        val sliced = if (startLine != null || endLine != null) {
            val s = ((startLine ?: 1) - 1).coerceIn(0, lines.size)
            val e = (endLine ?: lines.size).coerceIn(s, lines.size)
            lines.subList(s, e).mapIndexed { idx, l -> "${s + idx + 1}: $l" }.joinToString("\n")
        } else {
            lines.take(300).mapIndexed { idx, l -> "${idx + 1}: $l" }.joinToString("\n")
        }
        return ToolExecutionOutcome(
            toolName = "read_file",
            success = true,
            output = "File $path (${lines.size} lines):\n$sliced",
            argsSummary = preview,
            projectId = proj.id,
            filePath = path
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
        val target = projectManager.resolveConfined(File(proj.rootPath), path)
        if (!target.exists()) {
            return ToolExecutionOutcome("delete_file", false, "File '$path' does not exist.", preview, projectId = proj.id, filePath = path)
        }
        target.deleteRecursively()
        projectManager.reindexProjectFiles(proj)
        return ToolExecutionOutcome("delete_file", true, "Deleted $path from ${proj.name}", preview, projectId = proj.id, filePath = path)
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
        agentOrchestrator.saveAgent(agent)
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
        val status = strArg(args, "status") ?: "COMPLETED"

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
            output = strArg(args, "output") ?: instructions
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

        val dispatched = agentOrchestrator.enqueueAndRunTask(
            agent = agent,
            title = title,
            input = instructions,
            projectId = activeProjectIdFlow.value
        )

        if (!awaitCompletion) {
            return ToolExecutionOutcome(
                toolName = "run_agent_task",
                success = true,
                output = "Dispatched task '${dispatched.title}' (id=${dispatched.id}) to agent '${agent.name}'.",
                argsSummary = "${agent.name}: $title",
                projectId = dispatched.projectId,
                agentId = agent.id,
                taskId = dispatched.id
            )
        }

        // Wait bounded time (up to 45s) for sequential low-RAM sub-agent completion
        var latest = agentDao.getTask(dispatched.id)
        var waitedMs = 0L
        while (latest != null && latest.status in listOf("QUEUED", "RUNNING") && waitedMs < 45_000L && currentCoroutineContext().isActive) {
            delay(250)
            waitedMs += 250
            latest = agentDao.getTask(dispatched.id)
        }

        val finalStatus = latest?.status ?: "UNKNOWN"
        val finalOut = latest?.output?.take(2500).orEmpty().ifBlank { latest?.error ?: latest?.checkpointSummary ?: "" }
        return ToolExecutionOutcome(
            toolName = "run_agent_task",
            success = finalStatus == "COMPLETED" || finalStatus == "AWAITING_APPROVAL",
            output = "Agent '${agent.name}' task '${dispatched.title}' -> status=$finalStatus:\n$finalOut",
            argsSummary = "${agent.name}: $title",
            projectId = dispatched.projectId,
            agentId = agent.id,
            taskId = dispatched.id
        )
    }

    private suspend fun resolveAgent(query: String?): AgentEntity {
        val all = agentDao.getAgentsOnce()
        if (!query.isNullOrBlank()) {
            all.firstOrNull { it.id.equals(query, true) || it.name.equals(query, true) }?.let { return it }
        }
        return all.firstOrNull { it.id == "agent_developer" }
            ?: all.firstOrNull { it.id == "agent_main_manager" }
            ?: all.firstOrNull()
            ?: AgentEntity(
                id = "agent_chat_default",
                name = "Chat Coder",
                role = "Implementation",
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
            success = exec.status == "COMPLETED",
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

    private suspend fun execRunTerminal(args: JsonObject, preview: String): ToolExecutionOutcome {
        val cmd = strArg(args, "command") ?: return ToolExecutionOutcome("run_terminal", false, "Missing 'command'.", preview)
        val scan = terminalEngine.inspectCommandSafety(cmd)
        if (scan.requiresExplicitApproval) {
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

        // Package portable source & build manifest ZIP bundle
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

        // Optional on-device Termux Gradle APK dispatch
        val settings = settingsDao.getSettingsOnce()
        val termuxStatus = if (runTermuxGradle && hasGradle) {
            val authorized = settings?.termuxAuthorized == true
            val cmd = if (hasWrapper) "bash ./gradlew assembleDebug" else "gradle assembleDebug"
            val dispatch = termuxBridge.dispatchToTermux(cmd, authorized)
            dispatch.getOrElse { "Termux dispatch skipped: ${it.message}" }
        } else if (hasGradle && termuxBridge.isTermuxInstalled() && settings?.termuxAuthorized == true) {
            "Termux Bridge ready; set runTermuxGradle=true or run `./gradlew assembleDebug` in Termux Terminal."
        } else {
            "On-device Android Studio / Termux Android SDK required to compile binary .apk; workspace source + Gradle bundle packaged."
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
    private val toolExecutor: ChatToolExecutor
) {
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    suspend fun runLoop(
        conversation: ConversationEntity,
        provider: AIProviderEntity,
        model: AIModelEntity,
        initialPromptMessages: List<ChatPromptMessage>,
        activeProjectName: String?,
        maxIterations: Int = 12,
        onProgress: (AgentLoopLiveProgress) -> Unit,
        onStreamingDelta: (String) -> Unit
    ) {
        val workingMessages = initialPromptMessages.toMutableList()
        val allTraces = mutableListOf<AgentToolTrace>()
        var touchedFiles = 0
        var createdAgents = 0
        var createdWorkflows = 0
        var totalTokensUsed = 0
        var totalCostUsd = 0.0

        val cappedMax = maxIterations.coerceIn(2, 24)

        // Inject Autonomous Coding Protocol system directive at index 0 / appended to system message
        val toolProtocol = buildAgentProtocolSystemPrompt(activeProjectName, cappedMax)
        if (workingMessages.isNotEmpty() && workingMessages[0].role == "system") {
            workingMessages[0] = workingMessages[0].copy(
                content = workingMessages[0].content + "\n\n" + toolProtocol
            )
        } else {
            workingMessages.add(0, ChatPromptMessage("system", toolProtocol))
        }

        for (iteration in 1..cappedMax) {
            if (!currentCoroutineContext().isActive || agentOrchestrator.isEmergencyStopped.value) {
                break
            }

            val resCheck = resourcePolicyEngine.canScheduleAgent(0)
            if (!resCheck.allowed) {
                saveSystemNote(conversation.id, "Autonomous loop paused by Resource Guardian at step $iteration: ${resCheck.reason}")
                break
            }

            onProgress(
                AgentLoopLiveProgress(
                    isRunning = true,
                    currentIteration = iteration,
                    maxIterations = cappedMax,
                    statusLabel = "Step $iteration/$cappedMax · Requesting ${model.displayName}...",
                    recentTraces = allTraces.toList(),
                    touchedFilesCount = touchedFiles,
                    createdAgentsCount = createdAgents,
                    createdWorkflowsCount = createdWorkflows
                )
            )
            onStreamingDelta("")

            val sb = StringBuilder()
            var streamErr: String? = null
            var promptTokens = 0
            var completionTokens = 0
            var latencyMs = 0L

            aiClient.streamCompletion(provider, model, workingMessages).collect { chunk ->
                when (chunk) {
                    is StreamChunk.Delta -> {
                        sb.append(chunk.text)
                        onStreamingDelta(sb.toString())
                    }
                    is StreamChunk.Completed -> {
                        if (sb.isEmpty() && chunk.fullText.isNotEmpty()) sb.append(chunk.fullText)
                        promptTokens = chunk.promptTokens
                        completionTokens = chunk.completionTokens
                        latencyMs = chunk.latencyMs
                    }
                    is StreamChunk.Error -> {
                        streamErr = chunk.message
                    }
                }
            }

            val rawReply = sb.toString()
            val iterCost = (promptTokens / 1000.0) * model.inputCostPer1kUsd +
                (completionTokens / 1000.0) * model.outputCostPer1kUsd
            totalTokensUsed += (promptTokens + completionTokens)
            totalCostUsd += iterCost

            providerDao.insertUsage(
                com.example.modules.core.database.APIUsageEntity(
                    id = UUID.randomUUID().toString(),
                    providerId = provider.id,
                    modelId = model.id,
                    promptTokens = promptTokens,
                    completionTokens = completionTokens,
                    estimatedCostUsd = iterCost,
                    latencyMs = latencyMs,
                    success = streamErr == null || rawReply.isNotBlank(),
                    errorMessage = streamErr
                )
            )

            if (streamErr != null && rawReply.isBlank()) {
                chatDao.upsertMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = conversation.id,
                        role = "ASSISTANT",
                        content = "Agent loop interrupted at step $iteration (${provider.name}): $streamErr",
                        modelLabel = "${model.displayName} · Step $iteration",
                        isError = true
                    )
                )
                break
            }

            val (narrativeText, parsedCalls) = ToolCallParser.extractCalls(rawReply)

            if (parsedCalls.isEmpty()) {
                // Final assistant answer (no further tool calls)
                chatDao.upsertMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = conversation.id,
                        role = "ASSISTANT",
                        content = rawReply.ifBlank { "(Completed multi-step autonomous run.)" },
                        modelLabel = "${model.displayName} · Agent Final ($iteration/${cappedMax})",
                        tokenCount = promptTokens + completionTokens,
                        costUsd = iterCost
                    )
                )
                break
            }

            // Record assistant's step thought if any
            if (narrativeText.isNotBlank()) {
                chatDao.upsertMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = conversation.id,
                        role = "ASSISTANT",
                        content = narrativeText,
                        modelLabel = "${model.displayName} · Step $iteration/$cappedMax",
                        tokenCount = promptTokens + completionTokens,
                        costUsd = iterCost
                    )
                )
            }

            // Execute every tool call in this step sequentially
            val stepTraces = mutableListOf<AgentToolTrace>()
            val observationsText = StringBuilder()

            for (call in parsedCalls) {
                if (!currentCoroutineContext().isActive || agentOrchestrator.isEmergencyStopped.value) break
                onProgress(
                    AgentLoopLiveProgress(
                        isRunning = true,
                        currentIteration = iteration,
                        maxIterations = cappedMax,
                        statusLabel = "Step $iteration/$cappedMax · Running ${call.tool}...",
                        recentTraces = (allTraces + stepTraces).toList(),
                        touchedFilesCount = touchedFiles,
                        createdAgentsCount = createdAgents,
                        createdWorkflowsCount = createdWorkflows
                    )
                )

                val outcome = toolExecutor.execute(call)
                if (outcome.success) {
                    when (outcome.toolName.lowercase()) {
                        "write_file", "patch_file" -> touchedFiles++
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
                observationsText.append(outcome.output.take(3500))
                observationsText.append("\n\n")
            }

            allTraces.addAll(stepTraces)
            val tracesJson = json.encodeToString(stepTraces)

            // Save persistent TOOL execution card message into chat thread
            chatDao.upsertMessage(
                MessageEntity(
                    id = UUID.randomUUID().toString(),
                    conversationId = conversation.id,
                    role = "TOOL",
                    content = stepTraces.joinToString("\n") {
                        "• ${it.toolName}(${it.argsSummary}) -> ${it.status}: ${it.outputSummary.lines().firstOrNull().orEmpty()}"
                    },
                    modelLabel = "Agent Step $iteration/${cappedMax}",
                    toolCallsJson = tracesJson
                )
            )

            // Feed assistant turn + tool observations back into conversation context for NEXT AI request
            workingMessages.add(ChatPromptMessage("assistant", rawReply))
            val remaining = cappedMax - iteration
            val observationPrompt = buildString {
                append("Tool Observations (Step $iteration/$cappedMax):\n")
                append(observationsText)
                if (remaining > 0) {
                    append("Continue autonomously ($remaining step(s) remaining). If more files, agents, tasks, workflows, diagnostic fixes, git commits, or build checks are needed, emit the next ```tool_call``` block(s). Only stop emitting ```tool_call``` blocks once everything requested is complete and verified.")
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
                    message = "Step $iteration/$cappedMax executed ${stepTraces.size} tool(s): ${stepTraces.joinToString { it.toolName }}"
                )
            )
        }

        // Update conversation totals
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
                currentIteration = cappedMax,
                maxIterations = cappedMax,
                statusLabel = "Completed",
                recentTraces = allTraces.toList(),
                touchedFilesCount = touchedFiles,
                createdAgentsCount = createdAgents,
                createdWorkflowsCount = createdWorkflows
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

    private fun buildAgentProtocolSystemPrompt(activeProjectName: String?, maxSteps: Int): String = """
AUTONOMOUS MULTI-STEP AGENT CODING PROTOCOL (Up to $maxSteps Request/Response Steps):
You are operating inside DevOS as a real autonomous coding & orchestration agent.
Active project workspace: ${activeProjectName ?: "None selected yet (call create_project or list_projects first)"}.

HOW TO EXECUTE MULTIPLE STEPS:
When you need to inspect, create projects, write/edit code files, create agents/tasks/workflows, commit git, or verify/package a build, output one or more fenced `tool_call` blocks in JSON:

```tool_call
{"tool": "create_project", "args": {"name": "MyApp", "description": "Android Kotlin app", "primaryLanguage": "Kotlin"}}
```

You can emit multiple ```tool_call``` blocks in one response or work incrementally step-by-step across up to $maxSteps turns. After each response, DevOS executes your tool calls on the real workspace/database and sends the exact tool outputs back to you for your next turn.
When ALL coding, agents, tasks, workflows, diagnostics, and build verification are finished, respond normally WITHOUT any `tool_call` block to deliver your final report.

AVAILABLE TOOLS:
1. Workspace & Code:
   - `create_project`: {"name", "description", "primaryLanguage"} (Kotlin/Java/Python/TypeScript/JavaScript)
   - `list_projects`: {}
   - `select_project`: {"projectId"}
   - `list_files`: {"path"?}
   - `read_file`: {"path", "startLine"?, "endLine"?}
   - `write_file`: {"path", "content"} — writes full file and runs static diagnostics automatically
   - `patch_file`: {"path", "target", "replacement"} — surgical edit
   - `delete_file`: {"path"}
   - `search_code`: {"query"}
   - `run_diagnostics`: {"path"?}
2. Agents, Tasks & Workflows:
   - `create_agent`: {"name", "role", "description", "instructions", "approvalPolicy"? ("AUTO_SAFE"|"REQUIRE_FOR_WRITE")}
   - `list_agents`: {}
   - `create_task`: {"agentIdOrName"?, "title", "instructions", "steps"?: ["step1", ...], "status"?}
   - `run_agent_task`: {"agentIdOrName"?, "title", "instructions", "awaitCompletion"?: true}
   - `create_workflow`: {"name", "description", "steps": [{"type": "AI_MODEL"|"AGENT"|"MEMORY"|"CONDITIONAL"|"NOTIFICATION", "label": "...", "prompt": "..."}]}
   - `run_workflow`: {"workflowIdOrName", "initialInput"?}
3. Git, Shell, Build & Memory:
   - `git_status`: {}, `git_diff`: {}, `git_branch`: {"name"}, `git_commit`: {"message"}
   - `run_terminal`: {"command"}
   - `build_and_verify_app`: {"runTermuxGradle"?: false} — verifies syntax/structure across all files, generates `builds/<app>_build_bundle.zip` + `BUILD_MANIFEST.json`, and optionally dispatches Gradle APK build via Termux Bridge if installed & authorized.
   - `query_memory`: {"query"}, `save_memory`: {"title", "content", "scope"?}

RULES:
- Take initiative: when the owner asks you to build/rebuild an app, create agents, run agents, create tasks/workflows, or verify/package an APK, DO IT directly with real tool calls rather than only writing prose instructions.
- Always run `run_diagnostics` or inspect `write_file` diagnostics and run `git_commit` + `build_and_verify_app` before finishing.
- Never claim a binary `.apk` was compiled unless `build_and_verify_app` confirmed Termux Gradle dispatch; otherwise clearly report the verified source bundle path and diagnostics.
""".trimIndent()
}
