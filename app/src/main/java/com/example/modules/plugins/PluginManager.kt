package com.example.modules.plugins

import com.example.modules.core.database.ExtensionDao
import com.example.modules.core.database.PluginEntity
import com.example.modules.core.database.PluginPermissionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class PluginPermissionType(val key: String, val label: String, val riskNote: String) {
    NETWORK("NETWORK", "Network Access", "Allows outbound HTTP requests"),
    FILE_READ("FILE_READ", "File Read", "Allows reading authorized workspace files"),
    FILE_WRITE("FILE_WRITE", "File Write", "Allows modifying workspace files (requires prompt)"),
    PROJECT("PROJECT", "Project Access", "Allows reading active project metadata"),
    TERMINAL("TERMINAL", "Terminal Access", "Allows proposing shell commands"),
    API("API", "API Access", "Allows invoking configured API endpoints"),
    AGENT("AGENT", "Agent Invocation", "Allows triggering subagent tasks"),
    WORKFLOW("WORKFLOW", "Workflow Invocation", "Allows triggering workflow runs")
}

data class ExtensionCompatibilityResult(
    val isCompatible: Boolean,
    val detectedType: String,
    val reasons: List<String>
)

object ExtensionCompatibilityValidator {
    const val APP_EXTENSION_API_VERSION = "1.0"

    fun validateManifestJson(rawJson: String): ExtensionCompatibilityResult {
        return try {
            val obj = Json.parseToJsonElement(rawJson).jsonObject
            val reasons = mutableListOf<String>()
            val name = obj["name"]?.jsonPrimitive?.content.orEmpty()
            val version = obj["version"]?.jsonPrimitive?.content.orEmpty()
            val minApp = obj["supportedAppVersion"]?.jsonPrimitive?.content ?: "1.0"
            val type = obj["extensionType"]?.jsonPrimitive?.content ?: "NATIVE_PLUGIN"
            if (name.isBlank()) reasons.add("Missing required 'name' field")
            if (version.isBlank()) reasons.add("Missing required 'version' field")
            if (minApp > APP_EXTENSION_API_VERSION) {
                reasons.add("Requires app extension API $minApp (current $APP_EXTENSION_API_VERSION)")
            }
            ExtensionCompatibilityResult(
                isCompatible = reasons.isEmpty(),
                detectedType = type,
                reasons = reasons
            )
        } catch (t: Throwable) {
            ExtensionCompatibilityResult(false, "UNKNOWN", listOf("Invalid JSON manifest: ${t.message}"))
        }
    }
}

class PluginManager(
    private val extensionDao: ExtensionDao,
    private val httpClient: OkHttpClient
) {
    fun observePlugins(): Flow<List<PluginEntity>> = extensionDao.observePlugins()
    fun observePermissions(pluginId: String): Flow<List<PluginPermissionEntity>> =
        extensionDao.observePluginPermissions(pluginId)

    suspend fun installPluginFromManifestJson(rawJson: String): Result<PluginEntity> {
        val validation = ExtensionCompatibilityValidator.validateManifestJson(rawJson)
        if (!validation.isCompatible) {
            return Result.failure(IllegalArgumentException(validation.reasons.joinToString("; ")))
        }
        val obj = JSONObject(rawJson)
        val pluginId = obj.optString("id").ifBlank { "plugin_" + UUID.randomUUID().toString().take(8) }
        val plugin = PluginEntity(
            id = pluginId,
            name = obj.getString("name"),
            version = obj.getString("version"),
            author = obj.optString("author", "Owner"),
            description = obj.optString("description", "Custom plugin integration"),
            sourceType = obj.optString("sourceType", "LOCAL"),
            endpointOrUri = obj.optString("endpoint", ""),
            capabilitiesJson = obj.optJSONArray("capabilities")?.toString() ?: "[\"TOOLS\"]",
            configJson = obj.optJSONObject("config")?.toString() ?: "{}",
            isEnabled = false // Never auto-enable untrusted plugins without permission review
        )
        extensionDao.upsertPlugin(plugin)

        val requestedPerms = obj.optJSONArray("permissions") ?: JSONArray()
        val permEntities = mutableListOf<PluginPermissionEntity>()
        for (i in 0 until requestedPerms.length()) {
            val pKey = requestedPerms.optString(i)
            if (pKey.isNotBlank()) {
                permEntities.add(
                    PluginPermissionEntity(
                        id = "${pluginId}_$pKey",
                        pluginId = pluginId,
                        permissionKey = pKey,
                        isGranted = false // Least-privilege default: denied until owner grants
                    )
                )
            }
        }
        if (permEntities.isNotEmpty()) extensionDao.upsertPermissions(permEntities)
        return Result.success(plugin)
    }

    suspend fun togglePermission(permission: PluginPermissionEntity) {
        val next = !permission.isGranted
        extensionDao.upsertPermissions(
            listOf(
                permission.copy(
                    isGranted = next,
                    grantedAt = if (next) System.currentTimeMillis() else null
                )
            )
        )
    }

    suspend fun togglePlugin(plugin: PluginEntity) {
        extensionDao.upsertPlugin(plugin.copy(isEnabled = !plugin.isEnabled))
    }

    suspend fun testPluginConnection(plugin: PluginEntity): String = withContext(Dispatchers.IO) {
        val url = plugin.endpointOrUri.trim()
        if (url.isBlank() || (!url.startsWith("http://") && !url.startsWith("https://"))) {
            val msg = "Local/manifest plugin ready (no remote HTTP health URL)"
            extensionDao.upsertPlugin(plugin.copy(lastTestResult = msg))
            return@withContext msg
        }
        try {
            val req = Request.Builder().url(url).get().build()
            val msg = httpClient.newCall(req).execute().use { resp ->
                "HTTP ${resp.code} ${if (resp.isSuccessful) "OK" else "Error"}"
            }
            extensionDao.upsertPlugin(plugin.copy(lastTestResult = msg))
            msg
        } catch (t: Throwable) {
            val msg = "Connection error: ${t.message}"
            extensionDao.upsertPlugin(plugin.copy(lastTestResult = msg))
            msg
        }
    }

    suspend fun removePlugin(pluginId: String) = extensionDao.deletePlugin(pluginId)
}
