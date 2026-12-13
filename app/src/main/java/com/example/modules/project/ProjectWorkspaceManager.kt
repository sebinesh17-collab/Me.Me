package com.example.modules.project

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.modules.core.database.ProjectDao
import com.example.modules.core.database.ProjectEntity
import com.example.modules.core.database.ProjectFileEntity
import com.example.modules.git.LocalGitWorkspaceEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID

class ProjectWorkspaceManager(
    private val context: Context,
    private val projectDao: ProjectDao,
    private val gitEngine: LocalGitWorkspaceEngine
) {
    val projectsRootDir: File = File(context.filesDir, "projects").apply { mkdirs() }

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
        project
    }

    suspend fun archiveProject(project: ProjectEntity) {
        projectDao.upsertProject(project.copy(isArchived = !project.isArchived, updatedAt = System.currentTimeMillis()))
    }

    suspend fun deleteProject(project: ProjectEntity) = withContext(Dispatchers.IO) {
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
