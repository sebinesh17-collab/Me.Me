package com.example

import android.content.Context
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.modules.chat.ChatViewModel
import com.example.modules.core.AppContainer
import com.example.modules.core.WorkstationViewModel
import com.example.modules.core.database.AgentTaskEntity
import com.example.modules.core.database.DevOSDatabase
import com.example.modules.core.database.TaskCheckpointEntity
import com.example.modules.navigation.DevOSAppRoot
import com.example.modules.security.PinLockManager
import com.example.modules.workflow.WorkflowEdge
import com.example.modules.workflow.WorkflowNodeType
import com.example.modules.core.database.WorkflowEntity
import com.example.modules.core.database.WorkflowNodeEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
