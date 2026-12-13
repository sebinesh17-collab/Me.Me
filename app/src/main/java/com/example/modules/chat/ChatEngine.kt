package com.example.modules.chat

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import com.example.modules.aiprovider.AIProviderClient
import com.example.modules.aiprovider.ChatPromptMessage
import com.example.modules.aiprovider.StreamChunk
import com.example.modules.core.database.AIModelEntity
import com.example.modules.core.database.AIProviderDao
import com.example.modules.core.database.AIProviderEntity
import com.example.modules.core.database.APIUsageEntity
import com.example.modules.core.database.ChatDao
import com.example.modules.core.database.ConversationEntity
import com.example.modules.core.database.MessageEntity
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID

data class ChatAttachment(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val mimeType: String,
    val isImage: Boolean,
    val extractedText: String = "",
    val imageBase64: String = "",
    val sizeBytes: Long = 0L
)

sealed class MarkdownSegment {
    data class Text(val markdown: String) : MarkdownSegment()
    data class Code(val language: String, val code: String) : MarkdownSegment()
}

object MarkdownBlockParser {
    private val fenceRegex = Regex("```([a-zA-Z0-9_+-]*)\\n([\\s\\S]*?)```")

    fun parse(raw: String): List<MarkdownSegment> {
        val segments = mutableListOf<MarkdownSegment>()
        var lastIdx = 0
        for (match in fenceRegex.findAll(raw)) {
            if (match.range.first > lastIdx) {
                val textPart = raw.substring(lastIdx, match.range.first).trim()
                if (textPart.isNotEmpty()) segments.add(MarkdownSegment.Text(textPart))
            }
            val lang = match.groupValues[1].ifBlank { "text" }
            val code = match.groupValues[2].trimEnd()
            segments.add(MarkdownSegment.Code(lang, code))
            lastIdx = match.range.last + 1
        }
        if (lastIdx < raw.length) {
            val tail = raw.substring(lastIdx).trim()
            if (tail.isNotEmpty()) segments.add(MarkdownSegment.Text(tail))
        }
        return if (segments.isEmpty()) listOf(MarkdownSegment.Text(raw)) else segments
    }
}

