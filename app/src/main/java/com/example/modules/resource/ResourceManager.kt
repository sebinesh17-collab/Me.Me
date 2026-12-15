package com.example.modules.resource

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import com.example.modules.background.BackgroundEngineMonitor
import com.example.modules.core.database.CloudDao
import com.example.modules.core.database.MemoryAndTelemetryDao
import com.example.modules.core.database.ResourceSnapshotEntity
import com.example.modules.core.database.SettingsDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID

enum class ThermalState(val label: String) {
    NORMAL("NORMAL"),
    WARM("WARM"),
    HOT("HOT"),
    CRITICAL("CRITICAL"),
    RECOVERY("RECOVERY")
}

data class DeviceResourceState(
    val totalRamMb: Long = 0L,
    val availableRamMb: Long = 0L,
    val isLowRamSystem: Boolean = false,
    val appHeapUsedMb: Long = 0L,
    val appHeapMaxMb: Long = 0L,
    val cpuLoadPercent: Int = 0,
    val thermalState: ThermalState = ThermalState.NORMAL,
    val batteryPercent: Int = 100,
    val batteryTempC: Float = 28.0f,
    val isCharging: Boolean = false,
    val freeStorageMb: Long = 0L,
    val totalStorageMb: Long = 0L,
    val isNetworkOnline: Boolean = true,
    val networkTransport: String = "Offline",
    val backgroundWorkerStatus: String = "Standby",
    val cloudConnected: Boolean = false,
    val lowBatteryOverrideEnabled: Boolean = true,
    val concurrencyCap: Int = 1,
    val policyMessage: String = "Nominal — sequential low-RAM mode"
)

data class ScheduleDecision(val allowed: Boolean, val reason: String)

data class StorageBreakdown(
    val projectsBytes: Long,
    val cacheBytes: Long,
    val logsBytes: Long,
    val tempBytes: Long,
    val skillsBytes: Long,
    val databaseBytes: Long,
    val backupsBytes: Long,
    val freeInternalBytes: Long,
    val duplicateFilesCount: Int
)

