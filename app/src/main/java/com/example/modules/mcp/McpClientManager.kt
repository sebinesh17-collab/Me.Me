package com.example.modules.mcp

import com.example.modules.core.database.ExtensionDao
import com.example.modules.core.database.MCPServerEntity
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
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

data class McpToolInfo(
    val name: String,
    val description: String,
    val inputSchemaJson: String
)

data class McpResourceInfo(
    val uri: String,
    val name: String,
    val mimeType: String
)

class McpClientManager(
    private val extensionDao: ExtensionDao,
    private val httpClient: OkHttpClient,
    private val cryptoManager: KeystoreCryptoManager
) {
    private val rpcCounter = AtomicInteger(1)
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    fun observeServers(): Flow<List<MCPServerEntity>> = extensionDao.observeMcpServers()

    suspend fun registerServer(
        name: String,
        endpointUrl: String,
        transport: String = "JSON_RPC_HTTP",
        authHeader: String = ""
    ): MCPServerEntity {
        val server = MCPServerEntity(
            id = "mcp_" + UUID.randomUUID().toString().take(8),
            name = name.trim(),
            transport = transport,
            endpointUrl = endpointUrl.trim(),
            encryptedAuthHeader = if (authHeader.isNotBlank()) cryptoManager.encrypt(authHeader) else "",
            connectionStatus = "DISCONNECTED"
        )
        extensionDao.upsertMcpServer(server)
        return server
    }

    suspend fun connectAndNegotiate(server: MCPServerEntity): Result<MCPServerEntity> = withContext(Dispatchers.IO) {
        if (!server.endpointUrl.startsWith("http://") && !server.endpointUrl.startsWith("https://")) {
            val failed = server.copy(
                connectionStatus = "ERROR",
                lastError = "Unsupported transport URL. Use http(s):// JSON-RPC MCP endpoint."
            )
            extensionDao.upsertMcpServer(failed)
            return@withContext Result.failure(IllegalArgumentException(failed.lastError))
        }

        extensionDao.upsertMcpServer(server.copy(connectionStatus = "CONNECTING", lastError = null))

        val initParams = JSONObject().apply {
            put("protocolVersion", "2024-11-05")
            put("capabilities", JSONObject().apply {
                put("roots", JSONObject().put("listChanged", false))
            })
            put("clientInfo", JSONObject().apply {
                put("name", "DevOS-Android")
                put("version", "1.0.0")
            })
        }

        val initResp = sendJsonRpc(server, "initialize", initParams)
        if (initResp.isFailure) {
            val err = initResp.exceptionOrNull()?.message ?: "Handshake failed"
            val failed = server.copy(connectionStatus = "ERROR", lastError = err)
            extensionDao.upsertMcpServer(failed)
            return@withContext Result.failure(IllegalStateException(err))
        }

        val capabilities = initResp.getOrThrow().optJSONObject("capabilities")?.toString() ?: "{}"

        // Discover tools, resources, and prompts if supported
        val toolsResp = sendJsonRpc(server, "tools/list", JSONObject())
        val toolsArr = toolsResp.getOrNull()?.optJSONArray("tools")?.toString() ?: "[]"

        val resourcesResp = sendJsonRpc(server, "resources/list", JSONObject())
        val resourcesArr = resourcesResp.getOrNull()?.optJSONArray("resources")?.toString() ?: "[]"

        val promptsResp = sendJsonRpc(server, "prompts/list", JSONObject())
        val promptsArr = promptsResp.getOrNull()?.optJSONArray("prompts")?.toString() ?: "[]"

        val connected = server.copy(
            connectionStatus = "CONNECTED",
            capabilitiesJson = capabilities,
            toolsJson = toolsArr,
            resourcesJson = resourcesArr,
            promptsJson = promptsArr,
            lastError = null,
            lastConnectedAt = System.currentTimeMillis()
        )
        extensionDao.upsertMcpServer(connected)
        Result.success(connected)
    }

    suspend fun callTool(
        server: MCPServerEntity,
        toolName: String,
        argumentsJson: String
    ): Result<String> = withContext(Dispatchers.IO) {
        if (server.connectionStatus != "CONNECTED") {
            return@withContext Result.failure(IllegalStateException("MCP server '${server.name}' is not connected."))
        }
        val params = JSONObject().apply {
            put("name", toolName)
            put("arguments", runCatching { JSONObject(argumentsJson) }.getOrElse { JSONObject() })
        }
        sendJsonRpc(server, "tools/call", params).map { it.toString(2) }
    }

    suspend fun readResource(server: MCPServerEntity, uri: String): Result<String> = withContext(Dispatchers.IO) {
        if (server.connectionStatus != "CONNECTED") {
            return@withContext Result.failure(IllegalStateException("MCP server '${server.name}' is not connected."))
        }
        sendJsonRpc(server, "resources/read", JSONObject().put("uri", uri)).map { it.toString(2) }
    }

    suspend fun deleteServer(serverId: String) = extensionDao.deleteMcpServer(serverId)

    fun parseTools(toolsJson: String): List<McpToolInfo> {
        return runCatching {
            val arr = JSONArray(toolsJson)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                McpToolInfo(
                    name = obj.optString("name"),
                    description = obj.optString("description"),
                    inputSchemaJson = obj.optJSONObject("inputSchema")?.toString() ?: "{}"
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun sendJsonRpc(server: MCPServerEntity, method: String, params: JSONObject): Result<JSONObject> {
        return try {
            val payload = JSONObject().apply {
                put("jsonrpc", "2.0")
                put("id", rpcCounter.getAndIncrement())
                put("method", method)
                put("params", params)
            }
            val builder = Request.Builder()
                .url(server.endpointUrl)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .post(payload.toString().toRequestBody(jsonMediaType))

            if (server.encryptedAuthHeader.isNotBlank()) {
                val auth = cryptoManager.decrypt(server.encryptedAuthHeader)
                if (auth.isNotBlank()) builder.header("Authorization", auth)
            }

            httpClient.newCall(builder.build()).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return Result.failure(IllegalStateException("HTTP ${response.code}: ${raw.take(200)}"))
                }
                val jsonText = if (raw.contains("data:")) {
                    raw.lines().firstOrNull { it.startsWith("data:") }?.removePrefix("data:")?.trim() ?: raw
                } else raw
                val obj = JSONObject(jsonText)
                if (obj.has("error")) {
                    val err = obj.optJSONObject("error")?.optString("message") ?: "JSON-RPC error"
                    Result.failure(IllegalStateException(err))
                } else {
                    Result.success(obj.optJSONObject("result") ?: JSONObject())
                }
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}
