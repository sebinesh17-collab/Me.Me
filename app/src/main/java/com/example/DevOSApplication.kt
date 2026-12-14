package com.example

import android.app.Application
import com.example.modules.background.NotificationChannels
import com.example.modules.background.TaskRecoveryWorker
import com.example.modules.background.WorkflowScheduleWorker
import com.example.modules.core.AppContainer

class DevOSApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        NotificationChannels.ensureCreated(this)
        container = AppContainer(this)
        container.bootstrapDefaults()
        TaskRecoveryWorker.enqueueRecoveryCheck(this)
        WorkflowScheduleWorker.ensurePeriodicSchedule(this)
    }
}
