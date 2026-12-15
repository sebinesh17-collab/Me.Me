package com.example

import android.app.Application
import com.example.modules.background.AgentBackgroundWorker
import com.example.modules.background.NotificationChannels
import com.example.modules.background.TaskRecoveryWorker
import com.example.modules.background.WorkflowScheduleWorker
import com.example.modules.core.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class DevOSApplication : Application() {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        NotificationChannels.ensureCreated(this)
        container = AppContainer(this)
        container.bootstrapDefaults()
        TaskRecoveryWorker.enqueueRecoveryCheck(this)
        WorkflowScheduleWorker.ensurePeriodicSchedule(this, requireBatteryNotLow = false)

        appScope.launch {
            runCatching {
                val pending = container.database.chatDao().getPendingQueuedPromptsOnce()
                val sessions = container.database.executionDao().getRecoverableSessionsOnce()
                if (pending.isNotEmpty() || sessions.isNotEmpty()) {
                    val settings = container.database.settingsDao().getSettingsOnce()
                    AgentBackgroundWorker.enqueueQueuedRecovery(
                        context = this@DevOSApplication,
                        requireBatteryNotLow = !(settings?.allowLowBatteryExecution ?: true)
                    )
                }
            }
        }
    }
}
