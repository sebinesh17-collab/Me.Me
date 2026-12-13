package com.example.modules.workflow

import com.example.modules.aiprovider.AIProviderClient
import com.example.modules.aiprovider.ChatPromptMessage
import com.example.modules.aiprovider.StreamChunk
import com.example.modules.core.database.AIProviderDao
import com.example.modules.core.database.MemoryAndTelemetryDao
import com.example.modules.core.database.MemoryEntryEntity
import com.example.modules.core.database.NotificationEntity
import com.example.modules.core.database.SettingsDao
import com.example.modules.core.database.WorkflowDao
import com.example.modules.core.database.WorkflowEntity
import com.example.modules.core.database.WorkflowExecutionEntity
import com.example.modules.core.database.WorkflowNodeEntity
import com.example.modules.modelrouter.ChatMode
import com.example.modules.modelrouter.ModelRouter
import com.example.modules.modelrouter.RoutingRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class WorkflowNodeType(val label: String, val category: String) {
    START("Start", "Flow"),
    END("End", "Flow"),
    AI_MODEL("AI Model", "AI"),
    AGENT("Agent", "AI"),
    SUBAGENT("Subagent", "AI"),
    SKILL("Skill", "Extensions"),
    PLUGIN("Plugin", "Extensions"),
    MCP_TOOL("MCP Tool", "Extensions"),
    USER_INPUT("User Input", "Data"),
    FILE_INPUT("File Input", "Data"),
    FILE_OUTPUT("File Output", "Data"),
    HTTP_REQUEST("HTTP Request", "Network"),
    JSON_PARSER("JSON Parser", "Data"),
    PYTHON("Python", "Compute"),
    SHELL_COMMAND("Shell Command", "Compute"),
    GIT("Git", "Dev"),
    CONDITIONAL("Conditional", "Logic"),
    LOOP("Loop", "Logic"),
    DELAY("Delay", "Logic"),
    RETRY("Retry", "Logic"),
    APPROVAL("Approval Gate", "Security"),
    MEMORY("Memory", "Data"),
    DATABASE("Database", "Data"),
    NOTIFICATION("Notification", "System"),
    ERROR_HANDLER("Error Handler", "Logic")
}

data class WorkflowEdge(
    val id: String = UUID.randomUUID().toString().take(8),
    val fromNodeId: String,
    val toNodeId: String,
    val conditionLabel: String = ""
)

data class WorkflowValidationResult(
    val isValid: Boolean,
    val errors: List<String>,
    val warnings: List<String>
)

data class NodeExecutionTrace(
    val nodeId: String,
    val status: String, // WAITING, ACTIVE, COMPLETED, FAILED
    val durationMs: Long = 0L,
    val inputSummary: String = "",
    val outputSummary: String = "",
    val error: String? = null
)

