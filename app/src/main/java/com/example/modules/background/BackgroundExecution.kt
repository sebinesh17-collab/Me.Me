package com.example.modules.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.DevOSApplication
import com.example.MainActivity
import com.example.R
import com.example.modules.core.database.ExecutionLogEntity
import com.example.modules.core.database.NotificationEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.TimeUnit

data class BackgroundEngineStatus(
    val foregroundServiceActive: Boolean = false,
    val activeSummary: String = "Idle",
    val workerStatus: String = "Standby",
    val lastRecoveryAt: Long? = null,
    val lastMemoryTrimLevel: Int? = null
)

object BackgroundEngineMonitor {
    private val _status = MutableStateFlow(BackgroundEngineStatus())
    val status: StateFlow<BackgroundEngineStatus> = _status.asStateFlow()

    fun update(transform: (BackgroundEngineStatus) -> BackgroundEngineStatus) {
        _status.value = transform(_status.value)
    }
}

object NotificationChannels {
    const val CHANNEL_AGENT_EXECUTION = "devos_agent_execution"
    const val CHANNEL_SYSTEM_ALERTS = "devos_system_alerts"

    fun ensureCreated(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val execChannel = NotificationChannel(
                CHANNEL_AGENT_EXECUTION,
                context.getString(R.string.notification_channel_agent_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.notification_channel_agent_desc)
            }
            val alertChannel = NotificationChannel(
                CHANNEL_SYSTEM_ALERTS,
                context.getString(R.string.notification_channel_alerts_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.notification_channel_alerts_desc)
            }
            nm.createNotificationChannel(execChannel)
            nm.createNotificationChannel(alertChannel)
        }
    }
}

class AgentExecutionService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var monitorLoopJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        NotificationChannels.ensureCreated(this)
        val app = applicationContext as? DevOSApplication
        when (intent?.action) {
            ACTION_PAUSE_ALL -> {
                serviceScope.launch {
                    app?.container?.agentOrchestrator?.pauseAll()
                    BackgroundEngineMonitor.update {
                        it.copy(foregroundServiceActive = false, activeSummary = "Paused by owner")
                    }
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_STOP_ALL -> {
                serviceScope.launch {
                    app?.container?.agentOrchestrator?.emergencyStopAll()
                    BackgroundEngineMonitor.update {
                        it.copy(foregroundServiceActive = false, activeSummary = "Stopped by owner")
                    }
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return START_NOT_STICKY
            }
        }

        val summary = intent?.getStringExtra(EXTRA_TASK_SUMMARY) ?: "Autonomous workstation active"
        val notification = buildNotification(summary)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        BackgroundEngineMonitor.update {
            it.copy(foregroundServiceActive = true, activeSummary = summary)
        }

        monitorLoopJob?.cancel()
        monitorLoopJob = serviceScope.launch {
            val container = app?.container ?: return@launch
            while (isActive) {
                val res = container.resourcePolicyEngine.refreshTelemetry()
                val unfinished = container.database.agentDao().getUnfinishedTasks()
                val runningCount = unfinished.count { it.status == "RUNNING" }
                val queuedCount = unfinished.count { it.status == "QUEUED" }
                if (res.concurrencyCap == 0 && runningCount > 0) {
                    container.agentOrchestrator.pauseAll()
                    BackgroundEngineMonitor.update {
                        it.copy(activeSummary = "Paused: ${res.policyMessage}")
                    }
                    break
                }
                if (queuedCount > 0 && runningCount == 0 && !container.agentOrchestrator.isEmergencyStopped.value) {
                    container.agentOrchestrator.resumeSafeTasks()
                }
                BackgroundEngineMonitor.update {
                    it.copy(
                        foregroundServiceActive = true,
                        activeSummary = "$runningCount running · $queuedCount queued · ${res.thermalState.label}"
                    )
                }
                delay(4_000L)
                val updatedUnfinished = container.database.agentDao().getUnfinishedTasks()
                if (updatedUnfinished.none { it.status == "RUNNING" || it.status == "QUEUED" }) {
                    break
                }
            }
        }
        return START_REDELIVER_INTENT
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        BackgroundEngineMonitor.update { it.copy(lastMemoryTrimLevel = level) }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            val app = applicationContext as? DevOSApplication
            serviceScope.launch {
                app?.container?.agentOrchestrator?.pauseAll()
                app?.container?.database?.memoryAndTelemetryDao()?.insertLog(
                    ExecutionLogEntity(
                        id = UUID.randomUUID().toString(),
                        level = "WARN",
                        sourceModule = "background-execution",
                        message = "OS trimMemory(level=$level): paused running agents gracefully and saved checkpoints."
                    )
                )
            }
        }
    }

    private fun buildNotification(summary: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val pauseIntent = Intent(this, AgentExecutionService::class.java).apply { action = ACTION_PAUSE_ALL }
        val pausePending = PendingIntent.getService(
            this, 1, pauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, AgentExecutionService::class.java).apply { action = ACTION_STOP_ALL }
        val stopPending = PendingIntent.getService(
            this, 2, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, NotificationChannels.CHANNEL_AGENT_EXECUTION)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("DevOS Agent Execution")
            .setContentText(summary)
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_media_pause, "Pause All", pausePending)
            .addAction(android.R.drawable.ic_delete, "Stop", stopPending)
            .build()
    }

    override fun onDestroy() {
        BackgroundEngineMonitor.update { it.copy(foregroundServiceActive = false, activeSummary = "Idle") }
        monitorLoopJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val NOTIFICATION_ID = 4101
        const val ACTION_START = "com.example.action.START_AGENT_SERVICE"
        const val ACTION_PAUSE_ALL = "com.example.action.PAUSE_ALL_AGENTS"
        const val ACTION_STOP_ALL = "com.example.action.STOP_ALL_AGENTS"
        const val EXTRA_TASK_SUMMARY = "extra_task_summary"

        fun startFromForeground(context: Context, summary: String) {
            NotificationChannels.ensureCreated(context)
            val intent = Intent(context, AgentExecutionService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TASK_SUMMARY, summary)
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, AgentExecutionService::class.java))
            }
            BackgroundEngineMonitor.update { it.copy(foregroundServiceActive = false, activeSummary = "Idle") }
        }
    }
}

class TaskRecoveryWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? DevOSApplication ?: return Result.success()
        val container = app.container
        val unfinished = container.database.agentDao().getUnfinishedTasks()
        if (unfinished.isNotEmpty()) {
            val staleRunning = unfinished.filter { it.status == "RUNNING" }
            staleRunning.forEach { stale ->
                val cp = container.database.agentDao().getLatestCheckpoint(stale.id)
                container.database.agentDao().upsertTask(
                    stale.copy(
                        status = "PAUSED",
                        checkpointSummary = "Recovered after restart (step ${cp?.stepIndex ?: stale.currentStep})"
                    )
                )
            }
            val queued = unfinished.filter { it.status == "QUEUED" }
            if (queued.isNotEmpty()) {
                AgentBackgroundWorker.enqueueQueuedRecovery(applicationContext)
            }
            container.database.memoryAndTelemetryDao().insertNotification(
                NotificationEntity(
                    id = UUID.randomUUID().toString(),
                    category = "SYSTEM",
                    title = "Task Recovery Available",
                    message = "${unfinished.size} unfinished agent task(s) detected (${queued.size} queued, ${staleRunning.size} checkpointed).",
                    requiresAction = staleRunning.isNotEmpty()
                )
            )
            BackgroundEngineMonitor.update {
                it.copy(
                    workerStatus = "Recovered ${unfinished.size} task(s)",
                    lastRecoveryAt = System.currentTimeMillis()
                )
            }
        } else {
            BackgroundEngineMonitor.update {
                it.copy(workerStatus = "Verified clean", lastRecoveryAt = System.currentTimeMillis())
            }
        }
        return Result.success()
    }

    companion object {
        fun enqueueRecoveryCheck(context: Context) {
            runCatching {
                val appCtx = context.applicationContext
                if (!WorkManager.isInitialized()) {
                    WorkManager.initialize(appCtx, androidx.work.Configuration.Builder().build())
                }
                val req = OneTimeWorkRequestBuilder<TaskRecoveryWorker>()
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(appCtx).enqueueUniqueWork(
                    "devos_task_recovery",
                    ExistingWorkPolicy.REPLACE,
                    req
                )
            }
        }
    }
}

class AgentBackgroundWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? DevOSApplication ?: return Result.success()
        val container = app.container
        BackgroundEngineMonitor.update { it.copy(workerStatus = "Executing queued tasks") }

        val resource = container.resourcePolicyEngine.refreshTelemetry()
        if (resource.concurrencyCap == 0) {
            BackgroundEngineMonitor.update { it.copy(workerStatus = "Deferred: ${resource.policyMessage}") }
            return Result.retry()
        }

        val resumed = container.agentOrchestrator.resumeSafeTasks()
        container.database.memoryAndTelemetryDao().insertLog(
            ExecutionLogEntity(
                id = UUID.randomUUID().toString(),
                level = "INFO",
                sourceModule = "background-worker",
                message = "WorkManager processed background queue (dispatched $resumed task(s))."
            )
        )
        BackgroundEngineMonitor.update { it.copy(workerStatus = "Last batch dispatched $resumed task(s)") }
        return Result.success()
    }

    companion object {
        fun enqueueQueuedRecovery(context: Context, requireNetwork: Boolean = false) {
            runCatching {
                val appCtx = context.applicationContext
                if (!WorkManager.isInitialized()) {
                    WorkManager.initialize(appCtx, androidx.work.Configuration.Builder().build())
                }
                val constraints = Constraints.Builder()
                    .setRequiresBatteryNotLow(true)
                    .apply {
                        if (requireNetwork) setRequiredNetworkType(NetworkType.CONNECTED)
                    }
                    .build()
                val req = OneTimeWorkRequestBuilder<AgentBackgroundWorker>()
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(appCtx).enqueueUniqueWork(
                    "devos_agent_background_queue",
                    ExistingWorkPolicy.KEEP,
                    req
                )
                BackgroundEngineMonitor.update { it.copy(workerStatus = "Queued in WorkManager") }
            }
        }
    }
}

class WorkflowScheduleWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? DevOSApplication ?: return Result.success()
        val container = app.container
        val resource = container.resourcePolicyEngine.refreshTelemetry()
        if (resource.concurrencyCap == 0) return Result.retry()

        val schedules = container.database.cloudDao().getEnabledSchedulesOnce()
        val now = System.currentTimeMillis()
        for (sched in schedules) {
            val intervalMs = sched.intervalMinutes.coerceAtLeast(15L) * 60_000L
            val last = sched.lastRunAt ?: 0L
            if (now - last >= intervalMs) {
                val wf = container.database.workflowDao().getWorkflow(sched.workflowId) ?: continue
                val exec = container.workflowEngine.executeWorkflow(wf, initialInput = "Scheduled trigger (${sched.triggerType})")
                container.database.cloudDao().upsertSchedule(
                    sched.copy(lastRunAt = System.currentTimeMillis(), lastStatus = exec.status)
                )
            }
        }
        return Result.success()
    }

    companion object {
        fun ensurePeriodicSchedule(context: Context) {
            runCatching {
                val appCtx = context.applicationContext
                if (!WorkManager.isInitialized()) {
                    WorkManager.initialize(appCtx, androidx.work.Configuration.Builder().build())
                }
                val constraints = Constraints.Builder()
                    .setRequiresBatteryNotLow(true)
                    .build()
                val req = PeriodicWorkRequestBuilder<WorkflowScheduleWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 60, TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(appCtx).enqueueUniquePeriodicWork(
                    "devos_scheduled_workflows",
                    ExistingPeriodicWorkPolicy.KEEP,
                    req
                )
            }
        }
    }
}

class BootRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            NotificationChannels.ensureCreated(context)
            TaskRecoveryWorker.enqueueRecoveryCheck(context)
            WorkflowScheduleWorker.ensurePeriodicSchedule(context)
        }
    }
}
