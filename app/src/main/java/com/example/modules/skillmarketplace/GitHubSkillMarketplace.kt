package com.example.modules.skillmarketplace

import android.content.Context
import com.example.modules.core.database.ExtensionDao
import com.example.modules.core.database.SkillEntity
import com.example.modules.core.database.SkillVersionEntity
import com.example.modules.security.SecurityScanReport
import com.example.modules.skills.ParsedSkillMetadata
import com.example.modules.skills.SkillParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

data class GitHubSkillCandidate(
    val id: String,
    val name: String,
    val fullName: String,
    val description: String,
    val author: String,
    val stars: Int,
    val license: String,
    val updatedAt: String,
    val htmlUrl: String,
    val rawSkillMdUrl: String,
    val defaultBranch: String = "main",
    val category: String = "Developer"
)

data class SkillInstallPreview(
    val candidate: GitHubSkillCandidate,
    val parsed: ParsedSkillMetadata,
    val rawSkillMd: String,
    val scripts: List<Pair<String, String>>,
    val referenceFiles: List<String>,
    val securityReport: SecurityScanReport
)

class GitHubSkillMarketplace(
    private val context: Context,
    private val httpClient: OkHttpClient,
    private val extensionDao: ExtensionDao
) {
    fun observeInstalledSkills(): Flow<List<SkillEntity>> = extensionDao.observeSkills()
    fun observeVersions(skillId: String): Flow<List<SkillVersionEntity>> = extensionDao.observeSkillVersions(skillId)

    suspend fun searchGitHubSkills(query: String, category: String = ""): Result<List<GitHubSkillCandidate>> =
        withContext(Dispatchers.IO) {
            try {
                val cleanQuery = buildString {
                    append(query.ifBlank { "agent skill SKILL.md" })
                    if (category.isNotBlank() && category != "All") append(" $category")
                }
                val encoded = java.net.URLEncoder.encode(cleanQuery, "UTF-8")
                val url = "https://api.github.com/search/repositories?q=$encoded&sort=stars&order=desc&per_page=15"
                val request = Request.Builder()
                    .url(url)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "DevOS-Android-Workstation")
                    .get()
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(IllegalStateException("GitHub API HTTP ${response.code}"))
                    }
                    val root = JSONObject(response.body?.string().orEmpty())
                    val items = root.optJSONArray("items") ?: JSONArray()
                    val results = mutableListOf<GitHubSkillCandidate>()
                    for (i in 0 until items.length()) {
                        val item = items.getJSONObject(i)
                        val fullName = item.optString("full_name")
                        val branch = item.optString("default_branch", "main")
                        val owner = item.optJSONObject("owner")?.optString("login") ?: "unknown"
                        val lic = item.optJSONObject("license")?.optString("spdx_id") ?: "Unspecified"
                        results.add(
                            GitHubSkillCandidate(
                                id = item.optString("id"),
                                name = item.optString("name"),
                                fullName = fullName,
                                description = item.optString("description", "No description provided."),
                                author = owner,
                                stars = item.optInt("stargazers_count", 0),
                                license = lic,
                                updatedAt = item.optString("updated_at", "").take(10),
                                htmlUrl = item.optString("html_url"),
                                rawSkillMdUrl = "https://raw.githubusercontent.com/$fullName/$branch/SKILL.md",
                                defaultBranch = branch,
                                category = category.ifBlank { "GitHub" }
                            )
                        )
                    }
                    Result.success(results)
                }
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }

    suspend fun fetchAndInspectSkill(urlOrRepo: String, fallbackBranch: String = "main"): Result<SkillInstallPreview> =
        withContext(Dispatchers.IO) {
            try {
                val trimmed = urlOrRepo.trim()
                val rawUrl = when {
                    trimmed.contains("raw.githubusercontent.com") -> trimmed
                    trimmed.endsWith("SKILL.md") && trimmed.startsWith("https://github.com/") -> {
                        trimmed.replace("https://github.com/", "https://raw.githubusercontent.com/")
                            .replace("/blob/", "/")
                    }
                    trimmed.startsWith("https://github.com/") -> {
                        val slug = trimmed.removePrefix("https://github.com/").trimEnd('/').split("/").take(2).joinToString("/")
                        "https://raw.githubusercontent.com/$slug/$fallbackBranch/SKILL.md"
                    }
                    trimmed.contains("/") && !trimmed.contains(" ") -> {
                        "https://raw.githubusercontent.com/${trimmed.trim('/')}/$fallbackBranch/SKILL.md"
                    }
                    else -> return@withContext Result.failure(IllegalArgumentException("Enter a GitHub owner/repo or raw SKILL.md URL"))
                }

                val req = Request.Builder()
                    .url(rawUrl)
                    .header("User-Agent", "DevOS-Android-Workstation")
                    .get()
                    .build()

                val rawMd = httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return@withContext Result.failure(IllegalStateException("Could not fetch SKILL.md (HTTP ${resp.code}) at $rawUrl"))
                    }
                    resp.body?.string().orEmpty()
                }
                val parsed = SkillParser.parseSkillMd(rawMd, fallbackName = rawUrl.split("/").dropLast(1).lastOrNull() ?: "skill")
                val report = SkillParser.inspectForSecurity(parsed)
                val candidate = GitHubSkillCandidate(
                    id = UUID.randomUUID().toString(),
                    name = parsed.name,
                    fullName = trimmed,
                    description = parsed.description,
                    author = parsed.author,
                    stars = 0,
                    license = parsed.license,
                    updatedAt = "Today",
                    htmlUrl = trimmed,
                    rawSkillMdUrl = rawUrl,
                    defaultBranch = fallbackBranch,
                    category = parsed.category
                )
                Result.success(
                    SkillInstallPreview(
                        candidate = candidate,
                        parsed = parsed,
                        rawSkillMd = rawMd,
                        scripts = emptyList(),
                        referenceFiles = emptyList(),
                        securityReport = report
                    )
                )
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }

    suspend fun importFromGitHubZip(repoFullName: String, branch: String = "main"): Result<SkillInstallPreview> =
        withContext(Dispatchers.IO) {
            try {
                val zipUrl = "https://github.com/${repoFullName.trim('/')}/archive/refs/heads/$branch.zip"
                val req = Request.Builder().url(zipUrl).header("User-Agent", "DevOS-Android-Workstation").get().build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return@withContext Result.failure(IllegalStateException("ZIP download failed: HTTP ${resp.code}"))
                    }
                    val bytes = resp.body?.bytes() ?: return@withContext Result.failure(IllegalStateException("Empty ZIP"))
                    if (bytes.size > 10 * 1024 * 1024) {
                        return@withContext Result.failure(IllegalStateException("Archive exceeds 10MB Storage Guardian limit"))
                    }
                    var skillMdContent: String? = null
                    val scripts = mutableListOf<Pair<String, String>>()
                    val references = mutableListOf<String>()
                    ZipInputStream(bytes.inputStream()).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            if (!entry.isDirectory) {
                                val name = entry.name
                                when {
                                    name.endsWith("/SKILL.md", ignoreCase = true) || name.equals("SKILL.md", true) -> {
                                        if (skillMdContent == null) {
                                            skillMdContent = zis.readBytes().toString(Charsets.UTF_8)
                                        }
                                    }
                                    name.contains("/scripts/") -> {
                                        scripts.add(name.substringAfterLast("/") to zis.readBytes().take(32_000).toByteArray().toString(Charsets.UTF_8))
                                    }
                                    name.contains("/references/") || name.contains("/assets/") -> {
                                        references.add(name)
                                    }
                                }
                            }
                            zis.closeEntry()
                            entry = zis.nextEntry
                        }
                    }
                    val md = skillMdContent ?: return@withContext Result.failure(IllegalStateException("No SKILL.md manifest found in archive"))
                    val parsed = SkillParser.parseSkillMd(md, fallbackName = repoFullName.substringAfterLast("/"))
                    val report = SkillParser.inspectForSecurity(parsed, scripts)
                    val candidate = GitHubSkillCandidate(
                        id = UUID.randomUUID().toString(),
                        name = parsed.name,
                        fullName = repoFullName,
                        description = parsed.description,
                        author = parsed.author,
                        stars = 0,
                        license = parsed.license,
                        updatedAt = "ZIP",
                        htmlUrl = "https://github.com/$repoFullName",
                        rawSkillMdUrl = zipUrl,
                        defaultBranch = branch,
                        category = parsed.category
                    )
                    Result.success(SkillInstallPreview(candidate, parsed, md, scripts, references, report))
                }
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }

    suspend fun inspectRawSkillMarkdown(rawMarkdown: String, sourceLabel: String = "local-import"): SkillInstallPreview {
        val parsed = SkillParser.parseSkillMd(rawMarkdown)
        val report = SkillParser.inspectForSecurity(parsed)
        val candidate = GitHubSkillCandidate(
            id = UUID.randomUUID().toString(),
            name = parsed.name,
            fullName = sourceLabel,
            description = parsed.description,
            author = parsed.author,
            stars = 0,
            license = parsed.license,
            updatedAt = "Local",
            htmlUrl = sourceLabel,
            rawSkillMdUrl = sourceLabel,
            category = parsed.category
        )
        return SkillInstallPreview(candidate, parsed, rawMarkdown, emptyList(), emptyList(), report)
    }

    suspend fun installVerifiedSkill(preview: SkillInstallPreview): SkillEntity = withContext(Dispatchers.IO) {
        val skillId = "skill_" + preview.parsed.name.lowercase().replace(Regex("[^a-z0-9]+"), "_")
        val dir = File(context.filesDir, "skills/$skillId").apply { mkdirs() }
        File(dir, "SKILL.md").writeText(preview.rawSkillMd)
        if (preview.scripts.isNotEmpty()) {
            val scriptsDir = File(dir, "scripts").apply { mkdirs() }
            preview.scripts.forEach { (fname, content) ->
                val safeName = fname.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                File(scriptsDir, safeName).writeText(content)
            }
        }
        val entity = SkillEntity(
            id = skillId,
            name = preview.parsed.name,
            description = preview.parsed.description,
            instructions = preview.parsed.instructionsBody,
            author = preview.parsed.author,
            version = preview.parsed.version,
            license = preview.parsed.license,
            category = preview.parsed.category,
            sourceUrl = preview.candidate.htmlUrl,
            localDirPath = dir.absolutePath,
            hasScripts = preview.scripts.isNotEmpty(),
            scriptPathsJson = JSONArray(preview.scripts.map { it.first }).toString(),
            referencePathsJson = JSONArray(preview.referenceFiles).toString(),
            dependenciesJson = JSONArray(preview.parsed.dependencies).toString(),
            permissionsJson = JSONArray(preview.parsed.permissions).toString(),
            securityStatus = preview.securityReport.riskLevel.name,
            isEnabled = true
        )
        extensionDao.upsertSkill(entity)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(preview.rawSkillMd.toByteArray())
            .joinToString("") { "%02x".format(it) }
        extensionDao.insertSkillVersion(
            SkillVersionEntity(
                id = UUID.randomUUID().toString(),
                skillId = skillId,
                version = preview.parsed.version,
                changelog = "Installed from ${preview.candidate.fullName}",
                shaDigest = digest.take(16)
            )
        )
        entity
    }

    suspend fun toggleSkill(skill: SkillEntity) {
        extensionDao.upsertSkill(skill.copy(isEnabled = !skill.isEnabled))
    }

    suspend fun toggleFavorite(skill: SkillEntity) {
        extensionDao.upsertSkill(skill.copy(isFavorite = !skill.isFavorite))
    }

    suspend fun uninstallSkill(skill: SkillEntity) = withContext(Dispatchers.IO) {
        File(skill.localDirPath).deleteRecursively()
        extensionDao.deleteSkill(skill.id)
    }
}
