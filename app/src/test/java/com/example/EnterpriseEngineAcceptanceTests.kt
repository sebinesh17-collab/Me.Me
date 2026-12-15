package com.example

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.modules.aiprovider.ChatPromptMessage
import com.example.modules.aiprovider.ProviderType
import com.example.modules.core.AppContainer
import com.example.modules.core.database.AIModelEntity
import com.example.modules.core.database.AIProviderEntity
import com.example.modules.core.database.ConversationEntity
import com.example.modules.core.database.ExecutionCycleLogEntity
import com.example.modules.core.database.ExecutionSessionEntity
import com.example.modules.core.database.ExecutionTaskEntity
import com.example.modules.designsystem.LiveAIStudioConsoleCard
import com.example.ui.theme.DevOSTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EnterpriseEngineAcceptanceTests {

    @get:Rule
    val composeRule = createComposeRule()

    private fun startMockHttpServer(
        handler: (reqIndex: Int, path: String, body: String) -> Pair<Int, String>
    ): Triple<ServerSocket, kotlinx.coroutines.Job, CopyOnWriteArrayList<String>> {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val counter = AtomicInteger(0)
        val capturedBodies = CopyOnWriteArrayList<String>()
        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.IO)
        val job = scope.launch {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                val idx = counter.incrementAndGet()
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
                    val path = headers.lines().firstOrNull().orEmpty().split(" ").getOrNull(1).orEmpty()
                    val contentLength = headers.lines()
                        .firstOrNull { it.lowercase().startsWith("content-length:") }
                        ?.substringAfter(":")?.trim()?.toIntOrNull() ?: 0
                    val reqBodyStr = if (contentLength > 0) {
                        val buf = ByteArray(contentLength)
                        var off = 0
                        while (off < contentLength) {
                            val r = input.read(buf, off, contentLength - offsetZero(off))
                            if (r <= 0) break
                            off += r
                        }
                        String(buf, 0, off, Charsets.UTF_8)
                    } else ""
                    capturedBodies.add(reqBodyStr)

                    val (code, respBody) = handler(idx, path, reqBodyStr)
                    val statusText = if (code == 200) "200 OK" else "$code Error"
                    val resp = "HTTP/1.1 $statusText\r\nContent-Type: application/json\r\nContent-Length: ${respBody.toByteArray().size}\r\nConnection: close\r\n\r\n$respBody"
                    s.getOutputStream().write(resp.toByteArray())
                    s.getOutputStream().flush()
                }
            }
        }
        return Triple(server, job, capturedBodies)
    }

    private fun offsetZero(off: Int): Int = off

    private fun openAiMsgJson(content: String): String {
        val esc = content.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
        return """{"choices":[{"message":{"content":"$esc"},"finish_reason":"stop"}],"usage":{"prompt_tokens":20,"completion_tokens":15}}"""
    }

    @Test
    fun `test 1 and 2 - large project decomposes tasks and builds dynamic cycle prompts with previous tool results`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        val (server, job, bodies) = startMockHttpServer { idx, _, _ ->
            if (idx == 1) {
                // LLM Decomposition plan (2 tasks)
                val planJson = """
                    {"architectureSummary":"Two-tier Kotlin service & test suite","tasks":[
                      {"title":"Write Core Service","description":"Implement Core.kt","category":"BACKEND","assignedAgentId":"agent_backend","dependsOnIndices":[]},
                      {"title":"Write Verification Test","description":"Verify Core.kt with diagnostics","category":"TESTING","assignedAgentId":"agent_tester","dependsOnIndices":[0]}
                    ]}
                """.trimIndent()
                200 to openAiMsgJson(planJson)
            } else if (idx == 2) {
                // Cycle 1: execute write_file
                200 to openAiMsgJson("Writing Core.kt\n```tool_call\n{\"tool\":\"write_file\",\"args\":{\"path\":\"src/Core.kt\",\"content\":\"fun coreValue() = 42\"}}\n```")
            } else {
                // Cycle 2: execute run_diagnostics
                200 to openAiMsgJson("Running diagnostics\n```tool_call\n{\"tool\":\"run_diagnostics\",\"args\":{}}\n```")
            }
        }

        try {
            val prov = AIProviderEntity("p_t12", "OpenAI", ProviderType.CUSTOM.name, "http://127.0.0.1:${server.localPort}/v1", "", "k", supportsStreaming = false)
            val model = AIModelEntity("m_t12", prov.id, "gpt-coder", "GPT Coder", supportsStreaming = false)
            container.database.aiProviderDao().upsert(prov)
            container.database.aiProviderDao().upsertModels(listOf(model))
            val proj = container.projectManager.createProject("EnterpriseApp", "Full app", "Kotlin")
            container.activeProjectId.value = proj.id
            val conv = ConversationEntity(id = "conv_t12", title = "Enterprise Build", mode = "AGENT", projectId = proj.id)
            container.database.chatDao().upsertConversation(conv)

            val resultSession = container.autonomousExecutionEngine.startNewExecution(
                conversation = conv,
                userRequest = "Build a modular backend database API Android platform with tests",
                provider = prov,
                model = model,
                projectId = proj.id,
                initialPromptMessages = listOf(ChatPromptMessage("user", "Build a modular backend database API Android platform with tests")),
                endlessMode = true
            )

            assertEquals("COMPLETED", resultSession.status)
            assertTrue(resultSession.verificationPassed)
            assertTrue(bodies.size >= 3)
            // Verify Cycle 2 prompt contains dynamic continuation fields + Cycle 1 tool output
            val cycle2Request = bodies[2].replace("\\/", "/")
            assertTrue(cycle2Request.contains("PREVIOUS OPERATION SUMMARY"))
            assertTrue(cycle2Request.contains("TOOL RESULTS"))
            assertTrue(cycle2Request.contains("src/Core.kt"))
            assertTrue(cycle2Request.contains("REMAINING TASKS"))
            assertTrue(cycle2Request.contains("NEXT RECOMMENDED ACTION"))
        } finally {
            server.close()
            job.cancel()
            container.database.close()
        }
    }

    @Test
    fun `test 3 - error recovery engine retries 429 rate limit and switches fallback provider`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        val (server, job, _) = startMockHttpServer { idx, _, _ ->
            when (idx) {
                1 -> 429 to """{"error":{"message":"Rate limit exceeded (429)"}}"""
                2 -> 200 to openAiMsgJson("""{"architectureSummary":"Recovery test","tasks":[{"title":"Write Safe File","description":"Write Ok.kt","category":"DEVELOPMENT","assignedAgentId":"agent_senior_dev"}]}""")
                3 -> 429 to """{"error":{"message":"429 temporary busy"}}"""
                else -> 200 to openAiMsgJson("Recovered!\n```tool_call\n{\"tool\":\"write_file\",\"args\":{\"path\":\"src/Ok.kt\",\"content\":\"fun ok() = true\"}}\n```")
            }
        }

        try {
            val prov1 = AIProviderEntity("p_fail", "Primary", ProviderType.CUSTOM.name, "http://127.0.0.1:${server.localPort}/v1", "", "k1", supportsStreaming = false)
            val prov2 = AIProviderEntity("p_fb", "Fallback", ProviderType.CUSTOM.name, "http://127.0.0.1:${server.localPort}/v1", "", "k2", supportsStreaming = false)
            val m1 = AIModelEntity("m_fail", prov1.id, "primary-m", "Primary M", supportsStreaming = false, tier = "CODING")
            val m2 = AIModelEntity("m_fb", prov2.id, "fallback-m", "Fallback M", supportsStreaming = false, tier = "CODING")
            container.database.aiProviderDao().upsert(prov1)
            container.database.aiProviderDao().upsert(prov2)
            container.database.aiProviderDao().upsertModels(listOf(m1, m2))
            val proj = container.projectManager.createProject("RecoveryApp", "Retry test", "Kotlin")
            container.activeProjectId.value = proj.id
            val conv = ConversationEntity(id = "conv_t3", title = "Recovery", mode = "AGENT", projectId = proj.id)
            container.database.chatDao().upsertConversation(conv)

            val session = container.autonomousExecutionEngine.startNewExecution(
                conversation = conv,
                userRequest = "Create Ok.kt",
                provider = prov1,
                model = m1,
                projectId = proj.id,
                initialPromptMessages = listOf(ChatPromptMessage("user", "Create Ok.kt")),
                endlessMode = true
            )
            assertEquals("COMPLETED", session.status)
            assertTrue(File(proj.rootPath, "src/Ok.kt").exists())
        } finally {
            server.close()
            job.cancel()
            container.database.close()
        }
    }

    @Test
    fun `test 4 - interrupted session state restores from Room and resumes remaining tasks`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        val (server, job, _) = startMockHttpServer { _, _, _ ->
            200 to openAiMsgJson("Resumed task\n```tool_call\n{\"tool\":\"write_file\",\"args\":{\"path\":\"src/Resumed.kt\",\"content\":\"fun resumed() = 1\"}}\n```")
        }

        try {
            val prov = AIProviderEntity("p_t4", "OpenAI", ProviderType.CUSTOM.name, "http://127.0.0.1:${server.localPort}/v1", "", "k", supportsStreaming = false)
            val model = AIModelEntity("m_t4", prov.id, "gpt", "GPT", supportsStreaming = false)
            container.database.aiProviderDao().upsert(prov)
            container.database.aiProviderDao().upsertModels(listOf(model))
            val proj = container.projectManager.createProject("ResumeProj", "Resume", "Kotlin")
            container.activeProjectId.value = proj.id
            val conv = ConversationEntity(id = "conv_t4", title = "Resume", mode = "AGENT", projectId = proj.id, selectedProviderId = prov.id, selectedModelId = model.id)
            container.database.chatDao().upsertConversation(conv)

            val sid = "exec_interrupted_1"
            container.database.executionDao().upsertSession(
                ExecutionSessionEntity(
                    id = sid,
                    conversationId = conv.id,
                    projectId = proj.id,
                    rootRequest = "Finish resumed project",
                    status = "PAUSED",
                    currentCycle = 2
                )
            )
            container.database.executionDao().upsertTasks(
                listOf(
                    ExecutionTaskEntity("rt_1", sid, sequenceOrder = 0, title = "Done Task 1", description = "done", status = "COMPLETED"),
                    ExecutionTaskEntity("rt_2", sid, sequenceOrder = 1, title = "Done Task 2", description = "done", status = "COMPLETED"),
                    ExecutionTaskEntity("rt_3", sid, sequenceOrder = 2, title = "Interrupted Running Task", description = "write Resumed.kt", status = "RUNNING"),
                    ExecutionTaskEntity("rt_4", sid, sequenceOrder = 3, title = "Remaining Pending Task", description = "verify Resumed.kt", status = "PENDING")
                )
            )

            val resumedSession = container.autonomousExecutionEngine.resumeInterruptedSession(sid)
            assertNotNull(resumedSession)
            assertEquals("COMPLETED", resumedSession!!.status)
            val finalTasks = container.executionStateManager.taskQueue.getTasks(sid)
            assertTrue(finalTasks.all { it.status == "COMPLETED" })
            assertTrue(File(proj.rootPath, "src/Resumed.kt").exists())
        } finally {
            server.close()
            job.cancel()
            container.database.close()
        }
    }

    @Test
    fun `test 5 - workspace static error triggers debugging agent fix and re-verification`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        val (server, job, _) = startMockHttpServer { idx, _, _ ->
            when (idx) {
                1 -> 200 to openAiMsgJson("""{"architectureSummary":"Single module","tasks":[{"title":"Write Module","description":"Write Broken.kt","category":"DEVELOPMENT","assignedAgentId":"agent_senior_dev"}]}""")
                2 -> 200 to openAiMsgJson("Writing initial file\n```tool_call\n{\"tool\":\"write_file\",\"args\":{\"path\":\"src/Broken.kt\",\"content\":\"fun broken() { val x = 1\"}}\n```")
                3 -> 200 to openAiMsgJson("Running QA diagnostics\n```tool_call\n{\"tool\":\"run_diagnostics\",\"args\":{}}\n```")
                4 -> 200 to openAiMsgJson("Debugging Agent fixing unbalanced brace\n```tool_call\n{\"tool\":\"write_file\",\"args\":{\"path\":\"src/Broken.kt\",\"content\":\"fun broken() { val x = 1 }\"}}\n```")
                else -> 200 to openAiMsgJson("Re-running QA diagnostics after fix\n```tool_call\n{\"tool\":\"run_diagnostics\",\"args\":{}}\n```")
            }
        }

        try {
            val prov = AIProviderEntity("p_t5", "OpenAI", ProviderType.CUSTOM.name, "http://127.0.0.1:${server.localPort}/v1", "", "k", supportsStreaming = false)
            val model = AIModelEntity("m_t5", prov.id, "gpt", "GPT", supportsStreaming = false)
            container.database.aiProviderDao().upsert(prov)
            container.database.aiProviderDao().upsertModels(listOf(model))
            val proj = container.projectManager.createProject("BugFixProj", "Static fix", "Kotlin")
            container.activeProjectId.value = proj.id
            val conv = ConversationEntity(id = "conv_t5", title = "BugFix", mode = "AGENT", projectId = proj.id)
            container.database.chatDao().upsertConversation(conv)

            val session = container.autonomousExecutionEngine.startNewExecution(
                conversation = conv,
                userRequest = "Write Broken.kt cleanly",
                provider = prov,
                model = model,
                projectId = proj.id,
                initialPromptMessages = listOf(ChatPromptMessage("user", "Write Broken.kt cleanly")),
                endlessMode = true
            )

            assertEquals("COMPLETED", session.status)
            assertTrue(session.verificationPassed)
            val tasks = container.executionStateManager.taskQueue.getTasks(session.id)
            assertTrue("Expected Debugging Agent fix task to be spawned", tasks.any { it.assignedAgentId == "agent_debugger" && it.status == "COMPLETED" })
            val fixedText = File(proj.rootPath, "src/Broken.kt").readText()
            assertTrue(fixedText.contains("}"))
        } finally {
            server.close()
            job.cancel()
            container.database.close()
        }
    }

    @Test
    fun `test 6 - 100 unfinished tasks queue executes through all 100 tasks without stopping early`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        val (server, job, _) = startMockHttpServer { idx, _, _ ->
            200 to openAiMsgJson("Processed batch item $idx cleanly.")
        }

        try {
            val prov = AIProviderEntity("p_100", "OpenAI", ProviderType.CUSTOM.name, "http://127.0.0.1:${server.localPort}/v1", "", "k", supportsStreaming = false)
            val model = AIModelEntity("m_100", prov.id, "gpt", "GPT", supportsStreaming = false)
            container.database.aiProviderDao().upsert(prov)
            container.database.aiProviderDao().upsertModels(listOf(model))
            val conv = ConversationEntity(id = "conv_100", title = "100 Tasks", mode = "AGENT", selectedProviderId = prov.id, selectedModelId = model.id)
            container.database.chatDao().upsertConversation(conv)

            val sid = "exec_100_tasks"
            container.database.executionDao().upsertSession(
                ExecutionSessionEntity(
                    id = sid,
                    conversationId = conv.id,
                    projectId = null,
                    rootRequest = "Process 100 queued engineering tasks",
                    status = "ACTIVE",
                    maxCycles = 250,
                    endlessMode = true
                )
            )
            val hundredTasks = (1..100).map { n ->
                ExecutionTaskEntity(
                    id = "t100_$n",
                    sessionId = sid,
                    sequenceOrder = n - 1,
                    title = "Engineering Task #$n",
                    description = "Analyze module #$n",
                    category = "RESEARCH",
                    assignedAgentId = "agent_researcher",
                    assignedAgentName = "Research Agent",
                    status = "PENDING"
                )
            }
            container.executionStateManager.taskQueue.enqueueInitialPlan(sid, hundredTasks)

            val doneSession = container.autonomousExecutionEngine.resumeInterruptedSession(sid)
            assertNotNull(doneSession)
            assertEquals("COMPLETED", doneSession!!.status)
            assertTrue(doneSession.verificationPassed)
            val finalSummary = container.executionStateManager.taskQueue.summarize(sid)
            assertEquals(100, finalSummary.total)
            assertEquals(100, finalSummary.completed)
            assertEquals(0, finalSummary.remaining)
        } finally {
            server.close()
            job.cancel()
            container.database.close()
        }
    }

    @Test
    fun `test 7 and 8 - rejects premature completion claim and only completes after verifier approves`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        val (server, job, _) = startMockHttpServer { idx, _, _ ->
            when (idx) {
                1 -> 200 to openAiMsgJson("""{"architectureSummary":"2-step module","tasks":[{"title":"Implement A","description":"Write A.kt","category":"DEVELOPMENT","assignedAgentId":"agent_senior_dev"},{"title":"Verify A","description":"Run diagnostics","category":"TESTING","assignedAgentId":"agent_tester","dependsOnIndices":[0]}]}""")
                2 -> 200 to openAiMsgJson("I'm done! Everything is finished.") // Premature claim with NO tool calls!
                3 -> 200 to openAiMsgJson("Now actually writing A.kt\n```tool_call\n{\"tool\":\"write_file\",\"args\":{\"path\":\"src/A.kt\",\"content\":\"fun a() = 100\"}}\n```")
                else -> 200 to openAiMsgJson("Running final diagnostics\n```tool_call\n{\"tool\":\"run_diagnostics\",\"args\":{}}\n```")
            }
        }

        try {
            val prov = AIProviderEntity("p_t78", "OpenAI", ProviderType.CUSTOM.name, "http://127.0.0.1:${server.localPort}/v1", "", "k", supportsStreaming = false)
            val model = AIModelEntity("m_t78", prov.id, "gpt", "GPT", supportsStreaming = false)
            container.database.aiProviderDao().upsert(prov)
            container.database.aiProviderDao().upsertModels(listOf(model))
            val proj = container.projectManager.createProject("PrematureGuardProj", "Premature check", "Kotlin")
            container.activeProjectId.value = proj.id
            val conv = ConversationEntity(id = "conv_t78", title = "Guard Test", mode = "AGENT", projectId = proj.id)
            container.database.chatDao().upsertConversation(conv)

            val session = container.autonomousExecutionEngine.startNewExecution(
                conversation = conv,
                userRequest = "Implement and verify A.kt",
                provider = prov,
                model = model,
                projectId = proj.id,
                initialPromptMessages = listOf(ChatPromptMessage("user", "Implement and verify A.kt")),
                endlessMode = true
            )

            assertEquals("COMPLETED", session.status)
            assertTrue(session.verificationPassed)
            assertNotNull(session.finalReport)
            assertTrue(session.finalReport!!.contains("PASSED"))
            assertTrue(session.finalReport!!.contains("src/A.kt"))
            val logs = container.executionStateManager.getCycleLogs(session.id)
            assertTrue("Expected premature claim warning cycle log", logs.any { it.errorsAndWarnings.contains("Rejected premature completion") })
            assertTrue(File(proj.rootPath, "src/A.kt").exists())
        } finally {
            server.close()
            job.cancel()
            container.database.close()
        }
    }

    @Test
    fun `native OpenAI tool_calls and Gemini multi-part functionCall stream without null leakage`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        val (server, job, _) = startMockHttpServer { _, path, _ ->
            if (path.contains("chat/completions")) {
                // OpenAI response with content: null + native tool_calls
                200 to """{"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[{"id":"call_1","type":"function","function":{"name":"write_file","arguments":"{\"path\":\"App.kt\",\"content\":\"fun main() {}\"}"}}]},"finish_reason":"tool_calls"}],"usage":{"prompt_tokens":10,"completion_tokens":12}}"""
            } else {
                // Gemini response with parts[0] thought: true and parts[1] functionCall
                200 to """{"candidates":[{"content":{"parts":[{"thought":true,"text":"thinking..."},{"functionCall":{"name":"run_diagnostics","args":{}}}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":12,"candidatesTokenCount":8}}"""
            }
        }

        try {
            val encryptedKey = container.cryptoManager.encrypt("test-api-key-1234")
            val oaiProv = AIProviderEntity("p_nat_oai", "OpenAI", ProviderType.OPENAI.name, "http://127.0.0.1:${server.localPort}/v1", encryptedKey, "test••••1234", supportsStreaming = false)
            val oaiModel = AIModelEntity("m_nat_oai", oaiProv.id, "gpt-4.1", "GPT-4.1", supportsStreaming = false)
            var oaiText = ""
            var oaiCalls = 0
            container.aiProviderClient.streamCompletion(oaiProv, oaiModel, listOf(ChatPromptMessage("user", "hi")), tools = container.toolExecutionManager.defaultProviderTools())
                .collect { ch ->
                    if (ch is com.example.modules.aiprovider.StreamChunk.Completed) {
                        oaiText = ch.fullText
                        oaiCalls = ch.nativeToolCalls.size
                    }
                }
            assertFalse("Literal 'null' must never leak from content: null", oaiText == "null")
            assertEquals(1, oaiCalls)

            val gemProv = AIProviderEntity("p_nat_gem", "Gemini", ProviderType.GEMINI.name, "http://127.0.0.1:${server.localPort}/v1beta", encryptedKey, "test••••1234", supportsStreaming = false)
            val gemModel = AIModelEntity("m_nat_gem", gemProv.id, "gemini-2.5-pro", "Gemini 2.5 Pro", supportsStreaming = false)
            var gemText = ""
            var gemCalls = 0
            container.aiProviderClient.streamCompletion(gemProv, gemModel, listOf(ChatPromptMessage("user", "hi")), tools = container.toolExecutionManager.defaultProviderTools())
                .collect { ch ->
                    if (ch is com.example.modules.aiprovider.StreamChunk.Completed) {
                        gemText = ch.fullText
                        gemCalls = ch.nativeToolCalls.size
                    }
                }
            assertFalse("Thinking part should be skipped", gemText.contains("thinking..."))
            assertEquals(1, gemCalls)
        } finally {
            server.close()
            job.cancel()
            container.database.close()
        }
    }

    @Test
    fun `live IDE console card displays active agent, tool, task counts, and expands collapsible timeline`() {
        val sampleTasks = listOf(
            ExecutionTaskEntity("ui_t1", "s1", sequenceOrder = 0, title = "Design Architecture", description = "desc", status = "COMPLETED"),
            ExecutionTaskEntity("ui_t2", "s1", sequenceOrder = 1, title = "Implement Engine", description = "desc", status = "RUNNING")
        )
        val sampleTimeline = listOf(
            ExecutionCycleLogEntity("ui_c1", "s1", 1, "ARCHITECT", "agent_architect", "Software Architect Agent", "GPT-4.1", "list_files", "Inspected 12 files", status = "SUCCESS")
        )

        composeRule.setContent {
            DevOSTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    LiveAIStudioConsoleCard(
                        stageLabel = "EXECUTE",
                        activeModelName = "GPT-4.1",
                        currentIteration = 2,
                        maxIterations = 24,
                        endlessMode = false,
                        waveNumber = 1,
                        startedAtMs = System.currentTimeMillis() - 5000L,
                        tokensUsed = 1250,
                        touchedFilesCount = 3,
                        thoughtPreview = "Writing repository layer...",
                        recentFiles = listOf("src/Repo.kt"),
                        onOpenFile = {},
                        onStop = {},
                        activeAgentName = "Senior Developer Agent",
                        activeToolName = "write_file",
                        currentActivity = "Implementing Repo.kt",
                        nextRecommendedAction = "Run diagnostics next",
                        completedTasksCount = 1,
                        remainingTasksCount = 1,
                        failedTasksCount = 0,
                        totalTasksCount = 2,
                        isPaused = false,
                        onPause = {},
                        onResume = {},
                        tasks = sampleTasks,
                        timeline = sampleTimeline
                    )
                }
            }
        }

        composeRule.onNodeWithText("Senior Developer Agent").assertIsDisplayed()
        composeRule.onNodeWithText("write_file").assertIsDisplayed()
        composeRule.onNodeWithText("Tasks 1/2 · 1 left").assertIsDisplayed()
        composeRule.onNodeWithTag("live_console_timeline_toggle").performScrollTo().performClick()
        composeRule.onNodeWithText("#1 Design Architecture").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("C1 [SUCCESS] Software Architect Agent: Inspected 12 files").performScrollTo().assertIsDisplayed()
    }
}