class ResourcePolicyEngine(
    private val context: Context,
    private val settingsDao: SettingsDao,
    private val telemetryDao: MemoryAndTelemetryDao,
    private val cloudDao: CloudDao? = null
) {
    private val _state = MutableStateFlow(DeviceResourceState())
    val state: StateFlow<DeviceResourceState> = _state.asStateFlow()

    private var previousThermalState: ThermalState = ThermalState.NORMAL
    private var lastWallTimeMs: Long = android.os.SystemClock.elapsedRealtime()
    private var lastCpuTimeMs: Long = android.os.Process.getElapsedCpuTime()

    suspend fun refreshTelemetry(): DeviceResourceState = withContext(Dispatchers.IO) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val totalRamMb = memInfo.totalMem / (1024L * 1024L)
        val availRamMb = memInfo.availMem / (1024L * 1024L)

        val runtime = Runtime.getRuntime()
        val appHeapUsedMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L)
        val appHeapMaxMb = runtime.maxMemory() / (1024L * 1024L)
        val cpuLoadPct = estimateCpuLoadPercent(runtime.availableProcessors().coerceAtLeast(1))

        // Battery info
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPct = if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt().coerceIn(0, 100) else 100
        val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 280) ?: 280
        val batteryTempC = tempTenths / 10f
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

        // Thermal state machine
        val rawThermal = readHardwareThermalState(batteryTempC)
        val resolvedThermal = if (previousThermalState in listOf(ThermalState.HOT, ThermalState.CRITICAL) &&
            rawThermal in listOf(ThermalState.NORMAL, ThermalState.WARM)
        ) {
            ThermalState.RECOVERY
        } else {
            rawThermal
        }
        previousThermalState = resolvedThermal

        // Storage
        val stat = StatFs(context.filesDir.absolutePath)
        val freeStorageMb = stat.availableBytes / (1024L * 1024L)
        val totalStorageMb = stat.totalBytes / (1024L * 1024L)

        // Connectivity & Transport
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val net = cm?.activeNetwork
        val caps = cm?.getNetworkCapabilities(net)
        val isOnline = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val transport = when {
            caps == null -> "Offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WiFi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            isOnline -> "Connected"
            else -> "Offline"
        }

        val bgStatus = BackgroundEngineMonitor.status.value
        val cloudConnected = runCatching { cloudDao?.getWorkspacesOnce()?.any { it.isConnected } == true }.getOrDefault(false)

        val settings = settingsDao.getSettingsOnce()
        val ramFloor = settings?.ramLowThresholdMb ?: 250
        val batFloor = settings?.batteryLowThresholdPct ?: 20
        val allowLowBat = settings?.allowLowBatteryExecution ?: true
        val configuredCap = settings?.maxConcurrentAgents ?: 1
        val isLowRamMeasured = totalRamMb > 0L && (memInfo.lowMemory || availRamMb < ramFloor)

        val effectiveCap = when {
            resolvedThermal == ThermalState.CRITICAL -> 0
            isLowRamMeasured -> 0
            !allowLowBat && !isCharging && batteryPct < batFloor -> 0
            totalRamMb in 1L..3500L -> 1 // Enforce sequential mode on <=3GB RAM devices
            else -> configuredCap.coerceIn(1, 2)
        }

        val policyMsg = when {
            resolvedThermal == ThermalState.CRITICAL -> "CRITICAL thermal state — emergency safety pause"
            resolvedThermal == ThermalState.HOT -> "Device HOT — sequential low-power mode active"
            resolvedThermal == ThermalState.RECOVERY -> "Thermal RECOVERY — gradual resume"
            isLowRamMeasured -> "Low RAM (${availRamMb}MB free) — new agents gated"
            !allowLowBat && !isCharging && batteryPct < batFloor -> "Battery ${batteryPct}% (< ${batFloor}%) — conserving power"
            allowLowBat && !isCharging && batteryPct < batFloor -> "Battery ${batteryPct}% · 1% Persistence Override ON"
            freeStorageMb < 500L -> "Low storage (${freeStorageMb}MB free) — cleanup advised"
            else -> "Healthy (${availRamMb}MB RAM free · $transport · cap $effectiveCap)"
        }

        val snapshot = DeviceResourceState(
            totalRamMb = totalRamMb,
            availableRamMb = availRamMb,
            isLowRamSystem = memInfo.lowMemory || totalRamMb <= 3500L,
            appHeapUsedMb = appHeapUsedMb,
            appHeapMaxMb = appHeapMaxMb,
            cpuLoadPercent = cpuLoadPct,
            thermalState = resolvedThermal,
            batteryPercent = batteryPct,
            batteryTempC = batteryTempC,
            isCharging = isCharging,
            freeStorageMb = freeStorageMb,
            totalStorageMb = totalStorageMb,
            isNetworkOnline = isOnline,
            networkTransport = transport,
            backgroundWorkerStatus = bgStatus.workerStatus,
            cloudConnected = cloudConnected,
            lowBatteryOverrideEnabled = allowLowBat,
            concurrencyCap = effectiveCap,
            policyMessage = policyMsg
        )
        _state.value = snapshot

        telemetryDao.insertSnapshot(
            ResourceSnapshotEntity(
                id = UUID.randomUUID().toString(),
                availableRamMb = availRamMb,
                appHeapMb = appHeapUsedMb,
                thermalState = resolvedThermal.name,
                batteryPercent = batteryPct,
                batteryTempC = batteryTempC,
                isCharging = isCharging,
                freeStorageMb = freeStorageMb
            )
        )
        snapshot
    }

    private fun estimateCpuLoadPercent(cores: Int): Int {
        val nowWall = android.os.SystemClock.elapsedRealtime()
        val nowCpu = android.os.Process.getElapsedCpuTime()
        val wallDelta = (nowWall - lastWallTimeMs).coerceAtLeast(1L)
        val cpuDelta = (nowCpu - lastCpuTimeMs).coerceAtLeast(0L)
        lastWallTimeMs = nowWall
        lastCpuTimeMs = nowCpu
        val processPct = ((cpuDelta.toFloat() / (wallDelta * cores)) * 100f).toInt()
        if (processPct > 0) return processPct.coerceIn(1, 100)
        val loadAvg = runCatching {
            File("/proc/loadavg").takeIf { it.exists() }?.readText()?.trim()?.split(" ")?.firstOrNull()?.toFloatOrNull()
        }.getOrNull()
        return if (loadAvg != null) ((loadAvg / cores) * 100f).toInt().coerceIn(1, 100) else 0
    }

    private fun readHardwareThermalState(batteryTempC: Float): ThermalState {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null) {
                return when (pm.currentThermalStatus) {
                    PowerManager.THERMAL_STATUS_NONE,
                    PowerManager.THERMAL_STATUS_LIGHT -> ThermalState.NORMAL
                    PowerManager.THERMAL_STATUS_MODERATE -> ThermalState.WARM
                    PowerManager.THERMAL_STATUS_SEVERE -> ThermalState.HOT
                    PowerManager.THERMAL_STATUS_CRITICAL,
                    PowerManager.THERMAL_STATUS_EMERGENCY,
                    PowerManager.THERMAL_STATUS_SHUTDOWN -> ThermalState.CRITICAL
                    else -> ThermalState.NORMAL
                }
            }
        }
        return when {
            batteryTempC >= 45f -> ThermalState.CRITICAL
            batteryTempC >= 41f -> ThermalState.HOT
            batteryTempC >= 37f -> ThermalState.WARM
            else -> ThermalState.NORMAL
        }
    }

    suspend fun canScheduleAgent(currentlyRunning: Int): ScheduleDecision {
        val current = refreshTelemetry()
        return when {
            current.thermalState == ThermalState.CRITICAL || current.thermalState == ThermalState.HOT ->
                ScheduleDecision(false, "Thermal protection (${current.thermalState.label}, ${current.batteryTempC}°C)")
            current.concurrencyCap == 0 ->
                ScheduleDecision(false, current.policyMessage)
            currentlyRunning >= current.concurrencyCap ->
                ScheduleDecision(false, "Concurrency cap reached ($currentlyRunning/${current.concurrencyCap}) for 3GB RAM safety")
            else -> ScheduleDecision(true, "Resources OK")
        }
    }
}

