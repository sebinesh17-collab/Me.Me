package com.example.modules.git

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

@Serializable
data class GitCommitRecord(
    val id: String,
    val branch: String,
    val message: String,
    val timestamp: Long,
    val changedFilesCount: Int
)

data class GitStatusSummary(
    val branch: String,
    val modified: List<String>,
    val added: List<String>,
    val deleted: List<String>
)

class LocalGitWorkspaceEngine {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    private fun gitDir(root: File) = File(root, ".devos-git").apply { mkdirs() }
    private fun commitsDir(root: File) = File(gitDir(root), "commits").apply { mkdirs() }
    private fun headFile(root: File) = File(gitDir(root), "HEAD")
    private fun logFile(root: File) = File(gitDir(root), "log.json")
    private fun branchesFile(root: File) = File(gitDir(root), "branches.json")

    fun initIfNeeded(root: File) {
        gitDir(root)
        if (!headFile(root).exists()) headFile(root).writeText("main")
        if (!branchesFile(root).exists()) branchesFile(root).writeText(json.encodeToString(mapOf("main" to "")))
        if (!logFile(root).exists()) logFile(root).writeText("[]")
    }

    fun currentBranch(root: File): String {
        initIfNeeded(root)
        return headFile(root).readText().trim().ifBlank { "main" }
    }

    fun listBranches(root: File): List<String> {
        initIfNeeded(root)
        val map = runCatching { json.decodeFromString<Map<String, String>>(branchesFile(root).readText()) }.getOrElse { emptyMap() }
        return map.keys.toList().ifEmpty { listOf("main") }
    }

    fun createOrCheckoutBranch(root: File, branchName: String): String {
        initIfNeeded(root)
        val clean = branchName.trim().replace(Regex("[^a-zA-Z0-9._/-]"), "-")
        val branches = runCatching { json.decodeFromString<Map<String, String>>(branchesFile(root).readText()) }
            .getOrElse { emptyMap() }.toMutableMap()
        if (!branches.containsKey(clean)) {
            val currentTip = branches[currentBranch(root)].orEmpty()
            branches[clean] = currentTip
            branchesFile(root).writeText(json.encodeToString(branches))
        }
        headFile(root).writeText(clean)
        return clean
    }

    fun status(root: File): GitStatusSummary {
        initIfNeeded(root)
        val branch = currentBranch(root)
        val snapshot = loadLatestSnapshotMap(root, branch)
        val currentFiles = scanWorkspaceFiles(root)
        val modified = mutableListOf<String>()
        val added = mutableListOf<String>()
        val deleted = mutableListOf<String>()

        currentFiles.forEach { (rel, text) ->
            val old = snapshot[rel]
            when {
                old == null -> added.add(rel)
                old != text -> modified.add(rel)
            }
        }
        snapshot.keys.forEach { rel ->
            if (!currentFiles.containsKey(rel)) deleted.add(rel)
        }
        return GitStatusSummary(branch, modified.sorted(), added.sorted(), deleted.sorted())
    }

    fun diffWorkingTree(root: File): String {
        val branch = currentBranch(root)
        val snapshot = loadLatestSnapshotMap(root, branch)
        val current = scanWorkspaceFiles(root)
        val sb = StringBuilder()
        (snapshot.keys + current.keys).toSortedSet().forEach { rel ->
            val old = snapshot[rel]
            val cur = current[rel]
            if (old != cur) {
                sb.append("diff --devos a/$rel b/$rel\n")
                val oldLines = old?.lines().orEmpty()
                val curLines = cur?.lines().orEmpty()
                val max = maxOf(oldLines.size, curLines.size)
                for (i in 0 until max) {
                    val o = oldLines.getOrNull(i)
                    val n = curLines.getOrNull(i)
                    if (o != n) {
                        if (o != null) sb.append("- $o\n")
                        if (n != null) sb.append("+ $n\n")
                    }
                }
                sb.append("\n")
            }
        }
        return if (sb.isEmpty()) "Working tree clean — no uncommitted changes." else sb.toString()
    }

    fun commit(root: File, message: String): GitCommitRecord {
        initIfNeeded(root)
        val branch = currentBranch(root)
        val st = status(root)
        val commitId = UUID.randomUUID().toString().take(7)
        val current = scanWorkspaceFiles(root)

        File(commitsDir(root), "$commitId.json").writeText(json.encodeToString(current))

        val branches = runCatching { json.decodeFromString<Map<String, String>>(branchesFile(root).readText()) }
            .getOrElse { emptyMap() }.toMutableMap()
        branches[branch] = commitId
        branchesFile(root).writeText(json.encodeToString(branches))

        val record = GitCommitRecord(
            id = commitId,
            branch = branch,
            message = message.ifBlank { "Update workspace" },
            timestamp = System.currentTimeMillis(),
            changedFilesCount = st.modified.size + st.added.size + st.deleted.size
        )
        val logs = runCatching { json.decodeFromString<List<GitCommitRecord>>(logFile(root).readText()) }
            .getOrElse { emptyList() }.toMutableList()
        logs.add(record)
        logFile(root).writeText(json.encodeToString(logs))
        return record
    }

