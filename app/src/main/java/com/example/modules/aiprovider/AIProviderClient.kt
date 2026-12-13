package com.example.modules.aiprovider

import com.example.modules.core.database.AIModelEntity
import com.example.modules.core.database.AIProviderEntity
import com.example.modules.security.KeystoreCryptoManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

enum class ProviderType(val label: String, val defaultBaseUrl: String) {
    OPENAI("OpenAI", "https://api.openai.com/v1"),
    ANTHROPIC("Anthropic Claude", "https://api.anthropic.com/v1"),
    GEMINI("Google Gemini", "https://generativelanguage.googleapis.com/v1beta"),
    NVIDIA("NVIDIA NIM", "https://integrate.api.nvidia.com/v1"),
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1"),
    CUSTOM("Custom OpenAI-Compatible", "http://localhost:8080/v1")
}

data class ChatPromptMessage(
    val role: String, // system, user, assistant
    val content: String,
    val imageBase64List: List<String> = emptyList()
)

sealed class StreamChunk {
    data class Delta(val text: String) : StreamChunk()
    data class Completed(
        val fullText: String,
        val promptTokens: Int,
        val completionTokens: Int,
        val latencyMs: Long,
        val rateLimitRemaining: Int?
    ) : StreamChunk()
    data class Error(val message: String, val httpCode: Int? = null) : StreamChunk()
}

data class ConnectionTestResult(
    val success: Boolean,
    val latencyMs: Long,
    val statusCode: Int?,
    val message: String
)

