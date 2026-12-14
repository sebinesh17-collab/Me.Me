package com.example.modules.project

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.modules.codeeditor.CodeEditorEngine
import com.example.modules.core.database.BackupEntity
import com.example.modules.core.database.MemoryAndTelemetryDao
import com.example.modules.core.database.MemoryEntryEntity
import com.example.modules.core.database.ProjectDao
import com.example.modules.core.database.ProjectEntity
import com.example.modules.core.database.ProjectFileEntity
import com.example.modules.core.database.ProjectMemoryProfileEntity
import com.example.modules.git.LocalGitWorkspaceEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ProjectWorkspaceManager(
    private val context: Context,
    private val projectDao: ProjectDao,
    private val gitEngine: LocalGitWorkspaceEngine,
    private val telemetryDao: MemoryAndTelemetryDao? = null
) {
    val projectsRootDir: File = File(context.filesDir, "projects").apply { mkdirs() }
    private val backupsDir: File = File(context.filesDir, "backups").apply { mkdirs() }

    fun observeProjects(): Flow<List<ProjectEntity>> = projectDao.observeProjects()
    fun observeProjectFiles(projectId: String): Flow<List<ProjectFileEntity>> = projectDao.observeProjectFiles(projectId)

    suspend fun createProject(
        name: String,
        description: String,
        primaryLanguage: String = "Kotlin",
        customInstructions: String = ""
    ): ProjectEntity = withContext(Dispatchers.IO) {
        val id = "proj_" + UUID.randomUUID().toString().take(8)
        val dir = File(projectsRootDir, id).apply { mkdirs() }
        File(dir, "README.md").writeText("# $name\n\n$description\n")
        val starterFile = when (primaryLanguage.lowercase()) {
            "python" -> "main.py" to "def main():\n    print(\"Hello from $name\")\n\nif __name__ == \"__main__\":\n    main()\n"
            "javascript", "typescript" -> "index.js" to "function main() {\n  console.log('Hello from $name');\n}\nmain();\n"
            else -> "Main.kt" to "package app\n\nfun main() {\n    println(\"Hello from $name\")\n}\n"
        }
        File(dir, starterFile.first).writeText(starterFile.second)
        gitEngine.initIfNeeded(dir)
        gitEngine.commit(dir, "Initial workspace commit")

        val project = ProjectEntity(
            id = id,
            name = name.trim(),
            description = description.trim(),
            rootPath = dir.absolutePath,
            primaryLanguage = primaryLanguage,
            gitBranch = gitEngine.currentBranch(dir),
            customInstructions = customInstructions
        )
        projectDao.upsertProject(project)
        reindexProjectFiles(project)
        analyzeAndIndexProjectMemory(project)
        project
    }

    suspend fun archiveProject(project: ProjectEntity) {
        projectDao.upsertProject(project.copy(isArchived = !project.isArchived, updatedAt = System.currentTimeMillis()))
    }

    suspend fun deleteProject(project: ProjectEntity) = withContext(Dispatchers.IO) {
        createProjectBackupSnapshot(project, "pre_delete_${project.id}")
        File(project.rootPath).deleteRecursively()
        projectDao.clearProjectFiles(project.id)
        projectDao.deleteProject(project.id)
    }

    suspend fun updateProjectReport(project: ProjectEntity, report: String) {
        projectDao.upsertProject(project.copy(lastAutonomousReport = report, updatedAt = System.currentTimeMillis()))
    }

    fun resolveConfined(projectRoot: File, relativePath: String): File {
        val cleanRel = relativePath.trimStart('/', '\\')
        val candidate = File(projectRoot, cleanRel)
        val baseCanonical = projectRoot.canonicalPath
        val targetCanonical = candidate.canonicalPath
        require(targetCanonical == baseCanonical || targetCanonical.startsWith(baseCanonical + File.separator)) {
            "Path escapes project workspace boundary: $relativePath"
        }
        return candidate
    }

    suspend fun createFolder(project: ProjectEntity, relativeFolderPath: String): File = withContext(Dispatchers.IO) {
        val dir = resolveConfined(File(project.rootPath), relativeFolderPath)
        dir.mkdirs()
        dir
    }

    suspend fun readFile(project: ProjectEntity, relativePath: String): String = withContext(Dispatchers.IO) {
        val file = resolveConfined(File(project.rootPath), relativePath)
        if (!file.exists() || !file.isFile) return@withContext ""
        file.readText()
    }

    suspend fun writeFile(project: ProjectEntity, relativePath: String, content: String) = withContext(Dispatchers.IO) {
        val root = File(project.rootPath)
        val file = resolveConfined(root, relativePath)
        file.parentFile?.mkdirs()
        file.writeText(content)
        reindexProjectFiles(project)
    }

    suspend fun deleteFileSafely(project: ProjectEntity, relativePath: String): Boolean = withContext(Dispatchers.IO) {
        val target = resolveConfined(File(project.rootPath), relativePath)
        if (!target.exists()) return@withContext false
        createProjectBackupSnapshot(project, "pre_delete_file_${target.name}")
        val ok = target.deleteRecursively()
        reindexProjectFiles(project)
        ok
    }

    suspend fun createProjectBackupSnapshot(project: ProjectEntity, label: String): BackupEntity? = withContext(Dispatchers.IO) {
        val root = File(project.rootPath)
        if (!root.exists()) return@withContext null
        val files = root.walkTopDown()
            .filter { it.isFile && !it.path.contains(".devos-git") && !it.path.contains("${File.separator}builds${File.separator}") }
            .take(200)
            .toList()
        if (files.isEmpty()) return@withContext null

        val safeLabel = label.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(40)
        val zipFile = File(backupsDir, "${safeLabel}_${System.currentTimeMillis()}.zip")
        ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
            files.forEach { f ->
                zos.putNextEntry(ZipEntry(f.relativeTo(root).path.replace(File.separatorChar, '/')))
                f.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
        val entity = BackupEntity(
            id = "bkp_" + UUID.randomUUID().toString().take(8),
            name = "${project.name}: $label",
            projectId = project.id,
            filePath = zipFile.absolutePath,
            sizeBytes = zipFile.length(),
            includesSecrets = false
        )
        telemetryDao?.insertBackup(entity)
        entity
    }

    suspend fun analyzeAndIndexProjectMemory(project: ProjectEntity): ProjectMemoryProfileEntity = withContext(Dispatchers.IO) {
        val root = File(project.rootPath)
        val languages = linkedSetOf(project.primaryLanguage)
        val frameworks = linkedSetOf<String>()
        val dependencies = linkedSetOf<String>()
        val knownBugs = mutableListOf<String>()
        val buildFiles = mutableListOf<String>()

        if (root.exists()) {
            val files = root.walkTopDown()
                .filter { it.isFile && !it.path.contains(".devos-git") && !it.path.contains("${File.separator}builds${File.separator}") }
                .take(150)
                .toList()

            for (f in files) {
                val rel = f.relativeTo(root).path
                val lang = detectLanguage(f.name)
                if (lang != "Text" && lang != "Markdown") languages.add(lang)

                if (f.name in listOf("build.gradle.kts", "build.gradle", "libs.versions.toml", "package.json", "requirements.txt", "AndroidManifest.xml")) {
                    buildFiles.add(rel)
                }

                if (f.length() < 128_000) {
                    val content = runCatching { f.readText() }.getOrDefault("")
                    if (content.contains("androidx.compose")) frameworks.add("Jetpack Compose")
                    if (content.contains("androidx.room")) frameworks.add("Room Database")
                    if (content.contains("androidx.work")) frameworks.add("WorkManager")
                    if (content.contains("okhttp3") || content.contains("retrofit2")) frameworks.add("OkHttp/REST")
                    if (content.contains("fastapi") || content.contains("Flask")) frameworks.add("Python Web API")
                    if (content.contains("\"react\"") || content.contains("express")) frameworks.add("Node/React")

                    if (f.name == "build.gradle.kts" || f.name == "build.gradle") {
                        Regex("(?:implementation|api|ksp)\\(([^)]+)\\)").findAll(content).take(20).forEach {
                            dependencies.add(it.groupValues[1].trim().replace("\"", ""))
                        }
                    } else if (f.name == "package.json") {
                        Regex("\"([a-zA-Z0-9@_/-]+)\"\\s*:\\s*\"[^\"]+\"").findAll(content).take(20).forEach {
                            dependencies.add(it.groupValues[1])
                        }
                    } else if (f.name == "requirements.txt") {
                        content.lines().filter { it.isNotBlank() && !it.startsWith("#") }.take(20).forEach {
                            dependencies.add(it.trim())
                        }
                    }

                    val diags = CodeEditorEngine.runStaticDiagnostics(content, lang)
                    diags.take(3).forEach { d ->
                        if (knownBugs.size < 15) knownBugs.add("$rel:${d.line} [${d.severity}] ${d.message}")
                    }
                }
            }
        }

        val hasTests = root.walkTopDown().any { it.isFile && it.name.contains("Test", ignoreCase = true) }
        val errorCount = knownBugs.count { it.contains("[ERROR]") }
        val buildStatus = when {
            errorCount > 0 -> "FAIL ($errorCount static errors)"
            knownBugs.isNotEmpty() -> "WARN (${knownBugs.size} warnings)"
            buildFiles.isNotEmpty() || hasTests -> "READY"
            else -> "DRAFT"
        }
        val completionPct = when {
            errorCount == 0 && buildFiles.isNotEmpty() && hasTests -> 90
            errorCount == 0 && buildFiles.isNotEmpty() -> 75
            errorCount == 0 -> 60
            else -> 40
        }

        val profile = ProjectMemoryProfileEntity(
            projectId = project.id,
            languagesJson = JSONArray(languages.toList()).toString(),
            frameworksJson = JSONArray(frameworks.toList()).toString(),
            dependenciesJson = JSONArray(dependencies.toList()).toString(),
            buildConfigSummary = if (buildFiles.isEmpty()) "Single/multi-file source workspace" else "Build configs: ${buildFiles.joinToString(", ")}",
            knownBugsJson = JSONArray(knownBugs).toString(),
            decisionsSummary = project.lastAutonomousReport?.take(300) ?: project.description,
            lastBuildStatus = buildStatus,
            completionPct = completionPct,
            lastIndexedAt = System.currentTimeMillis()
        )
        telemetryDao?.upsertProjectMemoryProfile(profile)
        telemetryDao?.upsertMemory(
            MemoryEntryEntity(
                id = "mem_arch_${project.id}",
                scope = "PROJECT",
                scopeId = project.id,
                title = "Architecture Index: ${project.name}",
                content = buildString {
                    append("Languages: ${languages.joinToString(", ")}\n")
                    if (frameworks.isNotEmpty()) append("Frameworks: ${frameworks.joinToString(", ")}\n")
                    if (dependencies.isNotEmpty()) append("Dependencies: ${dependencies.take(12).joinToString(", ")}\n")
                    append("Build Status: $buildStatus · Completion: $completionPct%\n")
                    if (knownBugs.isNotEmpty()) append("Known Diagnostics:\n${knownBugs.take(6).joinToString("\n")}")
                },
                keywords = "architecture ${project.name} ${languages.joinToString(" ")}",
                importance = 8
            )
        )
        profile
    }

    suspend fun importFileFromUri(project: ProjectEntity, resolver: ContentResolver, uri: Uri): String? =
        withContext(Dispatchers.IO) {
            var fileName = "imported_${System.currentTimeMillis()}.txt"
            resolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) fileName = cursor.getString(idx) ?: fileName
                }
            }
            val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val bytes = resolver.openInputStream(uri)?.use { it.readBytes().take(2 * 1024 * 1024).toByteArray() }
                ?: return@withContext null
            val target = resolveConfined(File(project.rootPath), safeName)
            target.writeBytes(bytes)
            reindexProjectFiles(project)
            safeName
        }

    suspend fun reindexProjectFiles(project: ProjectEntity): List<ProjectFileEntity> = withContext(Dispatchers.IO) {
        val root = File(project.rootPath)
        if (!root.exists()) return@withContext emptyList()
        val entities = root.walkTopDown()
            .filter { it.isFile && !it.path.contains("${File.separator}.devos-git${File.separator}") }
            .take(300)
            .map { file ->
                val rel = file.relativeTo(root).path
                val sha = runCatching {
                    MessageDigest.getInstance("SHA-256")
                        .digest(file.readBytes().take(256_000).toByteArray())
                        .joinToString("") { "%02x".format(it) }.take(16)
                }.getOrDefault("")
                ProjectFileEntity(
                    id = "${project.id}::$rel",
                    projectId = project.id,
                    relativePath = rel,
                    fileName = file.name,
                    language = detectLanguage(file.name),
                    sizeBytes = file.length(),
                    sha256 = sha,
                    lastModified = file.lastModified()
                )
            }
            .toList()
        projectDao.clearProjectFiles(project.id)
        projectDao.upsertFiles(entities)
        entities
    }

    fun detectLanguage(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "kt", "kts" -> "Kotlin"
        "py" -> "Python"
        "java" -> "Java"
        "js" -> "JavaScript"
        "ts", "tsx" -> "TypeScript"
        "html", "htm" -> "HTML"
        "css" -> "CSS"
        "xml" -> "XML"
        "json" -> "JSON"
        "yml", "yaml" -> "YAML"
        "sql" -> "SQL"
        "md" -> "Markdown"
        "sh", "bash" -> "Shell"
        else -> "Text"
    }
}
