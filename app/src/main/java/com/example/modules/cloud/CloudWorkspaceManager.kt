package com.example.modules.cloud

import com.example.modules.core.database.CloudDao
import com.example.modules.core.database.CloudExecutionLogEntity
import com.example.modules.core.database.CloudWorkspaceEntity
import com.example.modules.core.database.ProjectEntity
import com.example.modules.security.KeystoreCryptoManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.UUID

data class CloudExecResult(
    val success: Boolean,
    val exitCode: Int,
    val output: String,
    val artifactUrl: String? = null,
    val durationMs: Long = 0L
)

class CloudWorkspaceManager(
    private val cloudDao: CloudDao,
    private val httpClient: OkHttpClient,
    private val cryptoManager: KeystoreCryptoManager
) {
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    fun observeWorkspaces(): Flow<List<CloudWorkspaceEntity>> = cloudDao.observeWorkspaces()
    fun observeExecutionLogs(): Flow<List<CloudExecutionLogEntity>> = cloudDao.observeLogs()

    suspend fun getPrimaryWorkspace(): CloudWorkspaceEntity? =
        cloudDao.getWorkspacesOnce().firstOrNull { it.isConnected } ?: cloudDao.getWorkspacesOnce().firstOrNull()

    suspend fun saveWorkspaceProfile(
        existingId: String?,
        name: String,
        serverUrl: String,
        rawAuthToken: String,
        workspaceId: String,
        containerImage: String = "ubuntu-dev:24.04",
        rawEnvVarsJson: String = "{}"
    ): CloudWorkspaceEntity {
        val cleanUrl = serverUrl.trim().trimEnd('/')
        validateServerUrl(cleanUrl)

        val id = existingId ?: ("cloud_" + UUID.randomUUID().toString().take(8))
        val existing = existingId?.let { cloudDao.getWorkspace(it) }
        val encryptedToken = if (rawAuthToken.isNotBlank()) cryptoManager.encrypt(rawAuthToken.trim())
        else existing?.encryptedAuthToken.orEmpty()
        val tokenPreview = if (rawAuthToken.isNotBlank()) cryptoManager.maskKey(rawAuthToken.trim())
        else existing?.tokenPreview.orEmpty()

        val encryptedEnv = if (rawEnvVarsJson.isNotBlank() && rawEnvVarsJson.trim() != "{}") {
            cryptoManager.encrypt(rawEnvVarsJson.trim())
        } else {
            existing?.envVarsEncryptedJson ?: "{}"
        }

        val entity = CloudWorkspaceEntity(
            id = id,
            name = name.trim().ifBlank { "Cloud Container" },
            serverUrl = cleanUrl,
            encryptedAuthToken = encryptedToken,
            tokenPreview = tokenPreview,
            workspaceId = workspaceId.trim().ifBlank { "default" },
            containerImage = containerImage.trim().ifBlank { "ubuntu-dev:24.04" },
            envVarsEncryptedJson = encryptedEnv,
            isConnected = existing?.isConnected ?: false,
            lastLatencyMs = existing?.lastLatencyMs ?: 0L,
            lastSyncAt = existing?.lastSyncAt,
            lastError = existing?.lastError
        )
        cloudDao.upsertWorkspace(entity)
        return entity
    }

    suspend fun deleteWorkspace(id: String) = cloudDao.deleteWorkspace(id)

    suspend fun testConnection(workspace: CloudWorkspaceEntity): CloudExecResult = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            validateServerUrl(workspace.serverUrl)
            val token = decryptToken(workspace)
            val req = Request.Builder()
                .url("${workspace.serverUrl.trimEnd('/')}/api/health")
                .apply { if (token.isNotBlank()) header("Authorization", "Bearer $token") }
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val elapsed = System.currentTimeMillis() - start
                val body = resp.body?.string()?.take(500).orEmpty()
                val ok = resp.isSuccessful
                cloudDao.upsertWorkspace(
                    workspace.copy(
                        isConnected = ok,
                        lastLatencyMs = elapsed,
                        lastError = if (ok) null else "HTTP ${resp.code}: $body"
                    )
                )
                CloudExecResult(
                    success = ok,
                    exitCode = if (ok) 0 else resp.code,
                    output = if (ok) "Connected to ${workspace.name} in ${elapsed}ms\n$body" else "HTTP ${resp.code}: $body",
                    durationMs = elapsed
                )
            }
        } catch (t: Throwable) {
            val elapsed = System.currentTimeMillis() - start
            val err = t.message ?: "Connection failed"
            cloudDao.upsertWorkspace(
                workspace.copy(isConnected = false, lastLatencyMs = elapsed, lastError = err)
            )
            CloudExecResult(false, -1, err, durationMs = elapsed)
        }
    }

    suspend fun syncProjectFiles(workspace: CloudWorkspaceEntity, project: ProjectEntity): CloudExecResult =
        withContext(Dispatchers.IO) {
            val start = System.currentTimeMillis()
            val root = File(project.rootPath)
            if (!root.exists()) {
                return@withContext CloudExecResult(false, -1, "Local project root does not exist.")
            }
            val filesPayload = JSONArray()
            var count = 0
            root.walkTopDown()
                .filter {
                    it.isFile &&
                        !it.path.contains(".devos-git") &&
                        !it.path.contains("${File.separator}builds${File.separator}") &&
                        !it.name.endsWith(".env") &&
                        it.length() < 512_000
                }
                .take(150)
                .forEach { f ->
                    filesPayload.put(JSONObject().apply {
                        put("path", f.relativeTo(root).path.replace(File.separatorChar, '/'))
                        put("content", runCatching { f.readText() }.getOrDefault(""))
                    })
                    count++
                }

            val payload = JSONObject().apply {
                put("projectId", project.id)
                put("projectName", project.name)
                put("primaryLanguage", project.primaryLanguage)
                put("containerImage", workspace.containerImage)
                put("files", filesPayload)
            }
            val res = postJson(
                workspace = workspace,
                path = "/api/workspaces/${workspace.workspaceId}/files/sync",
                payload = payload,
                operation = "SYNC",
                commandOrPath = "sync $count files (${project.name})",
                projectId = project.id
            )
            if (res.success) {
                cloudDao.upsertWorkspace(workspace.copy(isConnected = true, lastSyncAt = System.currentTimeMillis(), lastError = null))
            }
            res.copy(durationMs = System.currentTimeMillis() - start)
        }

    suspend fun listRemoteFiles(workspace: CloudWorkspaceEntity, projectId: String? = null): CloudExecResult =
        withContext(Dispatchers.IO) {
            getJson(
                workspace = workspace,
                path = "/api/workspaces/${workspace.workspaceId}/files",
                operation = "SYNC",
                commandOrPath = "list remote files",
                projectId = projectId
            )
        }

    suspend fun executeRemoteCommand(
        workspace: CloudWorkspaceEntity,
        projectId: String?,
        command: String,
        operation: String = "EXEC"
    ): CloudExecResult = withContext(Dispatchers.IO) {
        val envJson = decryptEnvVars(workspace)
        val payload = JSONObject().apply {
            put("command", command)
            put("projectId", projectId.orEmpty())
            put("env", envJson)
        }
        postJson(
            workspace = workspace,
            path = "/api/workspaces/${workspace.workspaceId}/exec",
            payload = payload,
            operation = operation,
            commandOrPath = command,
            projectId = projectId
        )
    }

    suspend fun triggerRemoteBuild(
        workspace: CloudWorkspaceEntity,
        projectId: String?,
        buildCommand: String = "./gradlew assembleDebug"
    ): CloudExecResult = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("command", buildCommand)
            put("projectId", projectId.orEmpty())
            put("env", decryptEnvVars(workspace))
        }
        postJson(
            workspace = workspace,
            path = "/api/workspaces/${workspace.workspaceId}/build",
            payload = payload,
            operation = "BUILD",
            commandOrPath = buildCommand,
            projectId = projectId
        )
    }

    suspend fun triggerRemoteTests(
        workspace: CloudWorkspaceEntity,
        projectId: String?,
        testCommand: String = "./gradlew testDebugUnitTest"
    ): CloudExecResult = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("command", testCommand)
            put("projectId", projectId.orEmpty())
            put("env", decryptEnvVars(workspace))
        }
        postJson(
            workspace = workspace,
            path = "/api/workspaces/${workspace.workspaceId}/test",
            payload = payload,
            operation = "TEST",
            commandOrPath = testCommand,
            projectId = projectId
        )
    }

    suspend fun gitSync(workspace: CloudWorkspaceEntity, projectId: String?, action: String = "status"): CloudExecResult =
        withContext(Dispatchers.IO) {
            val payload = JSONObject().apply {
                put("action", action)
                put("projectId", projectId.orEmpty())
            }
            postJson(
                workspace = workspace,
                path = "/api/workspaces/${workspace.workspaceId}/git",
                payload = payload,
                operation = "GIT",
                commandOrPath = "git $action",
                projectId = projectId
            )
        }

    suspend fun fetchLogsAndArtifacts(workspace: CloudWorkspaceEntity, projectId: String? = null): CloudExecResult =
        withContext(Dispatchers.IO) {
            getJson(
                workspace = workspace,
                path = "/api/workspaces/${workspace.workspaceId}/logs",
                operation = "ARTIFACT",
                commandOrPath = "fetch logs & artifacts",
                projectId = projectId
            )
        }

    private suspend fun postJson(
        workspace: CloudWorkspaceEntity,
        path: String,
        payload: JSONObject,
        operation: String,
        commandOrPath: String,
        projectId: String?
    ): CloudExecResult {
        val start = System.currentTimeMillis()
        return try {
            validateServerUrl(workspace.serverUrl)
            val token = decryptToken(workspace)
            val url = "${workspace.serverUrl.trimEnd('/')}$path"
            val req = Request.Builder()
                .url(url)
                .apply { if (token.isNotBlank()) header("Authorization", "Bearer $token") }
                .post(payload.toString().toRequestBody(jsonType))
                .build()

            httpClient.newCall(req).execute().use { resp ->
                val elapsed = System.currentTimeMillis() - start
                val raw = resp.body?.string().orEmpty()
                val parsed = runCatching { JSONObject(raw) }.getOrNull()
                val exitCode = parsed?.optInt("exitCode", if (resp.isSuccessful) 0 else resp.code)
                    ?: if (resp.isSuccessful) 0 else resp.code
                val out = parsed?.optString("output").orEmpty()
                    .ifBlank { parsed?.optString("logs").orEmpty() }
                    .ifBlank { parsed?.optString("message").orEmpty() }
                    .ifBlank { raw.take(4000) }
                val artifactUrl = parsed?.optString("artifactUrl")?.takeIf { it.isNotBlank() }
                val ok = resp.isSuccessful && exitCode == 0

                cloudDao.insertLog(
                    CloudExecutionLogEntity(
                        id = UUID.randomUUID().toString(),
                        workspaceId = workspace.id,
                        projectId = projectId,
                        operation = operation,
                        commandOrPath = commandOrPath,
                        exitCode = exitCode,
                        outputLog = out.take(6000),
                        artifactUrl = artifactUrl,
                        durationMs = elapsed,
                        status = if (ok) "SUCCESS" else "ERROR"
                    )
                )
                cloudDao.upsertWorkspace(
                    workspace.copy(
                        isConnected = resp.isSuccessful,
                        lastLatencyMs = elapsed,
                        lastError = if (ok) null else out.take(200)
                    )
                )
                CloudExecResult(ok, exitCode, out, artifactUrl, elapsed)
            }
        } catch (t: Throwable) {
            val elapsed = System.currentTimeMillis() - start
            val err = t.message ?: "Cloud request failed"
            cloudDao.insertLog(
                CloudExecutionLogEntity(
                    id = UUID.randomUUID().toString(),
                    workspaceId = workspace.id,
                    projectId = projectId,
                    operation = operation,
                    commandOrPath = commandOrPath,
                    exitCode = -1,
                    outputLog = err,
                    durationMs = elapsed,
                    status = "ERROR"
                )
            )
            cloudDao.upsertWorkspace(workspace.copy(isConnected = false, lastError = err))
            CloudExecResult(false, -1, err, durationMs = elapsed)
        }
    }

    private suspend fun getJson(
        workspace: CloudWorkspaceEntity,
        path: String,
        operation: String,
        commandOrPath: String,
        projectId: String?
    ): CloudExecResult {
        val start = System.currentTimeMillis()
        return try {
            validateServerUrl(workspace.serverUrl)
            val token = decryptToken(workspace)
            val url = "${workspace.serverUrl.trimEnd('/')}$path"
            val req = Request.Builder()
                .url(url)
                .apply { if (token.isNotBlank()) header("Authorization", "Bearer $token") }
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val elapsed = System.currentTimeMillis() - start
                val raw = resp.body?.string()?.take(6000).orEmpty()
                val ok = resp.isSuccessful
                cloudDao.insertLog(
                    CloudExecutionLogEntity(
                        id = UUID.randomUUID().toString(),
                        workspaceId = workspace.id,
                        projectId = projectId,
                        operation = operation,
                        commandOrPath = commandOrPath,
                        exitCode = if (ok) 0 else resp.code,
                        outputLog = raw,
                        durationMs = elapsed,
                        status = if (ok) "SUCCESS" else "ERROR"
                    )
                )
                CloudExecResult(ok, if (ok) 0 else resp.code, raw, durationMs = elapsed)
            }
        } catch (t: Throwable) {
            CloudExecResult(false, -1, t.message ?: "Request failed", durationMs = System.currentTimeMillis() - start)
        }
    }

    private fun decryptToken(workspace: CloudWorkspaceEntity): String =
        if (workspace.encryptedAuthToken.isBlank()) "" else cryptoManager.decrypt(workspace.encryptedAuthToken)

    private fun decryptEnvVars(workspace: CloudWorkspaceEntity): JSONObject {
        val raw = workspace.envVarsEncryptedJson
        if (raw.isBlank() || raw == "{}") return JSONObject()
        val decrypted = if (raw.trimStart().startsWith("{")) raw else cryptoManager.decrypt(raw)
        return runCatching { JSONObject(decrypted) }.getOrElse { JSONObject() }
    }

    private fun validateServerUrl(url: String) {
        val uri = URI(url)
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        val isLocal = host == "127.0.0.1" || host == "localhost" || host == "10.0.2.2"
        require(scheme == "https" || (scheme == "http" && isLocal)) {
            "Cloud server URL must use https:// (or http:// for localhost/127.0.0.1/10.0.2.2)."
        }
    }
}
