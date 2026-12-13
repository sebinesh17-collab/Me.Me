package com.example.modules.terminal

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.example.modules.git.LocalGitWorkspaceEngine
import com.example.modules.resource.ResourcePolicyEngine
import com.example.modules.security.SecurityInspector
import com.example.modules.security.SecurityScanReport
import java.io.File

data class TerminalExecutionResult(
    val output: String,
    val exitCode: Int = 0,
    val clearRequested: Boolean = false
)

class LocalTerminalEngine(
    private val gitEngine: LocalGitWorkspaceEngine,
    private val resourcePolicyEngine: ResourcePolicyEngine
) {
    fun inspectCommandSafety(command: String): SecurityScanReport = SecurityInspector.scanCommand(command)

    suspend fun executeLocalCommand(
        command: String,
        projectRoot: File
    ): TerminalExecutionResult {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return TerminalExecutionResult("")
        val parts = trimmed.split(Regex("\\s+"))
        val cmd = parts.first().lowercase()
        val args = parts.drop(1)

        return when (cmd) {
            "clear" -> TerminalExecutionResult("", 0, clearRequested = true)
            "help" -> TerminalExecutionResult(
                """
                DevOS Local Workspace Shell (Path-Confined)
                Commands:
                  pwd, ls [path], cat <file>, head <file>, wc <file>
                  mkdir <dir>, touch <file>, rm <file>, grep <pattern>
                  git status | git diff | git log | git branch
                  sysinfo, clear, help
                Switch session to 'Termux Bridge' for python3 / node / bash.
                """.trimIndent()
            )
            "pwd" -> TerminalExecutionResult(projectRoot.absolutePath)
            "ls" -> {
                val target = if (args.isEmpty()) projectRoot else resolveSafe(projectRoot, args.first())
                if (target == null || !target.exists()) {
                    TerminalExecutionResult("ls: cannot access '${args.firstOrNull()}': No such file or directory", 1)
                } else {
                    val entries = target.listFiles()
                        ?.filter { it.name != ".devos-git" }
                        ?.sortedWith(compareBy({ !it.isDirectory }, { it.name }))
                        ?.joinToString("\n") { f ->
                            val marker = if (f.isDirectory) "d " else "- "
                            "$marker${f.name.padEnd(28)} ${f.length()} B"
                        }.orEmpty()
                    TerminalExecutionResult(entries.ifBlank { "(empty directory)" })
                }
            }
            "cat", "head" -> {
                val rel = args.firstOrNull() ?: return TerminalExecutionResult("usage: $cmd <file>", 1)
                val target = resolveSafe(projectRoot, rel)
                    ?: return TerminalExecutionResult("Permission denied: path outside workspace", 1)
                if (!target.exists() || !target.isFile) return TerminalExecutionResult("$cmd: $rel: No such file", 1)
                val lines = target.readLines()
                val output = if (cmd == "head") lines.take(20).joinToString("\n") else lines.take(250).joinToString("\n")
                TerminalExecutionResult(output)
            }
            "wc" -> {
                val rel = args.firstOrNull() ?: return TerminalExecutionResult("usage: wc <file>", 1)
                val target = resolveSafe(projectRoot, rel)
                    ?: return TerminalExecutionResult("Permission denied: path outside workspace", 1)
                if (!target.exists() || !target.isFile) return TerminalExecutionResult("wc: $rel: No such file", 1)
                val text = target.readText()
                val lines = text.lines().size
                val words = text.trim().split(Regex("\\s+")).count { it.isNotBlank() }
                TerminalExecutionResult("  $lines lines  $words words  ${target.length()} bytes  $rel")
            }
            "mkdir" -> {
                val rel = args.firstOrNull() ?: return TerminalExecutionResult("usage: mkdir <dir>", 1)
                val target = resolveSafe(projectRoot, rel)
                    ?: return TerminalExecutionResult("Permission denied: path outside workspace", 1)
                if (target.mkdirs() || target.exists()) TerminalExecutionResult("Created $rel")
                else TerminalExecutionResult("Failed to create $rel", 1)
            }
            "touch" -> {
                val rel = args.firstOrNull() ?: return TerminalExecutionResult("usage: touch <file>", 1)
                val target = resolveSafe(projectRoot, rel)
                    ?: return TerminalExecutionResult("Permission denied: path outside workspace", 1)
                target.parentFile?.mkdirs()
                if (!target.exists()) target.createNewFile()
                TerminalExecutionResult("Touched $rel")
            }
            "rm" -> {
                val rel = args.lastOrNull() ?: return TerminalExecutionResult("usage: rm <file>", 1)
                val target = resolveSafe(projectRoot, rel)
                    ?: return TerminalExecutionResult("Permission denied: path outside workspace", 1)
                if (!target.exists()) return TerminalExecutionResult("rm: $rel: No such file", 1)
                if (target.deleteRecursively()) TerminalExecutionResult("Removed $rel")
                else TerminalExecutionResult("Failed to remove $rel", 1)
            }
            "grep" -> {
                val pattern = args.firstOrNull() ?: return TerminalExecutionResult("usage: grep <pattern>", 1)
                val matches = mutableListOf<String>()
                projectRoot.walkTopDown()
                    .filter { it.isFile && !it.path.contains(".devos-git") && it.length() < 256_000 }
                    .forEach { file ->
                        file.readLines().forEachIndexed { idx, line ->
                            if (line.contains(pattern, ignoreCase = true) && matches.size < 40) {
                                matches.add("${file.relativeTo(projectRoot).path}:${idx + 1}: $line")
                            }
                        }
                    }
                TerminalExecutionResult(if (matches.isEmpty()) "(no matches)" else matches.joinToString("\n"))
            }
            "git" -> {
                when (args.firstOrNull()?.lowercase()) {
                    "status" -> {
                        val st = gitEngine.status(projectRoot)
                        TerminalExecutionResult(
                            "On branch ${st.branch}\nModified: ${st.modified}\nAdded: ${st.added}\nDeleted: ${st.deleted}"
                        )
                    }
                    "diff" -> TerminalExecutionResult(gitEngine.diffWorkingTree(projectRoot))
                    "log" -> {
                        val logs = gitEngine.log(projectRoot).take(10)
                        TerminalExecutionResult(
                            if (logs.isEmpty()) "No commits yet."
                            else logs.joinToString("\n") { "${it.id} (${it.branch}) ${it.message}" }
                        )
                    }
                    "branch" -> TerminalExecutionResult(gitEngine.listBranches(projectRoot).joinToString("\n"))
                    else -> TerminalExecutionResult("Supported local git: status, diff, log, branch")
                }
            }
            "sysinfo" -> {
                val r = resourcePolicyEngine.refreshTelemetry()
                TerminalExecutionResult(
                    "RAM: ${r.availableRamMb}/${r.totalRamMb} MB | Heap: ${r.appHeapUsedMb}/${r.appHeapMaxMb} MB | " +
                        "Thermal: ${r.thermalState.label} (${r.batteryTempC}°C) | Battery: ${r.batteryPercent}% | Storage Free: ${r.freeStorageMb} MB"
                )
            }
            else -> TerminalExecutionResult(
                "Command '$cmd' is not a built-in workspace command. Switch to 'Termux Bridge' session to dispatch external runtimes (python3/node/bash) if Termux is installed.",
                127
            )
        }
    }

    private fun resolveSafe(root: File, rel: String): File? {
        val clean = rel.trimStart('/', '\\')
        val candidate = File(root, clean)
        val base = root.canonicalPath
        val target = candidate.canonicalPath
        return if (target == base || target.startsWith(base + File.separator)) candidate else null
    }
}

