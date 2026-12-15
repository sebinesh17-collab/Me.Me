package com.example.modules.engine

import com.example.modules.aiprovider.NativeToolCall
import com.example.modules.aiprovider.ProviderToolSpec
import com.example.modules.chat.ChatToolExecutor
import com.example.modules.chat.ParsedToolCall
import com.example.modules.chat.PendingToolApproval
import com.example.modules.chat.ToolCallParser
import com.example.modules.chat.ToolExecutionOutcome
import com.example.modules.core.database.AgentEntity
import com.example.modules.orchestrator.AgentOrchestrator
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.ConcurrentHashMap

data class NormalizedToolBatch(
    val narrativeText: String,
    val calls: List<ParsedToolCall>,
    val parseWarning: String? = null
)

class ToolExecutionManager(
    private val chatToolExecutor: ChatToolExecutor,
    private val agentOrchestrator: AgentOrchestrator
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val fileLocks = ConcurrentHashMap<String, Mutex>()

    fun extractAllToolCalls(
        rawReply: String,
        nativeCalls: List<NativeToolCall>
    ): NormalizedToolBatch {
        val (cleanText, fencedCalls) = ToolCallParser.extractCalls(rawReply)
        val convertedNative = nativeCalls.mapNotNull { nc ->
            runCatching {
                val elem = json.parseToJsonElement(nc.argumentsJson.ifBlank { "{}" })
                val argsObj = (elem as? JsonObject) ?: JsonObject(emptyMap())
                ParsedToolCall(tool = nc.name.trim(), args = argsObj)
            }.getOrNull()
        }

        val combined = (convertedNative + fencedCalls).distinctBy {
            "${it.tool}:${it.args}"
        }

        // Detect truncated/malformed tool_call fence so ErrorRecoveryEngine can repair it
        val hasOpenFence = rawReply.contains("```tool_call", ignoreCase = true) ||
            rawReply.contains("```tool", ignoreCase = true)
        val parseWarning = if (combined.isEmpty() && hasOpenFence) {
            "Model started a tool_call block but output appears truncated or invalid JSON."
        } else null

        return NormalizedToolBatch(
            narrativeText = cleanText,
            calls = combined,
            parseWarning = parseWarning
        )
    }

    suspend fun executeWithGuards(
        agent: AgentEntity,
        call: ParsedToolCall,
        taskId: String? = null,
        requestApproval: (suspend (PendingToolApproval) -> Boolean)? = null
    ): ToolExecutionOutcome {
        // Permission check for read-only agents attempting destructive writes
        if (!agentOrchestrator.hasToolPermission(agent, call.tool)) {
            return ToolExecutionOutcome(
                toolName = call.tool,
                success = false,
                output = "Permission denied: ${agent.name} (${agent.filePermissions}) is not permitted to invoke '${call.tool}'. Delegate to Senior Developer or Android Developer Agent.",
                argsSummary = call.tool,
                agentId = agent.id,
                taskId = taskId
            )
        }

        // Lock target file paths on mutating operations to prevent race conditions / overwrites
        val lockKeys = extractLockKeys(call)
        return if (lockKeys.isEmpty()) {
            chatToolExecutor.execute(call, relatedTaskId = taskId, requestApproval = requestApproval)
        } else if (lockKeys.size == 1) {
            val mutex = fileLocks.computeIfAbsent(lockKeys.first()) { Mutex() }
            mutex.withLock {
                chatToolExecutor.execute(call, relatedTaskId = taskId, requestApproval = requestApproval)
            }
        } else {
            // Canonical sorted acquisition prevents deadlocks if multiple coroutines touch overlapping files
            val sortedMutexes = lockKeys.distinct().sorted().map { k ->
                fileLocks.computeIfAbsent(k) { Mutex() }
            }
            acquireAllAndRun(sortedMutexes, 0) {
                chatToolExecutor.execute(call, relatedTaskId = taskId, requestApproval = requestApproval)
            }
        }
    }

    private suspend fun acquireAllAndRun(
        mutexes: List<Mutex>,
        index: Int,
        block: suspend () -> ToolExecutionOutcome
    ): ToolExecutionOutcome {
        if (index >= mutexes.size) return block()
        return mutexes[index].withLock {
            acquireAllAndRun(mutexes, index + 1, block)
        }
    }

    private fun extractLockKeys(call: ParsedToolCall): List<String> {
        val tool = call.tool.lowercase()
        if (tool !in setOf("write_file", "patch_file", "delete_file", "batch_write_files", "git_commit")) {
            return emptyList()
        }
        if (tool == "git_commit") return listOf("__git_workspace__")
        if (tool == "batch_write_files") {
            val files = (call.args["files"] as? JsonArray).orEmpty()
            return files.mapNotNull { elem ->
                ((elem as? JsonObject)?.get("path") as? JsonPrimitive)?.content?.trim()
            }.filter { it.isNotBlank() }
        }
        val path = (call.args["path"] as? JsonPrimitive)?.content?.trim()
        return if (!path.isNullOrBlank()) listOf(path) else emptyList()
    }

    fun defaultProviderTools(): List<ProviderToolSpec> = listOf(
        ProviderToolSpec(
            name = "list_files",
            description = "List files inside the active project workspace.",
            parametersJsonSchema = """{"type":"object","properties":{"path":{"type":"string"},"offset":{"type":"integer"},"limit":{"type":"integer"}}}"""
        ),
        ProviderToolSpec(
            name = "read_file",
            description = "Read a file inside the active project workspace with optional line range.",
            parametersJsonSchema = """{"type":"object","properties":{"path":{"type":"string"},"startLine":{"type":"integer"},"endLine":{"type":"integer"}},"required":["path"]}"""
        ),
        ProviderToolSpec(
            name = "read_files_batch",
            description = "Read up to 12 workspace files in one batch call.",
            parametersJsonSchema = """{"type":"object","properties":{"paths":{"type":"array","items":{"type":"string"}}},"required":["paths"]}"""
        ),
        ProviderToolSpec(
            name = "write_file",
            description = "Create or overwrite a file in the active project workspace.",
            parametersJsonSchema = """{"type":"object","properties":{"path":{"type":"string"},"content":{"type":"string"}},"required":["path","content"]}"""
        ),
        ProviderToolSpec(
            name = "batch_write_files",
            description = "Write multiple files in one atomic batch call.",
            parametersJsonSchema = """{"type":"object","properties":{"files":{"type":"array","items":{"type":"object","properties":{"path":{"type":"string"},"content":{"type":"string"}},"required":["path","content"]}}},"required":["files"]}"""
        ),
        ProviderToolSpec(
            name = "patch_file",
            description = "Replace an exact target snippet inside an existing workspace file.",
            parametersJsonSchema = """{"type":"object","properties":{"path":{"type":"string"},"target":{"type":"string"},"replacement":{"type":"string"}},"required":["path","target","replacement"]}"""
        ),
        ProviderToolSpec(
            name = "search_code",
            description = "Search workspace files for a text/symbol query.",
            parametersJsonSchema = """{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}"""
        ),
        ProviderToolSpec(
            name = "run_diagnostics",
            description = "Run static diagnostics across a specific file or entire project workspace.",
            parametersJsonSchema = """{"type":"object","properties":{"path":{"type":"string"}}}"""
        ),
        ProviderToolSpec(
            name = "delegate_subagent",
            description = "Delegate a scoped sub-task to another specialized sub-agent.",
            parametersJsonSchema = """{"type":"object","properties":{"toAgentIdOrName":{"type":"string"},"title":{"type":"string"},"instructions":{"type":"string"}},"required":["toAgentIdOrName","instructions"]}"""
        ),
        ProviderToolSpec(
            name = "build_and_verify_app",
            description = "Verify diagnostics across all workspace files, build workspace manifest/bundle, and trigger Termux/Cloud build if configured.",
            parametersJsonSchema = """{"type":"object","properties":{"runTermuxGradle":{"type":"boolean"}}}"""
        ),
        ProviderToolSpec(
            name = "git_commit",
            description = "Commit current workspace changes with a descriptive message.",
            parametersJsonSchema = """{"type":"object","properties":{"message":{"type":"string"}},"required":["message"]}"""
        )
    )
}