class WorkflowEngine(
    private val workflowDao: WorkflowDao,
    private val providerDao: AIProviderDao,
    private val settingsDao: SettingsDao,
    private val telemetryDao: MemoryAndTelemetryDao,
    private val aiClient: AIProviderClient,
    private val modelRouter: ModelRouter,
    private val httpClient: OkHttpClient
) {
    fun observeWorkflows(): Flow<List<WorkflowEntity>> = workflowDao.observeWorkflows()
    fun observeNodes(workflowId: String): Flow<List<WorkflowNodeEntity>> = workflowDao.observeNodes(workflowId)
    fun observeExecutions(): Flow<List<WorkflowExecutionEntity>> = workflowDao.observeExecutions()

    suspend fun saveWorkflowWithNodes(
        workflow: WorkflowEntity,
        nodes: List<WorkflowNodeEntity>,
        edges: List<WorkflowEdge>
    ) {
        val edgeArray = JSONArray()
        edges.forEach { e ->
            edgeArray.put(JSONObject().apply {
                put("id", e.id)
                put("from", e.fromNodeId)
                put("to", e.toNodeId)
                put("label", e.conditionLabel)
            })
        }
        workflowDao.upsertWorkflow(workflow.copy(edgesJson = edgeArray.toString(), updatedAt = System.currentTimeMillis()))
        workflowDao.clearNodesForWorkflow(workflow.id)
        workflowDao.upsertNodes(nodes)
    }

    suspend fun deleteWorkflow(workflowId: String) {
        workflowDao.clearNodesForWorkflow(workflowId)
        workflowDao.deleteWorkflow(workflowId)
    }

    fun parseEdges(edgesJson: String): List<WorkflowEdge> {
        return runCatching {
            val arr = JSONArray(edgesJson)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                WorkflowEdge(
                    id = obj.optString("id", "e_$i"),
                    fromNodeId = obj.getString("from"),
                    toNodeId = obj.getString("to"),
                    conditionLabel = obj.optString("label", "")
                )
            }
        }.getOrDefault(emptyList())
    }

    fun validateWorkflow(nodes: List<WorkflowNodeEntity>, edges: List<WorkflowEdge>): WorkflowValidationResult {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        val starts = nodes.filter { it.nodeType == WorkflowNodeType.START.name }
        val ends = nodes.filter { it.nodeType == WorkflowNodeType.END.name }
        if (starts.isEmpty()) errors.add("Workflow requires a START node.")
        if (starts.size > 1) warnings.add("Multiple START nodes detected; first will be used.")
        if (ends.isEmpty()) warnings.add("No END node found; execution stops at terminal leaf.")

        val nodeIds = nodes.map { it.id }.toSet()
        edges.forEach { edge ->
            if (edge.fromNodeId !in nodeIds || edge.toNodeId !in nodeIds) {
                errors.add("Broken connection referencing missing node (${edge.fromNodeId} -> ${edge.toNodeId}).")
            }
        }
        if (starts.isNotEmpty()) {
            val reachable = mutableSetOf<String>()
            val queue = ArrayDeque<String>()
            queue.add(starts.first().id)
            while (queue.isNotEmpty()) {
                val curr = queue.removeFirst()
                if (reachable.add(curr)) {
                    edges.filter { it.fromNodeId == curr }.forEach { queue.add(it.toNodeId) }
                }
            }
            val unreachable = nodes.filter { it.id !in reachable }
            if (unreachable.isNotEmpty()) {
                warnings.add("${unreachable.size} disconnected node(s): ${unreachable.joinToString { it.label }}")
            }
        }
        return WorkflowValidationResult(errors.isEmpty(), errors, warnings)
    }

    suspend fun executeWorkflow(
        workflow: WorkflowEntity,
        initialInput: String = "",
        stepByStep: Boolean = false,
        onNodeUpdate: (Map<String, NodeExecutionTrace>) -> Unit = {}
    ): WorkflowExecutionEntity = withContext(Dispatchers.IO) {
        val nodes = workflowDao.getNodesOnce(workflow.id)
        val edges = parseEdges(workflow.edgesJson)
        val validation = validateWorkflow(nodes, edges)
        val execId = "wfexec_" + UUID.randomUUID().toString().take(8)

        if (!validation.isValid) {
            val failed = WorkflowExecutionEntity(
                id = execId,
                workflowId = workflow.id,
                status = "FAILED",
                errorDetails = validation.errors.joinToString("; "),
                finishedAt = System.currentTimeMillis()
            )
            workflowDao.upsertExecution(failed)
            return@withContext failed
        }

        val traces = nodes.associate {
            it.id to NodeExecutionTrace(nodeId = it.id, status = "WAITING")
        }.toMutableMap()
        onNodeUpdate(traces.toMap())

        val vars = JSONObject(runCatching { workflow.variablesJson }.getOrElse { "{}" })
        if (initialInput.isNotBlank()) vars.put("input", initialInput)

        val startNode = nodes.first { it.nodeType == WorkflowNodeType.START.name }
        var current: WorkflowNodeEntity? = startNode
        var safetyIterations = 0
        var lastOutput = initialInput

        var execution = WorkflowExecutionEntity(
            id = execId,
            workflowId = workflow.id,
            status = "RUNNING",
            currentNodeId = startNode.id,
            contextDataJson = vars.toString()
        )
        workflowDao.upsertExecution(execution)

        while (current != null && safetyIterations < 40) {
            safetyIterations++
            val node = current
            val startMs = System.currentTimeMillis()
            traces[node.id] = NodeExecutionTrace(node.id, "ACTIVE", inputSummary = lastOutput.take(180))
            onNodeUpdate(traces.toMap())

            if (stepByStep) delay(350)

            val config = runCatching { JSONObject(node.configJson) }.getOrElse { JSONObject() }
            try {
                val stepOut = runSingleNode(node, config, lastOutput, vars)
                lastOutput = stepOut
                vars.put("lastOutput", stepOut)
                vars.put("node_${node.id}", stepOut)
                val duration = System.currentTimeMillis() - startMs
                traces[node.id] = NodeExecutionTrace(
                    nodeId = node.id,
                    status = "COMPLETED",
                    durationMs = duration,
                    inputSummary = vars.optString("input").take(120),
                    outputSummary = stepOut.take(240)
                )
                onNodeUpdate(traces.toMap())

                if (node.nodeType == WorkflowNodeType.END.name) break

                val outEdges = edges.filter { it.fromNodeId == node.id }
                val nextEdge = if (node.nodeType == WorkflowNodeType.CONDITIONAL.name && outEdges.size > 1) {
                    val condMatched = stepOut == "true"
                    outEdges.firstOrNull {
                        it.conditionLabel.equals(if (condMatched) "true" else "false", ignoreCase = true)
                    } ?: outEdges.first()
                } else {
                    outEdges.firstOrNull()
                }
                current = nextEdge?.let { edge -> nodes.firstOrNull { it.id == edge.toNodeId } }
            } catch (t: Throwable) {
                val duration = System.currentTimeMillis() - startMs
                traces[node.id] = NodeExecutionTrace(node.id, "FAILED", duration, error = t.message)
                onNodeUpdate(traces.toMap())
                val errorNodeEdge = edges.firstOrNull { it.fromNodeId == node.id && it.conditionLabel.equals("error", true) }
                if (errorNodeEdge != null) {
                    vars.put("error", t.message ?: "Error")
                    current = nodes.firstOrNull { it.id == errorNodeEdge.toNodeId }
                } else {
                    val failed = execution.copy(
                        status = "FAILED",
                        currentNodeId = node.id,
                        nodeStatesJson = serializeTraces(traces),
                        contextDataJson = vars.toString(),
                        errorDetails = "${node.label}: ${t.message}",
                        finishedAt = System.currentTimeMillis()
                    )
                    workflowDao.upsertExecution(failed)
                    workflowDao.upsertWorkflow(workflow.copy(lastStatus = "FAILED"))
                    return@withContext failed
                }
            }
        }

        val completed = execution.copy(
            status = "COMPLETED",
            currentNodeId = null,
            nodeStatesJson = serializeTraces(traces),
            contextDataJson = vars.toString(),
            finishedAt = System.currentTimeMillis()
        )
        workflowDao.upsertExecution(completed)
        workflowDao.upsertWorkflow(workflow.copy(lastStatus = "COMPLETED"))
        completed
    }

    private suspend fun runSingleNode(
        node: WorkflowNodeEntity,
        config: JSONObject,
        input: String,
        vars: JSONObject
    ): String {
        return when (node.nodeType) {
            WorkflowNodeType.START.name -> config.optString("initialPayload", input.ifBlank { "Workflow started" })
            WorkflowNodeType.END.name -> input
            WorkflowNodeType.DELAY.name -> {
                val ms = config.optLong("delayMs", 500L).coerceIn(50L, 10_000L)
                delay(ms)
                input
            }
            WorkflowNodeType.CONDITIONAL.name -> {
                val needle = config.optString("contains", "")
                val matched = if (needle.isNotBlank()) input.contains(needle, ignoreCase = true) else input.isNotBlank()
                matched.toString()
            }
            WorkflowNodeType.JSON_PARSER.name -> {
                val key = config.optString("key", "")
                val obj = JSONObject(input)
                if (key.isNotBlank()) obj.opt(key)?.toString().orEmpty() else obj.toString(2)
            }
            WorkflowNodeType.HTTP_REQUEST.name -> {
                val url = config.optString("url")
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    throw IllegalArgumentException("HTTP node requires http(s):// URL")
                }
                val req = Request.Builder().url(url).get().build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                    resp.body?.string()?.take(8000).orEmpty()
                }
            }
            WorkflowNodeType.MEMORY.name -> {
                val title = config.optString("title", "Workflow Note")
                telemetryDao.upsertMemory(
                    MemoryEntryEntity(
                        id = "mem_wf_${UUID.randomUUID().toString().take(6)}",
                        scope = "WORKFLOW",
                        scopeId = node.workflowId,
                        title = title,
                        content = input.take(1500),
                        keywords = title
                    )
                )
                "Saved to memory ($title)"
            }
            WorkflowNodeType.NOTIFICATION.name -> {
                telemetryDao.insertNotification(
                    NotificationEntity(
                        id = UUID.randomUUID().toString(),
                        category = "SYSTEM",
                        title = node.label,
                        message = input.take(240)
                    )
                )
                input
            }
            WorkflowNodeType.AI_MODEL.name, WorkflowNodeType.AGENT.name -> {
                val promptText = config.optString("prompt", "Summarize or process the following input:")
                val providers = providerDao.getProvidersOnce()
                val models = providerDao.getModelsOnce()
                val settings = settingsDao.getSettingsOnce()
                val decision = modelRouter.selectModel(RoutingRequest(ChatMode.DEVELOPER, 2048), providers, models, settings)
                if (decision.provider != null && decision.model != null) {
                    val sb = StringBuilder()
                    var err: String? = null
                    aiClient.streamCompletion(
                        decision.provider,
                        decision.model,
                        listOf(
                            ChatPromptMessage("system", "Execute workflow node '${node.label}' concisely."),
                            ChatPromptMessage("user", "$promptText\n\nInput:\n$input")
                        )
                    ).collect { chunk ->
                        when (chunk) {
                            is StreamChunk.Delta -> sb.append(chunk.text)
                            is StreamChunk.Error -> err = chunk.message
                            is StreamChunk.Completed -> Unit
                        }
                    }
                    if (err != null && sb.isEmpty()) throw IllegalStateException(err)
                    sb.toString()
                } else {
                    "[Local Passthrough — ${node.label}] $promptText -> ${input.take(200)}"
                }
            }
            else -> "[${node.nodeType}: ${node.label}] processed (${input.length} chars)"
        }
    }

    private fun serializeTraces(traces: Map<String, NodeExecutionTrace>): String {
        val obj = JSONObject()
        traces.forEach { (id, trace) ->
            obj.put(id, JSONObject().apply {
                put("status", trace.status)
                put("durationMs", trace.durationMs)
                put("output", trace.outputSummary)
                trace.error?.let { put("error", it) }
            })
        }
        return obj.toString()
    }

    fun exportWorkflowJson(workflow: WorkflowEntity, nodes: List<WorkflowNodeEntity>): String {
        return JSONObject().apply {
            put("name", workflow.name)
            put("description", workflow.description)
            put("version", workflow.version)
            put("edges", JSONArray(workflow.edgesJson))
            put("nodes", JSONArray().apply {
                nodes.forEach { n ->
                    put(JSONObject().apply {
                        put("id", n.id)
                        put("type", n.nodeType)
                        put("label", n.label)
                        put("config", n.configJson)
                        put("x", n.posX.toDouble())
                        put("y", n.posY.toDouble())
                    })
                }
            })
        }.toString(2)
    }

    suspend fun createStarterTemplate(name: String, description: String): WorkflowEntity {
        val wfId = "wf_" + UUID.randomUUID().toString().take(8)
        val startId = "${wfId}_start"
        val aiId = "${wfId}_ai"
        val memId = "${wfId}_mem"
        val endId = "${wfId}_end"

        val nodes = listOf(
            WorkflowNodeEntity(startId, wfId, WorkflowNodeType.START.name, "Trigger", "{\"initialPayload\":\"Analyze workspace\"}", 60f, 140f),
            WorkflowNodeEntity(aiId, wfId, WorkflowNodeType.AI_MODEL.name, "Code Audit", "{\"prompt\":\"Review architecture and key risks:\"}", 280f, 140f),
            WorkflowNodeEntity(memId, wfId, WorkflowNodeType.MEMORY.name, "Persist Findings", "{\"title\":\"Audit Snapshot\"}", 500f, 140f),
            WorkflowNodeEntity(endId, wfId, WorkflowNodeType.END.name, "Complete", "{}", 720f, 140f)
        )
        val edges = listOf(
            WorkflowEdge(fromNodeId = startId, toNodeId = aiId),
            WorkflowEdge(fromNodeId = aiId, toNodeId = memId),
            WorkflowEdge(fromNodeId = memId, toNodeId = endId)
        )
        val wf = WorkflowEntity(id = wfId, name = name, description = description, isTemplate = false)
        saveWorkflowWithNodes(wf, nodes, edges)
        return wf
    }
}