class TermuxBridge(private val context: Context) {
    fun isTermuxInstalled(): Boolean {
        return try {
            context.packageManager.getPackageInfo("com.termux", PackageManager.PackageInfoFlags.of(0))
            true
        } catch (_: Throwable) {
            runCatching {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo("com.termux", 0)
            }.isSuccess
        }
    }

    fun buildRunCommandIntent(executable: String, arguments: Array<String>, workDir: String? = null): Intent {
        return Intent("com.termux.RUN_COMMAND").apply {
            setClassName("com.termux", "com.termux.app.RunCommandService")
            putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/$executable")
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arguments)
            if (!workDir.isNullOrBlank()) {
                putExtra("com.termux.RUN_COMMAND_WORKDIR", workDir)
            }
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", false)
        }
    }

    fun dispatchToTermux(commandLine: String, authorized: Boolean): Result<String> {
        if (!authorized) {
            return Result.failure(IllegalStateException("Termux Bridge is disabled in Settings -> Termux Integration."))
        }
        if (!isTermuxInstalled()) {
            return Result.failure(IllegalStateException("Termux (com.termux) is not installed on this device."))
        }
        val tokens = commandLine.trim().split(Regex("\\s+"))
        val bin = tokens.firstOrNull().orEmpty()
        val args = tokens.drop(1).toTypedArray()
        return runCatching {
            val intent = buildRunCommandIntent(bin, args)
            context.startService(intent)
            "Dispatched '$commandLine' to Termux RUN_COMMAND service. Check Termux session for external process output."
        }.recoverCatching {
            // Fallback: open Termux app directly if background service start restricted
            val launch = context.packageManager.getLaunchIntentForPackage("com.termux")
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                "Opened Termux app (external RUN_COMMAND service permission not granted in Termux)."
            } else {
                throw it
            }
        }
    }

    val scriptTemplates: List<Pair<String, String>> = listOf(
        "Python Version & Env" to "python3 --version && pip list",
        "Node.js Version" to "node --version && npm --version",
        "Git Status" to "git status -sb",
        "Run Pytest" to "python3 -m pytest -q"
    )
}