class AIProviderClient(
    private val baseHttpClient: OkHttpClient,
    private val cryptoManager: KeystoreCryptoManager
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    fun defaultModelsForProvider(providerId: String, type: ProviderType): List<AIModelEntity> {
        return when (type) {
            ProviderType.OPENAI -> listOf(
                AIModelEntity("${providerId}_gpt4o", providerId, "gpt-4o", "GPT-4o", 128000, 4096, true, true, true, 0.0025, 0.01, "BALANCED"),
                AIModelEntity("${providerId}_gpt4omini", providerId, "gpt-4o-mini", "GPT-4o Mini", 128000, 4096, true, true, true, 0.00015, 0.0006, "FAST"),
                AIModelEntity("${providerId}_o3mini", providerId, "o3-mini", "o3-mini", 200000, 16384, false, true, true, 0.0011, 0.0044, "CODING")
            )
            ProviderType.ANTHROPIC -> listOf(
                AIModelEntity("${providerId}_sonnet", providerId, "claude-3-7-sonnet-latest", "Claude 3.7 Sonnet", 200000, 8192, true, true, true, 0.003, 0.015, "CODING"),
                AIModelEntity("${providerId}_haiku", providerId, "claude-3-5-haiku-latest", "Claude 3.5 Haiku", 200000, 8192, true, true, true, 0.0008, 0.004, "FAST")
            )
            ProviderType.GEMINI -> listOf(
                AIModelEntity("${providerId}_gem25flash", providerId, "gemini-2.5-flash", "Gemini 2.5 Flash", 1048576, 8192, true, true, true, 0.00015, 0.0006, "FAST"),
                AIModelEntity("${providerId}_gem25pro", providerId, "gemini-2.5-pro", "Gemini 2.5 Pro", 1048576, 8192, true, true, true, 0.00125, 0.005, "REASONING")
            )
            ProviderType.NVIDIA -> listOf(
                AIModelEntity("${providerId}_llama33", providerId, "meta/llama-3.3-70b-instruct", "Llama 3.3 70B (NIM)", 128000, 4096, false, true, true, 0.0, 0.0, "CODING"),
                AIModelEntity("${providerId}_deepseek", providerId, "deepseek-ai/deepseek-r1", "DeepSeek R1 (NIM)", 64000, 4096, false, false, true, 0.0, 0.0, "REASONING")
            )
            ProviderType.OPENROUTER -> listOf(
                AIModelEntity("${providerId}_or_qwen", providerId, "qwen/qwen-2.5-coder-32b-instruct", "Qwen 2.5 Coder 32B", 32768, 4096, false, true, true, 0.0002, 0.0002, "CODING"),
                AIModelEntity("${providerId}_or_claude", providerId, "anthropic/claude-3.7-sonnet", "Claude 3.7 Sonnet (OR)", 200000, 8192, true, true, true, 0.003, 0.015, "BALANCED")
            )
            ProviderType.CUSTOM -> listOf(
                AIModelEntity("${providerId}_custom_default", providerId, "default-model", "Custom Endpoint Model", 32768, 2048, false, true, true, 0.0, 0.0, "BALANCED")
            )
        }
    }

    suspend fun testConnection(provider: AIProviderEntity): ConnectionTestResult = withContext(Dispatchers.IO) {
        val apiKey = cryptoManager.decrypt(provider.encryptedApiKey)
        if (apiKey.isBlank() && provider.providerType != ProviderType.CUSTOM.name) {
            return@withContext ConnectionTestResult(false, 0L, null, "API key is missing or could not be decrypted.")
        }
        val cleanBase = provider.baseUrl.trimEnd('/')
        val client = baseHttpClient.newBuilder()
            .connectTimeout(provider.timeoutSeconds.toLong().coerceIn(5, 120), TimeUnit.SECONDS)
            .readTimeout(provider.timeoutSeconds.toLong().coerceIn(5, 120), TimeUnit.SECONDS)
            .build()

        val start = System.currentTimeMillis()
        try {
            val request = when (provider.providerType) {
                ProviderType.GEMINI.name -> {
                    Request.Builder()
                        .url("$cleanBase/models?key=$apiKey")
                        .get()
                        .build()
                }
                ProviderType.ANTHROPIC.name -> {
                    Request.Builder()
                        .url("$cleanBase/models")
                        .header("x-api-key", apiKey)
                        .header("anthropic-version", "2023-06-01")
                        .get()
                        .build()
                }
                else -> {
                    val builder = Request.Builder().url("$cleanBase/models").get()
                    if (apiKey.isNotBlank()) builder.header("Authorization", "Bearer $apiKey")
                    builder.build()
                }
            }
            client.newCall(request).execute().use { response ->
                val elapsed = System.currentTimeMillis() - start
                if (response.isSuccessful) {
                    ConnectionTestResult(true, elapsed, response.code, "Connected (${response.code}) in ${elapsed}ms")
                } else {
                    val bodySnippet = response.body?.string()?.take(240).orEmpty()
                    ConnectionTestResult(false, elapsed, response.code, "HTTP ${response.code}: $bodySnippet")
                }
            }
        } catch (t: Throwable) {
            val elapsed = System.currentTimeMillis() - start
            ConnectionTestResult(false, elapsed, null, t.message ?: "Network connection failed")
        }
    }

    fun streamCompletion(
        provider: AIProviderEntity,
        model: AIModelEntity,
        messages: List<ChatPromptMessage>,
        maxTokens: Int = model.maxOutputTokens.coerceAtMost(provider.defaultMaxTokens),
        temperature: Double = 0.3
    ): Flow<StreamChunk> = flow {
        val apiKey = cryptoManager.decrypt(provider.encryptedApiKey)
        if (apiKey.isBlank() && provider.providerType != ProviderType.CUSTOM.name) {
            emit(StreamChunk.Error("Missing API key for ${provider.name}. Configure it in Providers."))
            return@flow
        }

        val client = baseHttpClient.newBuilder()
            .connectTimeout(provider.timeoutSeconds.toLong().coerceIn(10, 180), TimeUnit.SECONDS)
            .readTimeout(provider.timeoutSeconds.toLong().coerceIn(15, 240), TimeUnit.SECONDS)
            .build()

        var attempt = 0
        val maxAttempts = (provider.maxRetries + 1).coerceIn(1, 4)
        var lastError: StreamChunk.Error? = null

        while (attempt < maxAttempts) {
            attempt++
            val start = System.currentTimeMillis()
            val request = buildRequest(provider, model, apiKey, messages, maxTokens, temperature)
            try {
                client.newCall(request).execute().use { response ->
                    val rateRemaining = response.header("x-ratelimit-remaining-requests")?.toIntOrNull()
                    if (!response.isSuccessful) {
                        val errBody = response.body?.string()?.take(400).orEmpty()
                        val err = StreamChunk.Error("HTTP ${response.code} from ${provider.name}: $errBody", response.code)
                        if (response.code in listOf(429, 502, 503, 504) && attempt < maxAttempts) {
                            lastError = err
                            delay(600L * attempt)
                            return@use
                        }
                        emit(err)
                        return@flow
                    }

                    val body = response.body ?: run {
                        emit(StreamChunk.Error("Empty response body from ${provider.name}"))
                        return@flow
                    }

                    val accumulated = StringBuilder()
                    var promptTokens = estimateTokens(messages.sumOf { it.content.length })
                    var completionTokens = 0

                    if (!provider.supportsStreaming || !model.supportsStreaming) {
                        val raw = body.string()
                        val parsed = parseNonStreaming(provider.providerType, raw)
                        accumulated.append(parsed.first)
                        if (parsed.second > 0) promptTokens = parsed.second
                        completionTokens = if (parsed.third > 0) parsed.third else estimateTokens(accumulated.length)
                        emit(StreamChunk.Delta(accumulated.toString()))
                    } else {
                        BufferedReader(InputStreamReader(body.byteStream())).use { reader ->
                            var line: String?
                            while (reader.readLine().also { line = it } != null) {
                                val rawLine = line?.trim().orEmpty()
                                if (rawLine.isEmpty() || rawLine.startsWith(":")) continue
                                if (rawLine == "data: [DONE]") break
                                val payload = if (rawLine.startsWith("data:")) {
                                    rawLine.removePrefix("data:").trim()
                                } else {
                                    rawLine
                                }
                                if (payload.isEmpty() || payload == "[DONE]") continue
                                val deltaResult = parseStreamDelta(provider.providerType, payload)
                                if (deltaResult.deltaText.isNotEmpty()) {
                                    accumulated.append(deltaResult.deltaText)
                                    emit(StreamChunk.Delta(deltaResult.deltaText))
                                }
                                if (deltaResult.promptTokens > 0) promptTokens = deltaResult.promptTokens
                                if (deltaResult.completionTokens > 0) completionTokens = deltaResult.completionTokens
                            }
                        }
                    }

                    if (completionTokens == 0) completionTokens = estimateTokens(accumulated.length)
                    val elapsed = System.currentTimeMillis() - start
                    emit(
                        StreamChunk.Completed(
                            fullText = accumulated.toString(),
                            promptTokens = promptTokens,
                            completionTokens = completionTokens,
                            latencyMs = elapsed,
                            rateLimitRemaining = rateRemaining
                        )
                    )
                    return@flow
                }
            } catch (t: Throwable) {
                val err = StreamChunk.Error(t.message ?: "Request failed")
                if (attempt < maxAttempts) {
                    lastError = err
                    delay(500L * attempt)
                } else {
                    emit(err)
                    return@flow
                }
            }
        }
        lastError?.let { emit(it) }
    }.flowOn(Dispatchers.IO)

    private fun buildRequest(
        provider: AIProviderEntity,
        model: AIModelEntity,
        apiKey: String,
        messages: List<ChatPromptMessage>,
        maxTokens: Int,
        temperature: Double
    ): Request {
        val cleanBase = provider.baseUrl.trimEnd('/')
        val streaming = provider.supportsStreaming && model.supportsStreaming
        return when (provider.providerType) {
            ProviderType.ANTHROPIC.name -> {
                val systemMsg = messages.filter { it.role == "system" }.joinToString("\n\n") { it.content }
                val chatArray = JSONArray()
                messages.filter { it.role != "system" }.forEach { msg ->
                    chatArray.put(JSONObject().apply {
                        put("role", if (msg.role == "assistant") "assistant" else "user")
                        put("content", msg.content)
                    })
                }
                val root = JSONObject().apply {
                    put("model", model.modelIdentifier)
                    put("max_tokens", maxTokens)
                    put("temperature", temperature)
                    put("stream", streaming)
                    if (systemMsg.isNotBlank()) put("system", systemMsg)
                    put("messages", chatArray)
                }
                Request.Builder()
                    .url("$cleanBase/messages")
                    .header("x-api-key", apiKey)
                    .header("anthropic-version", "2023-06-01")
                    .post(root.toString().toRequestBody(jsonMediaType))
                    .build()
            }

            ProviderType.GEMINI.name -> {
                val systemMsg = messages.filter { it.role == "system" }.joinToString("\n\n") { it.content }
                val contents = JSONArray()
                messages.filter { it.role != "system" }.forEach { msg ->
                    val parts = JSONArray().put(JSONObject().put("text", msg.content))
                    msg.imageBase64List.forEach { b64 ->
                        parts.put(JSONObject().put("inlineData", JSONObject().apply {
                            put("mimeType", "image/jpeg")
                            put("data", b64)
                        }))
                    }
                    contents.put(JSONObject().apply {
                        put("role", if (msg.role == "assistant") "model" else "user")
                        put("parts", parts)
                    })
                }
                val root = JSONObject().apply {
                    if (systemMsg.isNotBlank()) {
                        put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemMsg))))
                    }
                    put("contents", contents)
                    put("generationConfig", JSONObject().apply {
                        put("maxOutputTokens", maxTokens)
                        put("temperature", temperature)
                    })
                }
                val action = if (streaming) "streamGenerateContent?alt=sse" else "generateContent"
                Request.Builder()
                    .url("$cleanBase/models/${model.modelIdentifier}:$action")
                    .header("x-goog-api-key", apiKey)
                    .post(root.toString().toRequestBody(jsonMediaType))
                    .build()
            }

            else -> {
                val msgArray = JSONArray()
                messages.forEach { msg ->
                    if (msg.imageBase64List.isNotEmpty() && model.supportsVision) {
                        val contentParts = JSONArray().put(JSONObject().apply {
                            put("type", "text")
                            put("text", msg.content)
                        })
                        msg.imageBase64List.forEach { b64 ->
                            contentParts.put(JSONObject().apply {
                                put("type", "image_url")
                                put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64"))
                            })
                        }
                        msgArray.put(JSONObject().apply {
                            put("role", msg.role)
                            put("content", contentParts)
                        })
                    } else {
                        msgArray.put(JSONObject().apply {
                            put("role", msg.role)
                            put("content", msg.content)
                        })
                    }
                }
                val root = JSONObject().apply {
                    put("model", model.modelIdentifier)
                    put("messages", msgArray)
                    put("max_tokens", maxTokens)
                    put("temperature", temperature)
                    put("stream", streaming)
                }
                val builder = Request.Builder()
                    .url("$cleanBase/chat/completions")
                    .post(root.toString().toRequestBody(jsonMediaType))
                if (apiKey.isNotBlank()) builder.header("Authorization", "Bearer $apiKey")
                builder.build()
            }
        }
    }

    private data class ParsedDelta(val deltaText: String, val promptTokens: Int = 0, val completionTokens: Int = 0)

    private fun parseStreamDelta(providerType: String, payload: String): ParsedDelta {
        return try {
            val obj = JSONObject(payload)
            when (providerType) {
                ProviderType.ANTHROPIC.name -> {
                    val type = obj.optString("type")
                    when (type) {
                        "content_block_delta" -> {
                            val text = obj.optJSONObject("delta")?.optString("text").orEmpty()
                            ParsedDelta(text)
                        }
                        "message_delta" -> {
                            val outTokens = obj.optJSONObject("usage")?.optInt("output_tokens", 0) ?: 0
                            ParsedDelta("", 0, outTokens)
                        }
                        else -> ParsedDelta("")
                    }
                }
                ProviderType.GEMINI.name -> {
                    val candidates = obj.optJSONArray("candidates")
                    val text = candidates?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                        ?.optJSONObject(0)
                        ?.optString("text")
                        .orEmpty()
                    val usage = obj.optJSONObject("usageMetadata")
                    val pTokens = usage?.optInt("promptTokenCount", 0) ?: 0
                    val cTokens = usage?.optInt("candidatesTokenCount", 0) ?: 0
                    ParsedDelta(text, pTokens, cTokens)
                }
                else -> {
                    val choices = obj.optJSONArray("choices")
                    val delta = choices?.optJSONObject(0)?.optJSONObject("delta")
                    val text = delta?.optString("content").orEmpty()
                    val usage = obj.optJSONObject("usage")
                    val pTokens = usage?.optInt("prompt_tokens", 0) ?: 0
                    val cTokens = usage?.optInt("completion_tokens", 0) ?: 0
                    ParsedDelta(text, pTokens, cTokens)
                }
            }
        } catch (_: Throwable) {
            ParsedDelta("")
        }
    }

    private fun parseNonStreaming(providerType: String, raw: String): Triple<String, Int, Int> {
        return try {
            val obj = JSONObject(raw)
            when (providerType) {
                ProviderType.ANTHROPIC.name -> {
                    val text = obj.optJSONArray("content")?.optJSONObject(0)?.optString("text").orEmpty()
                    val u = obj.optJSONObject("usage")
                    Triple(text, u?.optInt("input_tokens", 0) ?: 0, u?.optInt("output_tokens", 0) ?: 0)
                }
                ProviderType.GEMINI.name -> {
                    val text = obj.optJSONArray("candidates")?.optJSONObject(0)
                        ?.optJSONObject("content")?.optJSONArray("parts")
                        ?.optJSONObject(0)?.optString("text").orEmpty()
                    val u = obj.optJSONObject("usageMetadata")
                    Triple(text, u?.optInt("promptTokenCount", 0) ?: 0, u?.optInt("candidatesTokenCount", 0) ?: 0)
                }
                else -> {
                    val text = obj.optJSONArray("choices")?.optJSONObject(0)
                        ?.optJSONObject("message")?.optString("content").orEmpty()
                    val u = obj.optJSONObject("usage")
                    Triple(text, u?.optInt("prompt_tokens", 0) ?: 0, u?.optInt("completion_tokens", 0) ?: 0)
                }
            }
        } catch (_: Throwable) {
            Triple(raw, 0, 0)
        }
    }

    fun estimateTokens(charCount: Int): Int = (charCount / 4).coerceAtLeast(1)
}
