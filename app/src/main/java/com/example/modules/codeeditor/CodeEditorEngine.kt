package com.example.modules.codeeditor

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

data class CodeDiagnostic(
    val line: Int,
    val severity: String, // ERROR, WARN
    val message: String
)

object CodeEditorEngine {
    private val prettyJson = Json { prettyPrint = true }
    private val keywords = setOf(
        "package", "import", "class", "interface", "object", "fun", "val", "var", "return",
        "if", "else", "when", "for", "while", "suspend", "private", "public", "override",
        "data", "sealed", "enum", "def", "async", "await", "from", "function", "const", "let",
        "SELECT", "FROM", "WHERE", "INSERT", "UPDATE", "DELETE", "CREATE", "TABLE", "true", "false", "null"
    )

    fun highlight(code: String): AnnotatedString {
        return buildAnnotatedString {
            append(code)
            // Strings
            Regex("\"([^\"\\\\]|\\\\.)*\"|'([^'\\\\]|\\\\.)*'").findAll(code).forEach { m ->
                addStyle(SpanStyle(color = Color(0xFF86EFAC)), m.range.first, m.range.last + 1)
            }
            // Comments
            Regex("//.*|#.*").findAll(code).forEach { m ->
                addStyle(SpanStyle(color = Color(0xFF6B778A)), m.range.first, m.range.last + 1)
            }
            // Keywords
            Regex("\\b[A-Za-z_][A-Za-z0-9_]*\\b").findAll(code).forEach { m ->
                if (m.value in keywords) {
                    addStyle(
                        SpanStyle(color = Color(0xFF22D3EE), fontWeight = FontWeight.Medium),
                        m.range.first,
                        m.range.last + 1
                    )
                }
            }
            // Numbers
            Regex("\\b\\d+(\\.\\d+)?\\b").findAll(code).forEach { m ->
                addStyle(SpanStyle(color = Color(0xFFF59E0B)), m.range.first, m.range.last + 1)
            }
        }
    }

    fun formatCode(content: String, language: String): String {
        if (language.equals("JSON", ignoreCase = true)) {
            val trimmed = content.trim()
            return runCatching {
                val elem = prettyJson.parseToJsonElement(trimmed)
                prettyJson.encodeToString(JsonElement.serializer(), elem)
            }.getOrDefault(content)
        }
        // Trim trailing whitespace and normalize indentation tabs to 4 spaces
        return content.lines().joinToString("\n") { it.replace("\t", "    ").trimEnd() }
    }

    fun runStaticDiagnostics(content: String, language: String): List<CodeDiagnostic> {
        val issues = mutableListOf<CodeDiagnostic>()
        if (language.equals("JSON", ignoreCase = true)) {
            val trimmed = content.trim()
            if (trimmed.isNotEmpty()) {
                runCatching {
                    Json.parseToJsonElement(trimmed)
                }.onFailure { err ->
                    issues.add(CodeDiagnostic(1, "ERROR", "Invalid JSON: ${err.message}"))
                }
            }
        }
        var braceBalance = 0
        var parenBalance = 0
        content.lines().forEachIndexed { idx, line ->
            val lineNum = idx + 1
            if (line.contains("<<<<<<<") || line.contains(">>>>>>>")) {
                issues.add(CodeDiagnostic(lineNum, "ERROR", "Unresolved merge conflict marker"))
            }
            if (line.contains("TODO", ignoreCase = false)) {
                issues.add(CodeDiagnostic(lineNum, "WARN", "TODO marker present"))
            }
            line.forEach { ch ->
                when (ch) {
                    '{' -> braceBalance++
                    '}' -> braceBalance--
                    '(' -> parenBalance++
                    ')' -> parenBalance--
                }
            }
        }
        if (braceBalance != 0) {
            issues.add(CodeDiagnostic(content.lines().size, "ERROR", "Unbalanced curly braces (delta=$braceBalance)"))
        }
        if (parenBalance != 0) {
            issues.add(CodeDiagnostic(content.lines().size, "WARN", "Unbalanced parentheses (delta=$parenBalance)"))
        }
        return issues
    }

    fun computeUnifiedDiff(oldText: String, newText: String, fileName: String = "file"): String {
        val oldLines = oldText.lines()
        val newLines = newText.lines()
        val sb = StringBuilder("--- a/$fileName\n+++ b/$fileName\n")
        val max = maxOf(oldLines.size, newLines.size)
        for (i in 0 until max) {
            val o = oldLines.getOrNull(i)
            val n = newLines.getOrNull(i)
            when {
                o == n -> sb.append("  ${o.orEmpty()}\n")
                o != null && n == null -> sb.append("- $o\n")
                o == null && n != null -> sb.append("+ $n\n")
                else -> {
                    sb.append("- $o\n")
                    sb.append("+ $n\n")
                }
            }
        }
        return sb.toString()
    }
}
