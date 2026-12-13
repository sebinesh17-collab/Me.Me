package com.example.modules.skills

import com.example.modules.security.SecurityInspector
import com.example.modules.security.SecurityScanReport

data class ParsedSkillMetadata(
    val name: String,
    val description: String,
    val version: String = "1.0.0",
    val author: String = "Unknown",
    val license: String = "Unspecified",
    val category: String = "Development",
    val dependencies: List<String> = emptyList(),
    val permissions: List<String> = emptyList(),
    val instructionsBody: String = ""
)

object SkillParser {
    fun parseSkillMd(rawMarkdown: String, fallbackName: String = "custom-skill"): ParsedSkillMetadata {
        val trimmed = rawMarkdown.trimStart()
        var frontmatter = ""
        var body = rawMarkdown
        if (trimmed.startsWith("---")) {
            val secondFence = trimmed.indexOf("\n---", startIndex = 3)
            if (secondFence > 3) {
                frontmatter = trimmed.substring(3, secondFence).trim()
                body = trimmed.substring(secondFence + 4).trim()
            }
        }

        val map = mutableMapOf<String, String>()
        val listMap = mutableMapOf<String, MutableList<String>>()
        var currentListKey: String? = null

        frontmatter.lines().forEach { line ->
            val rawLine = line.trimEnd()
            if (rawLine.isBlank() || rawLine.trimStart().startsWith("#")) return@forEach
            val bulletMatch = Regex("""^\s*-\s+(.+)$""").find(rawLine)
            val listKey = currentListKey
            if (bulletMatch != null && listKey != null) {
                listMap.getOrPut(listKey) { mutableListOf() }
                    .add(bulletMatch.groupValues[1].trim().trim('"', '\''))
            } else {
                val kv = rawLine.split(":", limit = 2)
                if (kv.size == 2) {
                    val key = kv[0].trim().lowercase()
                    val value = kv[1].trim().trim('"', '\'')
                    currentListKey = if (value.isEmpty()) key else null
                    if (value.isNotEmpty()) map[key] = value
                }
            }
        }

        val name = map["name"]?.takeIf { it.isNotBlank() } ?: fallbackName
        val description = map["description"]?.takeIf { it.isNotBlank() }
            ?: body.lines().firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.take(160)
            ?: "Agent skill imported from SKILL.md"

        return ParsedSkillMetadata(
            name = name,
            description = description,
            version = map["version"] ?: "1.0.0",
            author = map["author"] ?: "Community",
            license = map["license"] ?: "MIT",
            category = map["category"] ?: "Developer",
            dependencies = listMap["dependencies"] ?: emptyList(),
            permissions = listMap["permissions"] ?: emptyList(),
            instructionsBody = body
        )
    }

    fun inspectForSecurity(
        parsed: ParsedSkillMetadata,
        scripts: List<Pair<String, String>> = emptyList()
    ): SecurityScanReport {
        return SecurityInspector.scanSkillOrPluginContent(
            name = parsed.name,
            content = parsed.instructionsBody,
            scripts = scripts
        )
    }
}
