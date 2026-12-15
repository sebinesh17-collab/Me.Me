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
import android.os.PowerManager
import android.os.UserManager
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
import com.example.modules.aiprovider.ChatPromptMessage
import com.example.modules.core.database.ConversationEntity
import com.example.modules.core.database.ExecutionLogEntity
import com.example.modules.core.database.MessageEntity
import com.example.modules.core.database.NotificationEntity
import com.example.modules.modelrouter.ChatMode
import com.example.modules.modelrouter.RoutingRequest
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
import org.json.JSONArray
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

data class BackgroundEngineStatus(
    val foregroundServiceActive: Boolean = false,
    val activeSummary: String = "Idle",
    val workerStatus: String = "Standby",
    val lastRecoveryAt: Long? = null,
    val lastMemoryTrimLevel: Int? = null,
    val queuedPromptsCount: Int = 0
)

object BackgroundEngineMonitor {
    private val _status = MutableStateFlow(BackgroundEngineStatus())
    val status: StateFlow<BackgroundEngineStatus> = _status.asStateFlow()

    fun update(transform: (BackgroundEngineStatus) -> BackgroundEngineStatus) {
        _status.value = transform(_status.value)
    }
}

object WakeLockHelper {
    fun acquirePartial(context: Context, tag: String, timeoutMs: Long = 20 * 60_000L): PowerManager.WakeLock? {
        return runCatching {
            val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DevOS:$tag")?.apply {
                setReferenceCounted(false)
                acquire(timeoutMs)
            }
        }.getOrNull()
    }

    fun releaseQuietly(wakeLock: PowerManager.WakeLock?) {
        runCatching {
            if (wakeLock != null && wakeLock.isHeld) {
                wakeLock.release()
            }
        }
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
    private var wakeLock: PowerManager.WakeLock? = null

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
                    WakeLockHelper.releaseQuietly(wakeLock)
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
                    WakeLockHelper.releaseQuietly(wakeLock)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return START_NOT_STICKY
            }
        }

        val summary = intent?.getStringExtra(EXTRA_TASK_SUMMARY) ?: "Autonomous 24/7 workstation active"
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

        if (wakeLock == null || wakeLock?.isHeld == false) {
            wakeLock = WakeLockHelper.acquirePartial(this, "AgentForegroundService", 30 * 60_000L)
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
                val pendingQueue = container.database.chatDao().getPendingQueuedPromptsOnce()
                val recoverableSessions = container.database.executionDao().getRecoverableSessionsOnce()
                val activeExecRunning = container.executionMonitor.telemetry.value.isRunning
                val runningCount = unfinished.count { it.status == "RUNNING" } +
                    pendingQueue.count { it.status == "RUNNING" } +
                    (if (activeExecRunning) 1 else 0)
                val queuedCount = unfinished.count { it.status == "QUEUED" } +
                    pendingQueue.count { it.status == "QUEUED" } +
                    recoverableSessions.count { it.status == "ACTIVE" || it.status == "PAUSED" }

                if (res.concurrencyCap == 0 && runningCount > 0) {
                    container.agentOrchestrator.pauseAll()
                    BackgroundEngineMonitor.update {
                        it.copy(activeSummary = "Paused: ${res.policyMessage}", queuedPromptsCount = pendingQueue.size)
                    }
                    break
                }
                if (queuedCount > 0 && runningCount == 0 && !container.agentOrchestrator.isEmergencyStopped.value) {
                    container.agentOrchestrator.resumeSafeTasks()
                    if (pendingQueue.any { it.status == "QUEUED" } || recoverableSessions.isNotEmpty()) {
                        val settings = container.database.settingsDao().getSettingsOnce()
                        AgentBackgroundWorker.enqueueQueuedRecovery(
                            context = applicationContext,
                            requireBatteryNotLow = !(settings?.allowLowBatteryExecution ?: true)
                        )
                    }
                }
                val liveSummary = "$runningCount active · $queuedCount queued · ${res.batteryPercent}% ${res.thermalState.label}"
                BackgroundEngineMonitor.update {
                    it.copy(
                        foregroundServiceActive = true,
                        activeSummary = liveSummary,
                        queuedPromptsCount = pendingQueue.size
                    )
                }
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.notify(NOTIFICATION_ID, buildNotification(liveSummary))

                delay(4_000L)
                val updatedUnfinished = container.database.agentDao().getUnfinishedTasks()
                val updatedQueue = container.database.chatDao().getPendingQueuedPromptsOnce()
                val updatedSessions = container.database.executionDao().getRecoverableSessionsOnce()
                if (updatedUnfinished.none { it.status == "RUNNING" || it.status == "QUEUED" } &&
                    updatedQueue.none { it.status == "RUNNING" || it.status == "QUEUED" } &&
                    updatedSessions.none { it.status == "ACTIVE" } &&
                    !container.executionMonitor.telemetry.value.isRunning
                ) {
                    break
                }
            }
            WakeLockHelper.releaseQuietly(wakeLock)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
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
            .setContentTitle("DevOS 24/7 Autonomous Engine")
            .setContentText(summary)
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_media_pause, "Pause All", pausePending)
            .addAction(android.R.drawable.ic_delete, "Stop", stopPending)
            .build()
    }

    override fun onDestroy() {
        BackgroundEngineMonitor.update { it.copy(foregroundServiceActive = false, activeSummary = "Idle") }
        WakeLockHelper.releaseQuietly(wakeLock)
        wakeLock = null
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
        val chatDao = container.database.chatDao()
        val settings = container.database.settingsDao().getSettingsOnce()
        val allowLowBattery = settings?.allowLowBatteryExecution ?: true

        val unfinished = container.database.agentDao().getUnfinishedTasks()
        val staleRunning = unfinished.filter { it.status == "RUNNING" }
        staleRunning.forEach { stale ->
            val cp = container.database.agentDao().getLatestCheckpoint(stale.id)
            container.database.agentDao().upsertTask(
                stale.copy(
                    status = "PAUSED",
                    checkpointSummary = "Recovered after restart/reboot (step ${cp?.stepIndex ?: stale.currentStep})"
                )
            )
        }
        val queuedTasks = unfinished.filter { it.status == "QUEUED" }

        // Recover any 24/7 queued chat prompts interrupted by app close or device reboot
        val pendingPrompts = chatDao.getPendingQueuedPromptsOnce()
        pendingPrompts.filter { it.status == "RUNNING" }.forEach { interrupted ->
            chatDao.upsertQueuedPrompt(
                interrupted.copy(
                    status = "QUEUED",
                    lastStepSummary = "Auto-recovered after reboot/restart at step ${interrupted.currentIteration}",
                    updatedAt = System.currentTimeMillis()
                )
            )
        }

        // Recover any interrupted autonomous execution sessions (ExecutionSessionEntity + ExecutionTaskEntity)
        val recoverableSessions = container.executionStateManager.getLatestRecoverableSessions()
        recoverableSessions.forEach { sess ->
            container.executionStateManager.taskQueue.requeueInterruptedTasks(sess.id)
            if (sess.status == "ACTIVE") {
                container.executionStateManager.updateSession(
                    sess.copy(
                        status = "PAUSED",
                        lastCycleSummary = "Recovered at cycle ${sess.currentCycle} after restart/reboot"
                    )
                )
            }
        }

        if (unfinished.isNotEmpty() || pendingPrompts.isNotEmpty() || recoverableSessions.isNotEmpty()) {
            if (queuedTasks.isNotEmpty() || pendingPrompts.isNotEmpty() || recoverableSessions.isNotEmpty()) {
                AgentBackgroundWorker.enqueueQueuedRecovery(
                    context = applicationContext,
                    requireNetwork = false,
                    requireBatteryNotLow = !allowLowBattery
                )
            }
            container.database.memoryAndTelemetryDao().insertNotification(
                NotificationEntity(
                    id = UUID.randomUUID().toString(),
                    category = "SYSTEM",
                    title = "24/7 Task Recovery",
                    message = "${unfinished.size} agent task(s), ${pendingPrompts.size} prompt(s), & ${recoverableSessions.size} execution session(s) auto-recovered.",
                    requiresAction = false
                )
            )
            BackgroundEngineMonitor.update {
                it.copy(
                    workerStatus = "Recovered ${unfinished.size} task(s), ${pendingPrompts.size} prompt(s), ${recoverableSessions.size} session(s)",
                    lastRecoveryAt = System.currentTimeMillis(),
                    queuedPromptsCount = pendingPrompts.size + recoverableSessions.size
                )
            }
        } else {
            BackgroundEngineMonitor.update {
                it.copy(
                    workerStatus = "Verified clean",
                    lastRecoveryAt = System.currentTimeMillis(),
                    queuedPromptsCount = 0
                )
            }
        }
        WorkflowScheduleWorker.ensurePeriodicSchedule(
            context = applicationContext,
            requireBatteryNotLow = !allowLowBattery
        )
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
        val chatDao = container.database.chatDao()
        val wakeLock = WakeLockHelper.acquirePartial(applicationContext, "AgentBackgroundWorker", 25 * 60_000L)

        try {
            BackgroundEngineMonitor.update { it.copy(workerStatus = "Running 24/7 autonomous queue") }

            val resource = container.resourcePolicyEngine.refreshTelemetry()
            if (resource.concurrencyCap == 0) {
                BackgroundEngineMonitor.update { it.copy(workerStatus = "Deferred: ${resource.policyMessage}") }
                return Result.retry()
            }

            val resumed = container.agentOrchestrator.resumeSafeTasks()
            val recoverableSessions = container.executionStateManager.getLatestRecoverableSessions()
            for (sess in recoverableSessions) {
                if (container.agentOrchestrator.isEmergencyStopped.value) break
                runCatching {
                    container.autonomousExecutionEngine.resumeInterruptedSession(sess.id)
                }
            }
            val pendingPrompts = chatDao.getPendingQueuedPromptsOnce()
            var completedQueueCount = 0

            for (item in pendingPrompts) {
                if (container.agentOrchestrator.isEmergencyStopped.value) {
                    chatDao.upsertQueuedPrompt(
                        item.copy(status = "PAUSED", lastStepSummary = "Paused by owner stop", updatedAt = System.currentTimeMillis())
                    )
                    break
                }

                val settings = container.database.settingsDao().getSettingsOnce()
                val providers = container.database.aiProviderDao().getProvidersOnce()
                val models = container.database.aiProviderDao().getModelsOnce()

                val conversation = chatDao.getConversation(item.conversationId) ?: ConversationEntity(
                    id = item.conversationId,
                    title = item.title.take(40).ifBlank { "24/7 Autonomous Run" },
                    mode = ChatMode.AGENT.name,
                    projectId = item.projectId ?: container.activeProjectId.value ?: settings?.activeProjectId,
                    selectedProviderId = settings?.activeProviderId,
                    selectedModelId = settings?.activeModelId
                ).also { chatDao.upsertConversation(it) }

                val route = container.modelRouter.selectModel(
                    RoutingRequest(
                        mode = ChatMode.AGENT,
                        estimatedContextTokens = 8192,
                        requiresTools = true,
                        explicitProviderId = conversation.selectedProviderId ?: settings?.activeProviderId,
                        explicitModelId = conversation.selectedModelId ?: settings?.activeModelId
                    ),
                    providers,
                    models,
                    settings
                )

                val prov = route.provider
                val mod = route.model
                if (prov == null || mod == null) {
                    chatDao.upsertQueuedPrompt(
                        item.copy(
                            status = "FAILED",
                            error = "No enabled AI provider/model configured.",
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    continue
                }

                val targetProjId = item.projectId ?: conversation.projectId ?: settings?.activeProjectId
                if (!targetProjId.isNullOrBlank()) {
                    container.activeProjectId.value = targetProjId
                }
                val activeProj = targetProjId?.let { container.database.projectDao().getProject(it) }

                chatDao.upsertQueuedPrompt(
                    item.copy(
                        status = "RUNNING",
                        lastStepSummary = "Starting autonomous coding with ${mod.displayName}",
                        updatedAt = System.currentTimeMillis()
                    )
                )

                val researchPaths = runCatching {
                    val arr = JSONArray(item.researchFilePathsJson)
                    (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { p -> p.isNotBlank() } }
                }.getOrDefault(emptyList())

                val researchContent = buildString {
                    if (activeProj != null && researchPaths.isNotEmpty()) {
                        append("\n\nAttached Research / Specification Files in Workspace '${activeProj.name}':\n")
                        for (rel in researchPaths) {
                            val txt = runCatching {
                                container.projectManager.readFile(activeProj, rel)
                            }.getOrDefault("")
                            val preview = if (txt.isBlank()) "(binary/unreadable or not found at $rel)" else txt.take(12_000)
                            append("--- BEGIN RESEARCH FILE: $rel ---\n$preview\n--- END RESEARCH FILE: $rel ---\n")
                        }
                    }
                }

                val resumeNote = if (item.currentIteration > 0) {
                    "\n\n[BACKGROUND RECOVERY RESUME] Continuing previous run from step ${item.currentIteration}. Last progress: ${item.lastStepSummary}. Inspect existing workspace files first, keep going until 100% complete."
                } else ""

                val fullUserPrompt = "${item.promptText}$researchContent$resumeNote"
                val existingHistory = chatDao.getMessagesOnce(conversation.id)
                if (existingHistory.none { it.role == "USER" && it.content.contains(item.promptText.take(80)) }) {
                    chatDao.upsertMessage(
                        MessageEntity(
                            id = UUID.randomUUID().toString(),
                            conversationId = conversation.id,
                            role = "USER",
                            content = "[24/7 Autonomous Task: ${item.title}]\n${item.promptText}"
                        )
                    )
                }

                val sysPrompt = buildString {
                    if (!settings?.customSystemPrompt.isNullOrBlank()) {
                        append(settings!!.customSystemPrompt)
                    } else {
                        append("You are Personal AI Developer OS.")
                    }
                    if (activeProj != null) {
                        append("\nActive Project: ${activeProj.name} (${activeProj.primaryLanguage}, root=${activeProj.rootPath})")
                    }
                }
                val promptMessages = mutableListOf(ChatPromptMessage("system", sysPrompt))
                chatDao.getMessagesOnce(conversation.id).takeLast(10).forEach { m ->
                    val r = when (m.role) {
                        "USER" -> "user"
                        "ASSISTANT" -> "assistant"
                        else -> "user"
                    }
                    if (m.content.isNotBlank()) promptMessages.add(ChatPromptMessage(r, m.content))
                }
                if (promptMessages.lastOrNull()?.role != "user") {
                    promptMessages.add(ChatPromptMessage("user", fullUserPrompt))
                } else {
                    val last = promptMessages.removeAt(promptMessages.lastIndex)
                    promptMessages.add(ChatPromptMessage("user", "${last.content}\n$researchContent$resumeNote"))
                }

                var loopErr: String? = null
                runCatching {
                    container.autonomousExecutionEngine.startNewExecution(
                        conversation = conversation,
                        userRequest = fullUserPrompt,
                        provider = prov,
                        model = mod,
                        projectId = activeProj?.id ?: conversation.projectId,
                        initialPromptMessages = promptMessages,
                        endlessMode = item.endlessMode,
                        onIterationCheckpoint = { iter, summary ->
                            val latest = chatDao.getQueuedPrompt(item.id) ?: item
                            chatDao.upsertQueuedPrompt(
                                latest.copy(
                                    status = if (container.agentOrchestrator.isEmergencyStopped.value) "PAUSED" else "RUNNING",
                                    currentIteration = iter,
                                    lastStepSummary = summary.take(240),
                                    updatedAt = System.currentTimeMillis()
                                )
                            )
                            BackgroundEngineMonitor.update {
                                it.copy(workerStatus = "24/7 Run · ${item.title} (Cycle $iter)")
                            }
                        },
                        onProgress = { progress ->
                            BackgroundEngineMonitor.update {
                                it.copy(
                                    workerStatus = progress.statusLabel.ifBlank { "Running ${item.title}" },
                                    queuedPromptsCount = pendingPrompts.size
                                )
                            }
                        },
                        onStreamingDelta = {}
                    )
                }.onFailure { loopErr = it.message ?: it.javaClass.simpleName }

                val latestAfter = chatDao.getQueuedPrompt(item.id) ?: item
                val finalStatus = when {
                    loopErr != null -> "FAILED"
                    container.agentOrchestrator.isEmergencyStopped.value -> "PAUSED"
                    else -> "COMPLETED"
                }
                chatDao.upsertQueuedPrompt(
                    latestAfter.copy(
                        status = finalStatus,
                        error = loopErr,
                        lastStepSummary = if (finalStatus == "COMPLETED") "Completed autonomously at step ${latestAfter.currentIteration}" else latestAfter.lastStepSummary,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                if (finalStatus == "COMPLETED") completedQueueCount++
            }

            if (completedQueueCount > 0) {
                container.database.memoryAndTelemetryDao().insertNotification(
                    NotificationEntity(
                        id = UUID.randomUUID().toString(),
                        category = "AGENT",
                        title = "24/7 Autonomous Run Finished",
                        message = "Completed $completedQueueCount queued development task(s) in background.",
                        requiresAction = false
                    )
                )
            }

            container.database.memoryAndTelemetryDao().insertLog(
                ExecutionLogEntity(
                    id = UUID.randomUUID().toString(),
                    level = "INFO",
                    sourceModule = "background-worker",
                    message = "WorkManager processed queue: $resumed agent task(s), $completedQueueCount/${pendingPrompts.size} prompt task(s)."
                )
            )
            val remaining = chatDao.getPendingQueuedPromptsOnce().size
            BackgroundEngineMonitor.update {
                it.copy(
                    workerStatus = "Idle ($completedQueueCount completed)",
                    queuedPromptsCount = remaining
                )
            }
            return Result.success()
        } finally {
            WakeLockHelper.releaseQuietly(wakeLock)
        }
    }

    companion object {
        fun enqueueQueuedRecovery(
            context: Context,
            requireNetwork: Boolean = false,
            requireBatteryNotLow: Boolean = false
        ) {
            runCatching {
                val appCtx = context.applicationContext
                if (!WorkManager.isInitialized()) {
                    WorkManager.initialize(appCtx, androidx.work.Configuration.Builder().build())
                }
                val constraints = Constraints.Builder()
                    .apply {
                        if (requireBatteryNotLow) setRequiresBatteryNotLow(true)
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
                BackgroundEngineMonitor.update { it.copy(workerStatus = "Queued in 24/7 WorkManager") }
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
        fun ensurePeriodicSchedule(context: Context, requireBatteryNotLow: Boolean = false) {
            runCatching {
                val appCtx = context.applicationContext
                if (!WorkManager.isInitialized()) {
                    WorkManager.initialize(appCtx, androidx.work.Configuration.Builder().build())
                }
                val constraints = Constraints.Builder()
                    .apply {
                        if (requireBatteryNotLow) setRequiresBatteryNotLow(true)
                    }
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
        val supported = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            Intent.ACTION_MY_PACKAGE_REPLACED
        )
        if (action !in supported) return

        val um = context.getSystemService(Context.USER_SERVICE) as? UserManager
        val isUnlocked = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            um?.isUserUnlocked ?: true
        } else {
            true
        }
        if (!isUnlocked) {
            // Credential-encrypted storage (Room + WorkManager DB) is unavailable until unlock;
            // BOOT_COMPLETED will trigger recovery immediately after the user unlocks.
            return
        }

        runCatching {
            NotificationChannels.ensureCreated(context)
            TaskRecoveryWorker.enqueueRecoveryCheck(context)
            WorkflowScheduleWorker.ensurePeriodicSchedule(context, requireBatteryNotLow = false)
        }
    }
}
