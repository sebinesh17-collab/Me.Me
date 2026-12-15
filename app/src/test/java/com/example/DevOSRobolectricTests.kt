package com.example

import android.content.Context
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.modules.aiprovider.ChatPromptMessage
import com.example.modules.aiprovider.ProviderType
import com.example.modules.chat.ChatViewModel
import com.example.modules.chat.ParsedToolCall
import com.example.modules.core.AppContainer
import com.example.modules.core.WorkstationViewModel
import com.example.modules.core.database.AIModelEntity
import com.example.modules.core.database.AIProviderEntity
import com.example.modules.core.database.AgentTaskEntity
import com.example.modules.core.database.ConversationEntity
import com.example.modules.core.database.DevOSDatabase
import com.example.modules.core.database.MemoryEntryEntity
import com.example.modules.core.database.QueuedPromptEntity
import com.example.modules.core.database.TaskCheckpointEntity
import com.example.modules.core.database.UserSettingsEntity
import com.example.modules.core.database.WorkflowEntity
import com.example.modules.core.database.WorkflowNodeEntity
import com.example.modules.navigation.DevOSAppRoot
import com.example.modules.security.PinLockManager
import com.example.modules.workflow.WorkflowEdge
import com.example.modules.workflow.WorkflowNodeType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DevOSRobolectricTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `room database persists tasks, checkpoints, and progressive memory queries`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = DevOSDatabase.buildInMemory(context)
        try {
            val task = AgentTaskEntity(
                id = "t1",
                agentId = "agent_developer",
                title = "Verify checkpoint recovery",
                input = "Inspect module",
                currentStep = 2,
                totalSteps = 3,
                status = "RUNNING"
            )
            db.agentDao().upsertTask(task)
            db.agentDao().insertCheckpoint(
                TaskCheckpointEntity("cp1", "t1", 2, "{\"step\":2}")
            )
            val unfinished = db.agentDao().getUnfinishedTasks()
            assertEquals(1, unfinished.size)
            assertEquals(2, db.agentDao().getLatestCheckpoint("t1")?.stepIndex)
        } finally {
            db.close()
        }
    }

    @Test
    fun `pin lock manager verifies salted PBKDF2 hashes accurately`() {
        val hash = PinLockManager.hashPin("4829")
        assertTrue(PinLockManager.verifyPin("4829", hash))
        assertFalse(PinLockManager.verifyPin("0000", hash))
    }

    @Test
    fun `agent orchestrator supports createAgent, delegateTask, multiple agents, secret redaction, and retryFailedTask`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        container.bootstrapDefaults()
        try {
            val proj = container.projectManager.createProject("OrchestratorProj", "Test project", "Kotlin")
            container.database.memoryAndTelemetryDao().upsertMemory(
                MemoryEntryEntity(
                    id = "mem_secret_test",
                    scope = "PROJECT",
                    scopeId = proj.id,
                    title = "Config Leak Check",
                    content = "Token sk-supersecret1234567890 should never appear raw",
                    keywords = "secret"
                )
            )
            val shared = container.agentOrchestrator.shareApprovedProjectContext(proj.id, "agent_reviewer")
            assertFalse(shared.contains("sk-supersecret1234567890"))
            assertTrue(shared.contains("[REDACTED_KEY]"))

            val custom = container.agentOrchestrator.createAgent(
                name = "QA Specialist",
                role = "QA",
                description = "Verifies outputs",
                instructions = "Inspect files and report",
                priority = 9,
                maxRetries = 2
            )
            assertEquals("QA Specialist", custom.name)

            val delegated = container.agentOrchestrator.delegateTask(
                fromAgentId = "agent_main_manager",
                toAgentId = custom.id,
                parentTaskId = null,
                title = "Delegate Review",
                input = "Inspect workspace structure",
                projectId = proj.id,
                awaitCompletion = true
            )
            assertEquals("COMPLETED", delegated.status)

            val multi = container.agentOrchestrator.executeMultipleAgents(
                assignments = listOf(
                    Triple("agent_researcher", "Research", "Inspect README"),
                    Triple("agent_security", "Security Audit", "Audit workspace")
                ),
                projectId = proj.id,
                allowLimitedParallel = true
            )
            assertEquals(2, multi.size)
            assertTrue(multi.all { it.status == "COMPLETED" })

            val failedTask = AgentTaskEntity(
                id = "task_retry_me",
                agentId = custom.id,
                projectId = proj.id,
                title = "Retryable Failure",
                input = "Diagnose compile error",
                status = "FAILED",
                error = "Missing import in Main.kt",
                retryCount = 0
            )
            container.database.agentDao().upsertTask(failedTask)
            val retried = container.agentOrchestrator.retryFailedTask("task_retry_me")
            assertNotNull(retried)
            assertEquals("COMPLETED", retried!!.status)
            assertTrue(retried.output.contains("Missing import in Main.kt"))
        } finally {
            container.database.close()
        }
    }

    @Test
    fun `cloud workspace manager saves encrypted tokens and executes health, sync, exec, and build over HTTP`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val recordedPaths = mutableListOf<String>()

        val serverJob = launch(Dispatchers.IO) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use { s ->
                    val input = s.getInputStream()
                    val headerBytes = ByteArrayOutputStream()
                    var prev4 = 0
                    while (true) {
                        val b = input.read()
                        if (b == -1) break
                        headerBytes.write(b)
                        prev4 = (prev4 shl 8) or (b and 0xFF)
                        if (prev4 == 0x0D0A0D0A) break
                    }
                    val headers = headerBytes.toString(Charsets.UTF_8.name())
                    val firstLine = headers.lines().firstOrNull().orEmpty()
                    val path = firstLine.split(" ").getOrNull(1).orEmpty()
                    synchronized(recordedPaths) { recordedPaths.add(path) }

                    val contentLength = headers.lines()
                        .firstOrNull { it.lowercase().startsWith("content-length:") }
                        ?.substringAfter(":")?.trim()?.toIntOrNull() ?: 0
                    if (contentLength > 0) {
                        val reqBody = ByteArray(contentLength)
                        var offset = 0
                        while (offset < contentLength) {
                            val r = input.read(reqBody, offset, contentLength - offset)
                            if (r <= 0) break
                            offset += r
                        }
                    }

                    val body = when {
                        path == "/api/health" -> """{"status":"ok"}"""
                        path.endsWith("/files/sync") -> """{"exitCode":0,"output":"Synced project files cleanly"}"""
                        path.endsWith("/exec") -> """{"exitCode":0,"output":"exec ok"}"""
                        path.endsWith("/build") -> """{"exitCode":0,"output":"BUILD SUCCESSFUL","artifactUrl":"https://runner.local/app-debug.apk"}"""
                        else -> """{"exitCode":0,"output":"ok"}"""
                    }
                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                    s.getOutputStream().write(resp.toByteArray())
                    s.getOutputStream().flush()
                }
            }
        }

        try {
            val ws = container.cloudWorkspaceManager.saveWorkspaceProfile(
                existingId = null,
                name = "Test Runner",
                serverUrl = "http://127.0.0.1:${server.localPort}",
                rawAuthToken = "cloud_secret_token_9999",
                workspaceId = "ws_demo",
                containerImage = "android-sdk:36"
            )
            assertFalse(ws.encryptedAuthToken == "cloud_secret_token_9999")
            assertTrue(ws.tokenPreview.isNotBlank())

            val health = container.cloudWorkspaceManager.testConnection(ws)
            assertTrue(health.success)

            val proj = container.projectManager.createProject("CloudProj", "Remote test", "Kotlin")
            val sync = container.cloudWorkspaceManager.syncProjectFiles(ws, proj)
            assertTrue(sync.success)

            val exec = container.cloudWorkspaceManager.executeRemoteCommand(ws, proj.id, "ls -la")
            assertTrue(exec.success)
            assertEquals("exec ok", exec.output)

            val build = container.cloudWorkspaceManager.triggerRemoteBuild(ws, proj.id)
            assertTrue(build.success)
            assertEquals("https://runner.local/app-debug.apk", build.artifactUrl)
            assertTrue(recordedPaths.any { it.contains("/files/sync") })
            assertTrue(recordedPaths.any { it.contains("/build") })
        } finally {
            server.close()
            serverJob.cancel()
            container.database.close()
        }
    }

    @Test
    fun `workflow engine validates, branches, handles approval gate, duplicates, and imports JSON`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        try {
            val wf = WorkflowEntity("wf_test", "Approval Pipeline", "Unit test graph")
            val nodes = listOf(
                WorkflowNodeEntity("n1", "wf_test", WorkflowNodeType.START.name, "Start", "{\"initialPayload\":\"hello\"}", 0f, 0f),
                WorkflowNodeEntity("n2", "wf_test", WorkflowNodeType.CONDITIONAL.name, "Check", "{\"contains\":\"hello\"}", 100f, 0f),
                WorkflowNodeEntity("n3", "wf_test", WorkflowNodeType.APPROVAL.name, "Owner Gate", "{}", 200f, 0f),
                WorkflowNodeEntity("n4", "wf_test", WorkflowNodeType.END.name, "End", "{}", 300f, 0f)
            )
            val edges = listOf(
                WorkflowEdge("e1", "n1", "n2"),
                WorkflowEdge("e2", "n2", "n3", "true"),
                WorkflowEdge("e3", "n3", "n4")
            )
            container.workflowEngine.saveWorkflowWithNodes(wf, nodes, edges)
            val validation = container.workflowEngine.validateWorkflow(nodes, edges)
            assertTrue(validation.isValid)

            val paused = container.workflowEngine.executeWorkflow(wf, approvalGranted = false)
            assertEquals("AWAITING_APPROVAL", paused.status)
            assertEquals("n3", paused.currentNodeId)

            val resumed = container.workflowEngine.executeWorkflow(
                wf,
                approvalGranted = true,
                startFromNodeId = paused.currentNodeId
            )
            assertEquals("COMPLETED", resumed.status)

            val dup = container.workflowEngine.duplicateWorkflow(wf)
            assertTrue(dup.name.contains("Copy"))
            val exported = container.workflowEngine.exportWorkflowJson(wf, nodes)
            val imported = container.workflowEngine.importWorkflowJson(exported)
            assertEquals("Approval Pipeline", imported.name)
        } finally {
            container.database.close()
        }
    }

    @Test
    fun `project workspace manager creates folders, snapshots backups on delete, and auto-indexes project memory`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        try {
            val proj = container.projectManager.createProject("MemoryIndexedApp", "Auto index test", "Kotlin")
            container.projectManager.createFolder(proj, "src/feature")
            container.projectManager.writeFile(
                proj,
                "build.gradle.kts",
                "dependencies { implementation(\"androidx.compose.ui:ui\") implementation(\"androidx.room:room-runtime\") }"
            )
            container.projectManager.writeFile(proj, "src/feature/Sample.kt", "fun broken() { val x = 1")
            val profile = container.projectManager.analyzeAndIndexProjectMemory(proj)
            assertTrue(profile.frameworksJson.contains("Jetpack Compose"))
            assertTrue(profile.frameworksJson.contains("Room Database"))
            assertTrue(profile.lastBuildStatus.startsWith("FAIL"))

            assertTrue(container.projectManager.deleteFileSafely(proj, "src/feature/Sample.kt"))
            val fixedProfile = container.projectManager.analyzeAndIndexProjectMemory(proj)
            assertFalse(fixedProfile.lastBuildStatus.startsWith("FAIL"))
        } finally {
            container.database.close()
        }
    }

    @Test
    fun `chat tool executor creates project, writes and patches code, creates agent task workflow, commits git, and packages build bundle`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        try {
            val exec = container.chatToolExecutor

            val pRes = exec.execute(ParsedToolCall("create_project", Json.parseToJsonElement("""{"name":"ChatBuiltApp","description":"Demo","primaryLanguage":"Kotlin"}""").jsonObject))
            assertTrue(pRes.success)
            val projId = pRes.projectId!!

            val wRes = exec.execute(ParsedToolCall("write_file", Json.parseToJsonElement("""{"path":"src/Main.kt","content":"fun main() {\n    println(\"v1\")\n}\n"}""").jsonObject))
            assertTrue(wRes.success)

            val patchRes = exec.execute(ParsedToolCall("patch_file", Json.parseToJsonElement("""{"path":"src/Main.kt","target":"println(\"v1\")","replacement":"println(\"v2\")"}""").jsonObject))
            assertTrue(patchRes.success)

            val aRes = exec.execute(ParsedToolCall("create_agent", Json.parseToJsonElement("""{"name":"APK Builder","role":"Builder","description":"Builds apps"}""").jsonObject))
            assertTrue(aRes.success)
            assertNotNull(aRes.agentId)

            val tRes = exec.execute(ParsedToolCall("create_task", Json.parseToJsonElement("""{"agentIdOrName":"APK Builder","title":"Build App","instructions":"Verify & package","steps":["Write code","Verify"]}""").jsonObject))
            assertTrue(tRes.success)

            val wfRes = exec.execute(ParsedToolCall("create_workflow", Json.parseToJsonElement("""{"name":"Build Pipeline","description":"Verify app","steps":[{"type":"MEMORY","label":"Save Build Note","prompt":"Done"}]}""").jsonObject))
            assertTrue(wfRes.success)

            val runWfRes = exec.execute(ParsedToolCall("run_workflow", Json.parseToJsonElement("""{"name":"Build Pipeline","initialInput":"ok"}""").jsonObject))
            assertTrue(runWfRes.success)

            val gitRes = exec.execute(ParsedToolCall("git_commit", Json.parseToJsonElement("""{"message":"Implement v2"}""").jsonObject))
            assertTrue(gitRes.success)

            val buildRes = exec.execute(ParsedToolCall("build_and_verify_app", JsonObject(emptyMap())))
            assertTrue(buildRes.success)
            assertTrue(buildRes.output.contains("0 error(s)"))
            val proj = container.database.projectDao().getProject(projId)!!
            assertTrue(File(proj.rootPath, buildRes.bundlePath!!).exists())
        } finally {
            container.database.close()
        }
    }

    @Test
    fun `autonomous chat agent loop executes multi-step AI requests until final report`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val turnCounter = AtomicInteger(0)

        val serverJob = launch(Dispatchers.IO) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                val turn = turnCounter.incrementAndGet()
                socket.use { s ->
                    val input = s.getInputStream()
                    val headerBytes = ByteArrayOutputStream()
                    var prev4 = 0
                    while (true) {
                        val b = input.read()
                        if (b == -1) break
                        headerBytes.write(b)
                        prev4 = (prev4 shl 8) or (b and 0xFF)
                        if (prev4 == 0x0D0A0D0A) break
                    }
                    val headers = headerBytes.toString(Charsets.UTF_8.name())
                    val contentLength = headers.lines()
                        .firstOrNull { it.lowercase().startsWith("content-length:") }
                        ?.substringAfter(":")?.trim()?.toIntOrNull() ?: 0
                    if (contentLength > 0) {
                        val reqBody = ByteArray(contentLength)
                        var offset = 0
                        while (offset < contentLength) {
                            val r = input.read(reqBody, offset, contentLength - offset)
                            if (r <= 0) break
                            offset += r
                        }
                    }

                    val assistantContent = when (turn) {
                        1 -> "Step 1: Creating project and writing Main.kt.\n```tool_call\n{\"tool\":\"create_project\",\"args\":{\"name\":\"LoopApp\",\"primaryLanguage\":\"Kotlin\"}}\n```\n```tool_call\n{\"tool\":\"write_file\",\"args\":{\"path\":\"Main.kt\",\"content\":\"fun main() { println(1) }\"}}\n```"
                        2 -> "Step 2: Creating agent, workflow, and verifying build.\n```tool_call\n{\"tool\":\"create_agent\",\"args\":{\"name\":\"LoopReviewer\",\"role\":\"Reviewer\"}}\n```\n```tool_call\n{\"tool\":\"build_and_verify_app\",\"args\":{}}\n```"
                        else -> "All multi-step coding, agent setup, and build verification finished cleanly."
                    }

                    val escaped = assistantContent.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
                    val body = """{"choices":[{"message":{"content":"$escaped"}}],"usage":{"prompt_tokens":50,"completion_tokens":30}}"""
                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                    s.getOutputStream().write(resp.toByteArray())
                    s.getOutputStream().flush()
                }
            }
        }

        try {
            val prov = AIProviderEntity(
                id = "prov_local_test",
                name = "Local Mock",
                providerType = ProviderType.CUSTOM.name,
                baseUrl = "http://127.0.0.1:${server.localPort}/v1",
                encryptedApiKey = "",
                apiKeyPreview = "none",
                isEnabled = true,
                supportsStreaming = false
            )
            val model = AIModelEntity(
                id = "m_local_test",
                providerId = prov.id,
                modelIdentifier = "test-coder",
                displayName = "Test Coder",
                supportsStreaming = false
            )
            container.database.aiProviderDao().upsert(prov)
            container.database.aiProviderDao().upsertModels(listOf(model))

            val conv = ConversationEntity(id = "conv_loop_test", title = "Multi-Step Test", mode = "AGENT")
            container.database.chatDao().upsertConversation(conv)

            container.autonomousChatAgentLoop.runLoop(
                conversation = conv,
                provider = prov,
                model = model,
                initialPromptMessages = listOf(ChatPromptMessage("user", "Create LoopApp, agent, and verify build")),
                activeProjectName = null,
                maxIterations = 5,
                onProgress = {},
                onStreamingDelta = {}
            )

            val msgs = container.database.chatDao().getMessagesOnce(conv.id)
            assertEquals("Messages=${msgs.map { it.role + ":" + it.content.take(120) }}", 3, turnCounter.get())
            assertTrue(msgs.count { it.role == "TOOL" } == 2)
            assertTrue(msgs.last().role == "ASSISTANT")
            assertTrue(msgs.last().content.contains("finished cleanly"))
            assertTrue(container.database.agentDao().getAgentsOnce().any { it.name == "LoopReviewer" })
        } finally {
            server.close()
            serverJob.cancel()
            container.database.close()
        }
    }

    @Test
    fun `compose navigation traverses all 5 primary destinations, cloud workspace tab, and real-time monitor`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        container.bootstrapDefaults()
        val chatVm = ChatViewModel(container)
        val wsVm = WorkstationViewModel(container)

        composeRule.setContent {
            DevOSAppRoot(
                chatViewModel = chatVm,
                workstationViewModel = wsVm,
                widthSizeClass = WindowWidthSizeClass.Compact
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_message_input").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_agent_mode_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_endless_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_upload_research_button").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_queue_button").assertIsDisplayed()

        // Toggle endless -> finite mode and verify step count chip appears, then toggle back
        composeRule.onNodeWithTag("chat_endless_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_agent_steps_button").assertIsDisplayed()

        // Open searchable API model picker dialog
        composeRule.onNodeWithTag("chat_model_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_model_picker_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_sync_models_button").assertIsDisplayed()
        composeRule.onNodeWithText("Close").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("nav_agents").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Autonomous Agents").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_projects").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Project Workspaces").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_workflows").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("workflow_create_button").assertIsDisplayed()
        composeRule.onNodeWithTag("workflow_import_button").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_devtools").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Developer Tools").assertIsDisplayed()
        composeRule.onNodeWithTag("devtools_tab_cloud").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("devtools_cloud_add_button").assertIsDisplayed()

        composeRule.onNodeWithTag("topbar_control_center_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Real-Time Monitor & Control").assertIsDisplayed()
        composeRule.onNodeWithTag("control_run_worker").assertIsDisplayed()

        container.database.close()
    }

    @Test
    fun `ai provider client fetches and parses live models from OpenAI and Gemini APIs`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val serverJob = launch(Dispatchers.IO) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use { s ->
                    val input = s.getInputStream()
                    val headerBytes = ByteArrayOutputStream()
                    var prev4 = 0
                    while (true) {
                        val b = input.read()
                        if (b == -1) break
                        headerBytes.write(b)
                        prev4 = (prev4 shl 8) or (b and 0xFF)
                        if (prev4 == 0x0D0A0D0A) break
                    }
                    val firstLine = headerBytes.toString(Charsets.UTF_8.name()).lines().firstOrNull().orEmpty()
                    val path = firstLine.split(" ").getOrNull(1).orEmpty()
                    val body = if (path.contains("v1beta")) {
                        """{"models":[{"name":"models/gemini-2.5-pro","displayName":"Gemini 2.5 Pro","inputTokenLimit":1048576,"outputTokenLimit":8192,"supportedGenerationMethods":["generateContent"]},{"name":"models/embedding-001","supportedGenerationMethods":["embedContent"]}]}"""
                    } else {
                        """{"data":[{"id":"gpt-4.1-mini"},{"id":"o4-mini"},{"id":"text-embedding-3-large"},{"id":"whisper-1"}]}"""
                    }
                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                    s.getOutputStream().write(resp.toByteArray())
                    s.getOutputStream().flush()
                }
            }
        }

        try {
            val encryptedKey = container.cryptoManager.encrypt("test-key-123")
            val openaiProv = AIProviderEntity(
                id = "p_oai",
                name = "OpenAI Local",
                providerType = ProviderType.OPENAI.name,
                baseUrl = "http://127.0.0.1:${server.localPort}/v1",
                encryptedApiKey = encryptedKey,
                apiKeyPreview = "test"
            )
            val oaiRes = container.aiProviderClient.fetchAvailableModels(openaiProv)
            assertTrue("OpenAI model fetch failed: ${oaiRes.exceptionOrNull()?.message}", oaiRes.isSuccess)
            val oaiList = oaiRes.getOrThrow()
            assertEquals(2, oaiList.size)
            assertTrue(oaiList.any { it.modelIdentifier == "gpt-4.1-mini" && it.tier == "FAST" })
            assertTrue(oaiList.any { it.modelIdentifier == "o4-mini" && it.tier == "REASONING" })

            val geminiProv = AIProviderEntity(
                id = "p_gem",
                name = "Gemini Local",
                providerType = ProviderType.GEMINI.name,
                baseUrl = "http://127.0.0.1:${server.localPort}/v1beta",
                encryptedApiKey = encryptedKey,
                apiKeyPreview = "test"
            )
            val gemRes = container.aiProviderClient.fetchAvailableModels(geminiProv)
            assertTrue("Gemini model fetch failed: ${gemRes.exceptionOrNull()?.message}", gemRes.isSuccess)
            val gemList = gemRes.getOrThrow()
            assertEquals(1, gemList.size)
            assertEquals("gemini-2.5-pro", gemList.first().modelIdentifier)
            assertEquals("REASONING", gemList.first().tier)
        } finally {
            server.close()
            serverJob.cancel()
            container.database.close()
        }
    }

    @Test
    fun `chat tool executor supports batch_write_files and read_files_batch across workspace`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        try {
            val exec = container.chatToolExecutor
            val pRes = exec.execute(ParsedToolCall("create_project", Json.parseToJsonElement("""{"name":"BatchApp","primaryLanguage":"Kotlin"}""").jsonObject))
            assertTrue(pRes.success)

            val batchWrite = exec.execute(
                ParsedToolCall(
                    "batch_write_files",
                    Json.parseToJsonElement("""{"files":[{"path":"src/A.kt","content":"fun a() = 1"},{"path":"src/B.kt","content":"fun b() = 2"}]}""").jsonObject
                )
            )
            assertTrue(batchWrite.success)
            assertTrue(batchWrite.output.contains("Batch wrote 2 file(s)"))

            val batchRead = exec.execute(
                ParsedToolCall(
                    "read_files_batch",
                    Json.parseToJsonElement("""{"paths":["src/A.kt","src/B.kt"]}""").jsonObject
                )
            )
            assertTrue(batchRead.success)
            assertTrue(batchRead.output.contains("fun a() = 1"))
            assertTrue(batchRead.output.contains("fun b() = 2"))
        } finally {
            container.database.close()
        }
    }

    @Test
    fun `queued prompts and 1 percent battery persistence override work together`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        try {
            container.database.settingsDao().upsert(
                UserSettingsEntity(allowLowBatteryExecution = true, endlessModeDefault = true, batteryLowThresholdPct = 20)
            )
            val telemetry = container.resourcePolicyEngine.refreshTelemetry()
            assertTrue(telemetry.lowBatteryOverrideEnabled)
            assertTrue(telemetry.policyMessage.contains("1% Persistence Override") || telemetry.concurrencyCap > 0)

            val qp = QueuedPromptEntity(
                id = "qp_test_1",
                conversationId = "conv_1",
                projectId = null,
                title = "24/7 Test Task",
                promptText = "Build complete project",
                researchFilePathsJson = "[\"research/spec.md\"]",
                endlessMode = true,
                status = "QUEUED"
            )
            container.database.chatDao().upsertQueuedPrompt(qp)
            val pending = container.database.chatDao().getPendingQueuedPromptsOnce()
            assertEquals(1, pending.size)
            assertEquals("24/7 Test Task", pending.first().title)
        } finally {
            container.database.close()
        }
    }

    @Test
    fun `endless autonomous loop performs context compaction across waves`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val turnCounter = AtomicInteger(0)

        val serverJob = launch(Dispatchers.IO) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                val turn = turnCounter.incrementAndGet()
                socket.use { s ->
                    val input = s.getInputStream()
                    val headerBytes = ByteArrayOutputStream()
                    var prev4 = 0
                    while (true) {
                        val b = input.read()
                        if (b == -1) break
                        headerBytes.write(b)
                        prev4 = (prev4 shl 8) or (b and 0xFF)
                        if (prev4 == 0x0D0A0D0A) break
                    }
                    val headers = headerBytes.toString(Charsets.UTF_8.name())
                    val contentLength = headers.lines()
                        .firstOrNull { it.lowercase().startsWith("content-length:") }
                        ?.substringAfter(":")?.trim()?.toIntOrNull() ?: 0
                    if (contentLength > 0) {
                        val reqBody = ByteArray(contentLength)
                        var offset = 0
                        while (offset < contentLength) {
                            val r = input.read(reqBody, offset, contentLength - offset)
                            if (r <= 0) break
                            offset += r
                        }
                    }

                    val assistantContent = if (turn <= 7) {
                        "Writing step $turn file.\n```tool_call\n{\"tool\":\"write_file\",\"args\":{\"path\":\"src/File$turn.kt\",\"content\":\"fun f$turn() = $turn\"}}\n```"
                    } else {
                        "Endless multi-wave build finished cleanly after $turn steps."
                    }

                    val escaped = assistantContent.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
                    val body = """{"choices":[{"message":{"content":"$escaped"}}],"usage":{"prompt_tokens":30,"completion_tokens":20}}"""
                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                    s.getOutputStream().write(resp.toByteArray())
                    s.getOutputStream().flush()
                }
            }
        }

        try {
            val prov = AIProviderEntity("p_endless", "Local", ProviderType.CUSTOM.name, "http://127.0.0.1:${server.localPort}/v1", "", "none", supportsStreaming = false)
            val model = AIModelEntity("m_endless", prov.id, "endless-coder", "Endless Coder", supportsStreaming = false)
            container.database.aiProviderDao().upsert(prov)
            container.database.aiProviderDao().upsertModels(listOf(model))
            val conv = ConversationEntity(id = "conv_endless", title = "Endless Wave Test", mode = "AGENT")
            container.database.chatDao().upsertConversation(conv)

            var maxWaveSeen = 1
            container.autonomousChatAgentLoop.runLoop(
                conversation = conv,
                provider = prov,
                model = model,
                initialPromptMessages = listOf(ChatPromptMessage("user", "Build 7 files in endless mode")),
                activeProjectName = null,
                endlessMode = true,
                onProgress = { prog -> if (prog.waveNumber > maxWaveSeen) maxWaveSeen = prog.waveNumber },
                onStreamingDelta = {}
            )

            assertEquals(8, turnCounter.get())
            assertTrue("Expected Wave 2 compaction after 6+ steps, got $maxWaveSeen", maxWaveSeen >= 2)
        } finally {
            server.close()
            serverJob.cancel()
            container.database.close()
        }
    }
}