class ChatRepository(
    private val chatDao: ChatDao,
    private val providerDao: AIProviderDao,
    private val aiClient: AIProviderClient
) {
    fun observeConversations(): Flow<List<ConversationEntity>> = chatDao.observeConversations()
    fun observeMessages(conversationId: String): Flow<List<MessageEntity>> = chatDao.observeMessages(conversationId)
    fun observeBookmarked(): Flow<List<MessageEntity>> = chatDao.observeBookmarkedMessages()

    suspend fun createConversation(
        title: String = "New Session",
        mode: String = "NORMAL",
        folder: String = "General",
        projectId: String? = null
    ): ConversationEntity {
        val conv = ConversationEntity(
            id = UUID.randomUUID().toString(),
            title = title,
            mode = mode,
            folder = folder,
            projectId = projectId
        )
        chatDao.upsertConversation(conv)
        return conv
    }

    suspend fun updateConversation(conv: ConversationEntity) = chatDao.upsertConversation(conv)
    suspend fun deleteConversation(id: String) {
        chatDao.deleteMessagesForConversation(id)
        chatDao.deleteConversation(id)
    }

    suspend fun saveMessage(message: MessageEntity) = chatDao.upsertMessage(message)
    suspend fun deleteMessage(id: String) = chatDao.deleteMessage(id)

    suspend fun recordUsage(
        provider: AIProviderEntity,
        model: AIModelEntity,
        promptTokens: Int,
        completionTokens: Int,
        latencyMs: Long,
        success: Boolean,
        errorMessage: String? = null
    ) {
        val cost = (promptTokens / 1000.0) * model.inputCostPer1kUsd +
            (completionTokens / 1000.0) * model.outputCostPer1kUsd
        providerDao.insertUsage(
            APIUsageEntity(
                id = UUID.randomUUID().toString(),
                providerId = provider.id,
                modelId = model.id,
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                estimatedCostUsd = cost,
                latencyMs = latencyMs,
                success = success,
                errorMessage = errorMessage
            )
        )
    }

    fun streamAssistantReply(
        provider: AIProviderEntity,
        model: AIModelEntity,
        promptMessages: List<ChatPromptMessage>
    ): Flow<StreamChunk> = aiClient.streamCompletion(provider, model, promptMessages)

    suspend fun exportConversationMarkdown(conversationId: String): String {
        val conv = chatDao.getConversation(conversationId)
        val msgs = chatDao.getMessagesOnce(conversationId)
        return buildString {
            append("# ${conv?.title ?: "DevOS Conversation"}\n")
            append("Mode: ${conv?.mode ?: "NORMAL"} | Tokens: ${conv?.totalTokens ?: 0}\n\n")
            msgs.forEach { m ->
                append("## ${m.role}${m.modelLabel?.let { " ($it)" } ?: ""}\n")
                append("${m.content}\n\n")
            }
        }
    }

    fun readAttachmentFromUri(contentResolver: ContentResolver, uri: Uri): ChatAttachment? {
        return try {
            val mime = contentResolver.getType(uri) ?: "application/octet-stream"
            var displayName = "attachment"
            var sizeBytes = 0L
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) displayName = cursor.getString(nameIdx) ?: displayName
                    if (sizeIdx >= 0) sizeBytes = cursor.getLong(sizeIdx)
                }
            }
            if (mime.startsWith("image/")) {
                // Downsample aggressively to stay friendly to 3GB RAM devices
                val options = BitmapFactory.Options().apply { inSampleSize = 2 }
                val bmp = contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, options)
                }
                val b64 = if (bmp != null) {
                    val scaled = scaleDownBitmap(bmp, 1024)
                    val out = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, 75, out)
                    if (scaled != bmp) scaled.recycle()
                    bmp.recycle()
                    Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                } else ""
                ChatAttachment(
                    name = displayName,
                    mimeType = mime,
                    isImage = true,
                    imageBase64 = b64,
                    sizeBytes = sizeBytes
                )
            } else {
                val rawBytes = contentResolver.openInputStream(uri)?.use { input ->
                    input.readBytes().take(64 * 1024).toByteArray()
                } ?: ByteArray(0)
                val extracted = if (mime == "application/pdf" || displayName.endsWith(".pdf", true)) {
                    extractReadableAsciiFromPdf(rawBytes)
                } else {
                    String(rawBytes, Charsets.UTF_8)
                }
                ChatAttachment(
                    name = displayName,
                    mimeType = mime,
                    isImage = false,
                    extractedText = extracted.take(12_000),
                    sizeBytes = sizeBytes
                )
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun scaleDownBitmap(bmp: Bitmap, maxDim: Int): Bitmap {
        val ratio = minOf(maxDim.toFloat() / bmp.width, maxDim.toFloat() / bmp.height)
        if (ratio >= 1f) return bmp
        return Bitmap.createScaledBitmap(
            bmp,
            (bmp.width * ratio).toInt().coerceAtLeast(1),
            (bmp.height * ratio).toInt().coerceAtLeast(1),
            true
        )
    }

    private fun extractReadableAsciiFromPdf(bytes: ByteArray): String {
        val text = String(bytes, Charsets.ISO_8859_1)
        val chunks = Regex("""\(([^()]{3,200})\)""").findAll(text)
            .map { it.groupValues[1].replace(Regex("""[^\x20-\x7E]"""), " ") }
            .filter { it.any { c -> c.isLetterOrDigit() } }
            .take(120)
            .joinToString(" ")
        return if (chunks.isNotBlank()) "[PDF extracted text preview]\n$chunks"
        else "[PDF binary attached (${bytes.size} bytes read). No uncompressed text stream found.]"
    }

    fun serializeAttachments(list: List<ChatAttachment>): String {
        val arr = JSONArray()
        list.forEach { a ->
            arr.put(JSONObject().apply {
                put("id", a.id)
                put("name", a.name)
                put("mimeType", a.mimeType)
                put("isImage", a.isImage)
                put("sizeBytes", a.sizeBytes)
            })
        }
        return arr.toString()
    }
}