class StorageGuardian(
    private val context: Context,
    private val telemetryDao: MemoryAndTelemetryDao
) {
    suspend fun inspectStorage(): StorageBreakdown = withContext(Dispatchers.IO) {
        val projectsDir = File(context.filesDir, "projects")
        val logsDir = File(context.filesDir, "logs")
        val tempDir = File(context.filesDir, "temp")
        val skillsDir = File(context.filesDir, "skills")
        val backupsDir = File(context.filesDir, "backups")
        val dbFile = context.getDatabasePath("devos_workstation.db")

        val stat = StatFs(context.filesDir.absolutePath)
        val duplicateCount = countDuplicateFiles(projectsDir)

        StorageBreakdown(
            projectsBytes = dirSize(projectsDir),
            cacheBytes = dirSize(context.cacheDir),
            logsBytes = dirSize(logsDir),
            tempBytes = dirSize(tempDir),
            skillsBytes = dirSize(skillsDir),
            databaseBytes = if (dbFile.exists()) dbFile.length() else 0L,
            backupsBytes = dirSize(backupsDir),
            freeInternalBytes = stat.availableBytes,
            duplicateFilesCount = duplicateCount
        )
    }

    suspend fun cleanCachesAndTemp(): Long = withContext(Dispatchers.IO) {
        val before = dirSize(context.cacheDir) + dirSize(File(context.filesDir, "temp"))
        context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
        File(context.filesDir, "temp").deleteRecursively()
        val cutoff = System.currentTimeMillis() - (7L * 24 * 60 * 60 * 1000)
        telemetryDao.pruneOldLogs(cutoff)
        telemetryDao.pruneOldSnapshots(cutoff)
        val after = dirSize(context.cacheDir) + dirSize(File(context.filesDir, "temp"))
        (before - after).coerceAtLeast(0L)
    }

    suspend fun rotateLogs(): Int = withContext(Dispatchers.IO) {
        val cutoff = System.currentTimeMillis() - (24L * 60 * 60 * 1000)
        telemetryDao.pruneOldLogs(cutoff)
        val logsDir = File(context.filesDir, "logs")
        var removed = 0
        logsDir.listFiles()?.sortedBy { it.lastModified() }?.dropLast(3)?.forEach {
            if (it.delete()) removed++
        }
        removed
    }

    private fun dirSize(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun countDuplicateFiles(dir: File): Int {
        if (!dir.exists()) return 0
        val seen = mutableSetOf<String>()
        var dupes = 0
        dir.walkTopDown().filter { it.isFile && it.length() in 1..2_000_000 }.take(250).forEach { f ->
            val hash = runCatching {
                MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
            }.getOrNull() ?: return@forEach
            if (!seen.add(hash)) dupes++
        }
        return dupes
    }
}
