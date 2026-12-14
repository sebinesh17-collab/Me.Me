package com.example.modules.workflow

import com.example.modules.aiprovider.AIProviderClient
import com.example.modules.aiprovider.ChatPromptMessage
import com.example.modules.aiprovider.StreamChunk
import com.example.modules.codeeditor.CodeEditorEngine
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
import com.example.modules.orchestrator.AgentOrchestrator
import com.example.modules.terminal.LocalTerminalEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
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
    val status: String, // WAITING, ACTIVE, COMPLETED, FAILED, AWAITING_APPROVAL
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
    private val httpClient: OkHttpClient,
    private val agentOrchestrator: AgentOrchestrator? = null,
    private val terminalEngine: LocalTerminalEngine? = null,
    private val projectsBaseDir: File? = null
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

    suspend fun duplicateWorkflow(source: WorkflowEntity): WorkflowEntity {
        val newWfId = "wf_" + UUID.randomUUID().toString().take(8)
        val oldNodes = workflowDao.getNodesOnce(source.id)
        val oldEdges = parseEdges(source.edgesJson)
        val idMap = oldNodes.associate { it.id to "${newWfId}_${UUID.randomUUID().toString().take(4)}" }
        val newNodes = oldNodes.map { n ->
            n.copy(id = idMap[n.id] ?: n.id, workflowId = newWfId)
        }
        val newEdges = oldEdges.map { e ->
            e.copy(
                id = UUID.randomUUID().toString().take(8),
                fromNodeId = idMap[e.fromNodeId] ?: e.fromNodeId,
                toNodeId = idMap[e.toNodeId] ?: e.toNodeId
            )
        }
        val copy = source.copy(
            id = newWfId,
            name = "${source.name} (Copy)",
            lastStatus = "IDLE",
            updatedAt = System.currentTimeMillis()
        )
        saveWorkflowWithNodes(copy, newNodes, newEdges)
        return copy
    }

    suspend fun importWorkflowJson(rawJson: String): WorkflowEntity {
        val obj = JSONObject(rawJson)
        val newWfId = "wf_" + UUID.randomUUID().toString().take(8)
        val nodesArr = obj.optJSONArray("nodes") ?: JSONArray()
        val edgesArr = obj.optJSONArray("edges") ?: JSONArray()

        val idMap = mutableMapOf<String, String>()
        val nodes = mutableListOf<WorkflowNodeEntity>()
        for (i in 0 until nodesArr.length()) {
            val n = nodesArr.getJSONObject(i)
            val oldId = n.optString("id", "n_$i")
            val newId = "${newWfId}_$i"
            idMap[oldId] = newId
            nodes.add(
                WorkflowNodeEntity(
                    id = newId,
                    workflowId = newWfId,
                    nodeType = n.optString("type", WorkflowNodeType.AI_MODEL.name),
                    label = n.optString("label", "Node $i"),
                    configJson = n.optString("config", "{}"),
                    posX = n.optDouble("x", 100.0 + i * 180.0).toFloat(),
                    posY = n.optDouble("y", 140.0).toFloat()
                )
            )
        }
        val edges = mutableListOf<WorkflowEdge>()
        for (i in 0 until edgesArr.length()) {
            val e = edgesArr.getJSONObject(i)
            val from = idMap[e.optString("from")] ?: continue
            val to = idMap[e.optString("to")] ?: continue
            edges.add(WorkflowEdge(fromNodeId = from, toNodeId = to, conditionLabel = e.optString("label", "")))
        }
        val wf = WorkflowEntity(
            id = newWfId,
            name = obj.optString("name", "Imported Workflow"),
            description = obj.optString("description", "Imported from JSON"),
            version = obj.optInt("version", 1)
        )
        saveWorkflowWithNodes(wf, nodes, edges)
        return wf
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
        approvalGranted: Boolean = false,
        startFromNodeId: String? = null,
        onNodeUpdate: (Map<String, NodeExecutionTrace>) -> Unit = {}
    ): WorkflowExecutionEntity = withContext(Dispatchers.IO) {
        val freshWorkflow = workflowDao.getWorkflow(workflow.id) ?: workflow
        val nodes = workflowDao.getNodesOnce(freshWorkflow.id)
        val edges = parseEdges(freshWorkflow.edgesJson)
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

        val startNode = startFromNodeId?.let { id -> nodes.firstOrNull { it.id == id } }
            ?: nodes.first { it.nodeType == WorkflowNodeType.START.name }
        var current: WorkflowNodeEntity? = startNode
        var safetyIterations = 0
        var lastOutput = initialInput
        var pendingRetries = 0

        val execution = WorkflowExecutionEntity(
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

            if (stepByStep) delay(300)

            val config = runCatching { JSONObject(node.configJson) }.getOrElse { JSONObject() }

            // Human Approval Gate node pause unless already approved
            if (node.nodeType == WorkflowNodeType.APPROVAL.name && !approvalGranted) {
                traces[node.id] = NodeExecutionTrace(
                    nodeId = node.id,
                    status = "AWAITING_APPROVAL",
                    durationMs = System.currentTimeMillis() - startMs,
                    inputSummary = lastOutput.take(160),
                    outputSummary = "Paused at owner approval gate"
                )
                onNodeUpdate(traces.toMap())
                telemetryDao.insertNotification(
                    NotificationEntity(
                        id = UUID.randomUUID().toString(),
                        category = "APPROVAL",
                        title = "Workflow Approval Needed: ${workflow.name}",
                        message = "Node '${node.label}' requires owner confirmation.",
                        relatedTaskId = execId,
                        requiresAction = true
                    )
                )
                val paused = execution.copy(
                    status = "AWAITING_APPROVAL",
                    currentNodeId = node.id,
                    nodeStatesJson = serializeTraces(traces),
                    contextDataJson = vars.toString()
                )
                workflowDao.upsertExecution(paused)
                workflowDao.upsertWorkflow(workflow.copy(lastStatus = "AWAITING_APPROVAL"))
                return@withContext paused
            }

            try {
                if (node.nodeType == WorkflowNodeType.RETRY.name) {
                    pendingRetries = config.optInt("maxRetries", 2).coerceIn(1, 3)
                }

                val stepOut = runWithOptionalRetry(pendingRetries) {
                    runSingleNode(workflow, node, config, lastOutput, vars)
                }
                if (node.nodeType != WorkflowNodeType.RETRY.name) pendingRetries = 0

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
                if (node.nodeType == WorkflowNodeType.CONDITIONAL.name && outEdges.size > 1) {
                    val condMatched = stepOut == "true"
                    val nextEdge = outEdges.firstOrNull {
                        it.conditionLabel.equals(if (condMatched) "true" else "false", ignoreCase = true)
                    } ?: outEdges.first()
                    current = nodes.firstOrNull { it.id == nextEdge.toNodeId }
                } else if (outEdges.size > 1) {
                    // Limited parallel fan-out execution (max 2 concurrent branches)
                    val branchNodes = outEdges.mapNotNull { e -> nodes.firstOrNull { it.id == e.toNodeId } }
                    val parallelOutputs = coroutineScope {
                        branchNodes.chunked(2).flatMap { pair ->
                            pair.map { bNode ->
                                async {
                                    val bStart = System.currentTimeMillis()
                                    val bCfg = runCatching { JSONObject(bNode.configJson) }.getOrElse { JSONObject() }
                                    traces[bNode.id] = NodeExecutionTrace(bNode.id, "ACTIVE", inputSummary = lastOutput.take(120))
                                    onNodeUpdate(traces.toMap())
                                    val bOut = runSingleNode(workflow, bNode, bCfg, lastOutput, vars)
                                    traces[bNode.id] = NodeExecutionTrace(
                                        nodeId = bNode.id,
                                        status = "COMPLETED",
                                        durationMs = System.currentTimeMillis() - bStart,
                                        outputSummary = bOut.take(200)
                                    )
                                    onNodeUpdate(traces.toMap())
                                    bNode to bOut
                                }
                            }.awaitAll()
                        }
                    }
                    lastOutput = parallelOutputs.joinToString("\n\n") { (bn, out) -> "[${bn.label}]: $out" }
                    vars.put("lastOutput", lastOutput)
                    val joinEdge = branchNodes.firstOrNull()?.let { firstBranch ->
                        edges.firstOrNull { it.fromNodeId == firstBranch.id }
                    }
                    current = joinEdge?.let { edge -> nodes.firstOrNull { it.id == edge.toNodeId } }
                } else {
                    val nextEdge = outEdges.firstOrNull()
                    current = nextEdge?.let { edge -> nodes.firstOrNull { it.id == edge.toNodeId } }
                }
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

    private suspend fun runWithOptionalRetry(retries: Int, block: suspend () -> String): String {
        var attempt = 0
        var lastErr: Throwable? = null
        while (attempt <= retries) {
            try {
                return block()
            } catch (t: Throwable) {
                lastErr = t
                attempt++
                if (attempt <= retries) delay(250L * attempt)
            }
        }
        throw lastErr ?: IllegalStateException("Retry node failed")
    }

    private suspend fun runSingleNode(
        workflow: WorkflowEntity,
        node: WorkflowNodeEntity,
        config: JSONObject,
        input: String,
        vars: JSONObject
    ): String {
        val projectRoot = workflow.projectId?.let { pid -> projectsBaseDir?.let { File(it, pid) } }
        return when (node.nodeType) {
            WorkflowNodeType.START.name -> config.optString("initialPayload", input.ifBlank { "Workflow started" })
            WorkflowNodeType.END.name -> input
            WorkflowNodeType.APPROVAL.name -> "Owner approved: $input"
            WorkflowNodeType.RETRY.name -> input
            WorkflowNodeType.DELAY.name -> {
                val ms = config.optLong("delayMs", 300L).coerceIn(50L, 10_000L)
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
            WorkflowNodeType.FILE_INPUT.name -> {
                val rel = config.optString("path")
                if (projectRoot != null && rel.isNotBlank()) {
                    val f = File(projectRoot, rel.trimStart('/'))
                    if (f.canonicalPath.startsWith(projectRoot.canonicalPath) && f.exists()) f.readText().take(8000) else ""
                } else input
            }
            WorkflowNodeType.FILE_OUTPUT.name -> {
                val rel = config.optString("path", "workflow_output.txt")
                if (projectRoot != null && rel.isNotBlank()) {
                    val f = File(projectRoot, rel.trimStart('/'))
                    if (f.canonicalPath.startsWith(projectRoot.canonicalPath)) {
                        f.parentFile?.mkdirs()
                        f.writeText(input)
                        "Wrote ${f.name} (${input.length} chars)"
                    } else input
                } else input
            }
            WorkflowNodeType.SHELL_COMMAND.name, WorkflowNodeType.PYTHON.name -> {
                val cmd = config.optString("command", "ls")
                val engine = terminalEngine
                if (engine != null && projectRoot != null) {
                    val scan = engine.inspectCommandSafety(cmd)
                    if (scan.requiresExplicitApproval) throw IllegalStateException("Blocked destructive command: $cmd")
                    val res = engine.executeLocalCommand(cmd, projectRoot)
                    res.output.ifBlank { "exit=${res.exitCode}" }
                } else {
                    CodeEditorEngine.runStaticDiagnostics(input, "Python").joinToString("\n") { "L${it.line}: ${it.message}" }
                        .ifBlank { "[Shell/Python node] $cmd" }
                }
            }
            WorkflowNodeType.SUBAGENT.name -> {
                val targetAgent = config.optString("agentId", "agent_developer")
                val orch = agentOrchestrator
                if (orch != null) {
                    val res = orch.delegateTask(
                        fromAgentId = "agent_workflow",
                        toAgentId = targetAgent,
                        parentTaskId = null,
                        title = node.label,
                        input = config.optString("prompt", input),
                        projectId = workflow.projectId,
                        awaitCompletion = true
                    )
                    res.output.ifBlank { res.error ?: "Subagent finished: ${res.status}" }
                } else input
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
                val chain = modelRouter.selectModelChain(RoutingRequest(ChatMode.DEVELOPER, 2048), providers, models, settings)
                if (chain.isNotEmpty()) {
                    var lastErr = "No provider succeeded"
                    for (decision in chain) {
                        val prov = decision.provider ?: continue
                        val mod = decision.model ?: continue
                        val sb = StringBuilder()
                        var err: String? = null
                        aiClient.streamCompletion(
                            prov,
                            mod,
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
                        if (sb.isNotEmpty()) return sb.toString()
                        lastErr = err ?: "Empty response"
                    }
                    throw IllegalStateException(lastErr)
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
