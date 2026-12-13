package com.example.modules.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.DevOSApplication
import com.example.MainActivity
import com.example.R
import com.example.modules.core.database.NotificationEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.UUID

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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        NotificationChannels.ensureCreated(this)
        val app = applicationContext as? DevOSApplication
        when (intent?.action) {
            ACTION_PAUSE_ALL -> {
                serviceScope.launch {
                    app?.container?.agentOrchestrator?.pauseAll()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_STOP_ALL -> {
                serviceScope.launch {
                    app?.container?.agentOrchestrator?.emergencyStopAll()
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

        serviceScope.launch {
            app?.container?.resourcePolicyEngine?.refreshTelemetry()
        }
        return START_NOT_STICKY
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
            val runningOrQueued = unfinished.filter { it.status == "RUNNING" }
            runningOrQueued.forEach { stale ->
                val cp = container.database.agentDao().getLatestCheckpoint(stale.id)
                container.database.agentDao().upsertTask(
                    stale.copy(
                        status = "PAUSED",
                        checkpointSummary = "Recovered after restart (step ${cp?.stepIndex ?: stale.currentStep})"
                    )
                )
            }
            container.database.memoryAndTelemetryDao().insertNotification(
                NotificationEntity(
                    id = UUID.randomUUID().toString(),
                    category = "SYSTEM",
                    title = "Task Recovery Available",
                    message = "${unfinished.size} unfinished agent task(s) detected and checkpointed.",
                    requiresAction = true
                )
            )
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
                val req = OneTimeWorkRequestBuilder<TaskRecoveryWorker>().build()
                WorkManager.getInstance(appCtx).enqueueUniqueWork(
                    "devos_task_recovery",
                    ExistingWorkPolicy.REPLACE,
                    req
                )
            }
        }
    }
}