    fun log(root: File): List<GitCommitRecord> {
        initIfNeeded(root)
        return runCatching { json.decodeFromString<List<GitCommitRecord>>(logFile(root).readText()) }
            .getOrElse { emptyList() }
            .reversed()
    }

    private fun loadLatestSnapshotMap(root: File, branch: String): Map<String, String> {
        val branches = runCatching { json.decodeFromString<Map<String, String>>(branchesFile(root).readText()) }
            .getOrElse { emptyMap() }
        val tipId = branches[branch].orEmpty()
        if (tipId.isBlank()) return emptyMap()
        val snapFile = File(commitsDir(root), "$tipId.json")
        if (!snapFile.exists()) return emptyMap()
        return runCatching { json.decodeFromString<Map<String, String>>(snapFile.readText()) }.getOrElse { emptyMap() }
    }

    private fun scanWorkspaceFiles(root: File): Map<String, String> {
        if (!root.exists()) return emptyMap()
        val result = mutableMapOf<String, String>()
        root.walkTopDown()
            .filter { it.isFile && !it.path.contains("${File.separator}.devos-git${File.separator}") && it.length() < 512_000 }
            .take(200)
            .forEach { file ->
                result[file.relativeTo(root).path] = runCatching { file.readText() }.getOrDefault("")
            }
        return result
    }
}

data class GitHubRepoSummary(
    val fullName: String,
    val description: String,
    val stars: Int,
    val defaultBranch: String,
    val language: String,
    val openIssues: Int
)

data class GitHubIssueItem(
    val number: Int,
    val title: String,
    val state: String,
    val author: String
)

class GitHubApiClient(private val httpClient: OkHttpClient) {
    suspend fun fetchRepoDetails(ownerRepo: String, token: String = ""): Result<GitHubRepoSummary> =
        withContext(Dispatchers.IO) {
            getJson("https://api.github.com/repos/${ownerRepo.trim('/')}", token).map { obj ->
                GitHubRepoSummary(
                    fullName = obj.optString("full_name"),
                    description = obj.optString("description", ""),
                    stars = obj.optInt("stargazers_count", 0),
                    defaultBranch = obj.optString("default_branch", "main"),
                    language = obj.optString("language", "Unknown"),
                    openIssues = obj.optInt("open_issues_count", 0)
                )
            }
        }

    suspend fun listRepoContents(ownerRepo: String, path: String = "", token: String = ""): Result<List<Pair<String, String>>> =
        withContext(Dispatchers.IO) {
            val suffix = if (path.isBlank()) "" else "/${path.trim('/')}"
            val req = Request.Builder()
                .url("https://api.github.com/repos/${ownerRepo.trim('/')}/contents$suffix")
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "DevOS-Android")
                .apply { if (token.isNotBlank()) header("Authorization", "Bearer $token") }
                .get()
                .build()
            runCatching {
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("GitHub HTTP ${resp.code}")
                    val arr = JSONArray(resp.body?.string().orEmpty())
                    (0 until arr.length()).map { i ->
                        val o = arr.getJSONObject(i)
                        o.optString("path") to o.optString("type")
                    }
                }
            }
        }

    suspend fun fetchIssues(ownerRepo: String, token: String = ""): Result<List<GitHubIssueItem>> =
        withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url("https://api.github.com/repos/${ownerRepo.trim('/')}/issues?per_page=15")
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "DevOS-Android")
                .apply { if (token.isNotBlank()) header("Authorization", "Bearer $token") }
                .get()
                .build()
            runCatching {
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("GitHub HTTP ${resp.code}")
                    val arr = JSONArray(resp.body?.string().orEmpty())
                    (0 until arr.length()).map { i ->
                        val o = arr.getJSONObject(i)
                        GitHubIssueItem(
                            number = o.optInt("number"),
                            title = o.optString("title"),
                            state = o.optString("state"),
                            author = o.optJSONObject("user")?.optString("login") ?: ""
                        )
                    }
                }
            }
        }

    private fun getJson(url: String, token: String): Result<JSONObject> = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "DevOS-Android")
            .apply { if (token.isNotBlank()) header("Authorization", "Bearer $token") }
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("GitHub API HTTP ${resp.code}")
            JSONObject(resp.body?.string().orEmpty())
        }
    }
}
