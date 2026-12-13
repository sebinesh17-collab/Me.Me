package com.example

import android.content.Context
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import com.example.modules.core.database.TaskCheckpointEntity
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
import kotlinx.serialization.json.JsonPrimitive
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
    fun `workflow engine validates and executes starter workflow end to end`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        try {
            val wf = WorkflowEntity("wf_test", "Test Graph", "Unit test graph")
            val nodes = listOf(
                WorkflowNodeEntity("n1", "wf_test", WorkflowNodeType.START.name, "Start", "{\"initialPayload\":\"hello\"}", 0f, 0f),
                WorkflowNodeEntity("n2", "wf_test", WorkflowNodeType.CONDITIONAL.name, "Check", "{\"contains\":\"hello\"}", 100f, 0f),
                WorkflowNodeEntity("n3", "wf_test", WorkflowNodeType.END.name, "End", "{}", 200f, 0f)
            )
            val edges = listOf(
                WorkflowEdge("e1", "n1", "n2"),
                WorkflowEdge("e2", "n2", "n3", "true")
            )
            container.workflowEngine.saveWorkflowWithNodes(wf, nodes, edges)
            val validation = container.workflowEngine.validateWorkflow(nodes, edges)
            assertTrue(validation.isValid)

            val exec = container.workflowEngine.executeWorkflow(wf)
            assertEquals("COMPLETED", exec.status)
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
                    val headerBytes = java.io.ByteArrayOutputStream()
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
    fun `compose navigation traverses all 5 primary destinations and control center`() {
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
        composeRule.onNodeWithTag("chat_agent_steps_button").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_agents").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Autonomous Agents").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_projects").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Project Workspaces").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_workflows").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("workflow_create_button").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_devtools").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Developer Tools").assertIsDisplayed()

        composeRule.onNodeWithTag("topbar_control_center_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Owner Control Center").assertIsDisplayed()

        container.database.close()
    }
}
