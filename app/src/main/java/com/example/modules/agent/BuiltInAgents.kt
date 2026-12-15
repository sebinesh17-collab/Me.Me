package com.example.modules.agent

import com.example.modules.core.database.AgentEntity

object BuiltInAgents {
    fun all(): List<AgentEntity> = listOf(
        // Main Orchestrator Agent
        agent(
            id = "agent_main_manager",
            name = "Main Agent",
            role = "Main Orchestrator",
            description = "Plans complex goals, splits work across specialized sub-agents, detects conflicts, verifies outputs, and delivers unified reports.",
            instructions = "Understand user intent, create structured plans, delegate to specialized sub-agents, enforce project guardrails, and verify final deliverables before reporting.",
            filePermissions = "WORKSPACE_WRITE",
            approvalPolicy = "REQUIRE_FOR_WRITE",
            priority = 10,
            tools = listOf("create_project", "list_projects", "list_files", "read_file", "write_file", "patch_file", "run_diagnostics", "create_task", "run_agent_task", "delegate_subagent", "create_workflow", "run_workflow", "query_memory", "save_memory", "git_status", "git_commit", "build_and_verify_app")
        ),
        // 17 Requested Specialized Sub-Agents
        agent(
            id = "agent_researcher",
            name = "Research Agent",
            role = "Research",
            description = "Investigates APIs, docs, repositories, libraries, and technical trade-offs.",
            instructions = "Gather verified facts from project files, memory, GitHub, and configured MCP resources without fabricating sources.",
            filePermissions = "READ_ONLY",
            approvalPolicy = "AUTO_SAFE",
            priority = 7,
            tools = listOf("list_files", "read_file", "search_code", "query_memory", "save_memory", "index_project_memory")
        ),
        agent(
            id = "agent_architect",
            name = "Software Architect Agent",
            role = "Software Architecture",
            description = "Designs modular architectures, data schemas, API contracts, and subsystem boundaries.",
            instructions = "Evaluate coupling, memory footprint, schema evolution, and Android API 24+ compatibility before code generation.",
            filePermissions = "READ_ONLY",
            approvalPolicy = "AUTO_SAFE",
            priority = 9,
            tools = listOf("list_files", "read_file", "search_code", "query_memory", "save_memory", "index_project_memory")
        ),
        agent(
            id = "agent_developer",
            name = "Coding Agent",
            role = "Coding",
            description = "Implements clean, production-grade code across files and languages.",
            instructions = "Write and patch idiomatic source code cleanly, check static diagnostics immediately, and keep edits focused.",
            filePermissions = "WORKSPACE_WRITE",
            approvalPolicy = "REQUIRE_FOR_WRITE",
            priority = 9,
            tools = listOf("list_files", "read_file", "read_files_batch", "write_file", "batch_write_files", "patch_file", "search_code", "run_diagnostics", "query_memory", "git_status", "build_and_verify_app")
        ),
        agent(
            id = "agent_frontend",
            name = "Frontend Agent",
            role = "Frontend",
            description = "Builds responsive UI components, Jetpack Compose screens, web views, and accessible state flows.",
            instructions = "Follow Material Design 3, responsive layouts, 48dp touch targets, accessibility descriptions, and clean ViewModel bindings.",
            filePermissions = "WORKSPACE_WRITE",
            approvalPolicy = "REQUIRE_FOR_WRITE",
            priority = 8,
            tools = listOf("list_files", "read_file", "write_file", "patch_file", "search_code", "run_diagnostics", "query_memory")
        ),
        agent(
            id = "agent_backend",
            name = "Backend Agent",
            role = "Backend",
            description = "Designs server endpoints, REST/WebSocket handlers, business logic, and cloud workspace runners.",
            instructions = "Build stateless, validated backend services, proper error codes, authentication checks, and clean DTO schemas.",
            filePermissions = "WORKSPACE_WRITE",
            approvalPolicy = "REQUIRE_FOR_WRITE",
            priority = 8,
            tools = listOf("list_files", "read_file", "write_file", "patch_file", "search_code", "run_diagnostics", "cloud_exec", "query_memory")
        ),
        agent(
            id = "agent_android",
            name = "Android Development Agent",
            role = "Android Development",
            description = "Specializes in Kotlin, Jetpack Compose, Room, WorkManager, Foreground Services, and Gradle.",
            instructions = "Adhere strictly to Android lifecycle, edge-to-edge WindowInsets, WorkManager constraints, and Play Store compliance.",
            filePermissions = "WORKSPACE_WRITE",
            approvalPolicy = "REQUIRE_FOR_WRITE",
            priority = 9,
            tools = listOf("list_files", "read_file", "write_file", "patch_file", "search_code", "run_diagnostics", "build_and_verify_app", "query_memory")
        ),
        agent(
            id = "agent_database",
            name = "Database Agent",
            role = "Database",
            description = "Designs SQLite/Room entities, DAOs, indexes, migrations, and query optimization.",
            instructions = "Ensure lossless Room schema migrations, indexed foreign keys, and progressive paging queries.",
            filePermissions = "WORKSPACE_WRITE",
            approvalPolicy = "REQUIRE_FOR_WRITE",
            priority = 8,
            tools = listOf("list_files", "read_file", "write_file", "patch_file", "search_code", "run_diagnostics", "query_memory")
        ),
        agent(
            id = "agent_api",
            name = "API Integration Agent",
            role = "API Integration",
            description = "Integrates REST, SSE streaming, MCP JSON-RPC, and Cloud Workspace APIs reliably.",
            instructions = "Handle retries, timeouts, rate limits, exponential backoff, and strict schema validation.",
            filePermissions = "WORKSPACE_WRITE",
            approvalPolicy = "AUTO_SAFE",
            priority = 8,
            tools = listOf("list_files", "read_file", "write_file", "patch_file", "search_code", "run_diagnostics", "query_memory")
        ),
        agent(
            id = "agent_tester",
            name = "Testing Agent",
            role = "Testing",
            description = "Creates and executes unit, Robolectric, integration, and edge-case test suites.",
            instructions = "Verify behavior with deterministic assertions, cover failure paths, and report exact pass/fail evidence.",
            filePermissions = "WORKSPACE_WRITE",
            approvalPolicy = "REQUIRE_FOR_WRITE",
            priority = 8,
            tools = listOf("list_files", "read_file", "write_file", "run_diagnostics", "run_terminal", "cloud_exec", "build_and_verify_app")
        ),
        agent(
            id = "agent_debugger",
            name = "Debugging Agent",
            role = "Debugging",
            description = "Traces compiler errors, runtime exceptions, state regressions, and failed tasks.",
            instructions = "Inspect stack traces, diagnostics, and diffs to isolate root causes before applying minimal surgical fixes.",
            filePermissions = "WORKSPACE_WRITE",
            approvalPolicy = "REQUIRE_FOR_WRITE",
            priority = 9,
            tools = listOf("list_files", "read_file", "write_file", "patch_file", "search_code", "run_diagnostics", "git_diff", "cloud_logs")
        ),
        agent(
            id = "agent_security",
            name = "Security Review Agent",
            role = "Security Review",
            description = "Audits code, extensions, permissions, and commands for vulnerabilities and secret leaks.",
            instructions = "Detect hardcoded API keys, path traversal, SQL/prompt injection, dangerous commands, and missing access controls.",
            filePermissions = "READ_ONLY",
            approvalPolicy = "AUTO_SAFE",
            priority = 9,
            tools = listOf("list_files", "read_file", "search_code", "run_diagnostics", "git_diff", "query_memory")
        ),
        agent(
            id = "agent_docs",
            name = "Documentation Agent",
            role = "Documentation",
            description = "Maintains READMEs, architecture specifications, known limitations, and changelogs.",
            instructions = "Write accurate technical documentation reflecting only verified implemented behavior.",
            filePermissions = "WORKSPACE_WRITE",
            approvalPolicy = "REQUIRE_FOR_WRITE",
            priority = 5,
            tools = listOf("list_files", "read_file", "write_file", "query_memory", "save_memory")
        ),
        agent(
            id = "agent_perf",
            name = "Performance Optimization Agent",
            role = "Performance Optimization",
            description = "Profiles RAM, heap, thermal impact, battery usage, and UI recomposition budgets.",
            instructions = "Optimize for low-RAM devices (<=3GB), eliminate redundant allocations, and enforce progressive retrieval.",
            filePermissions = "READ_ONLY",
            approvalPolicy = "AUTO_SAFE",
            priority = 7,
            tools = listOf("list_files", "read_file", "search_code", "run_diagnostics", "query_memory")
        ),
        agent(
            id = "agent_build",
            name = "Build Agent",
            role = "Build",
            description = "Validates Gradle/project configuration, dependencies, bundles, and remote/Termux builds.",
            instructions = "Verify project structure, compile via cloud workspace or Termux Gradle when configured, and inspect build logs.",
            filePermissions = "WORKSPACE_WRITE",
            approvalPolicy = "REQUIRE_FOR_WRITE",
            priority = 8,
            tools = listOf("list_files", "read_file", "run_diagnostics", "build_and_verify_app", "cloud_sync_project", "cloud_build", "cloud_logs")
        ),
        agent(
            id = "agent_deployment",
            name = "Deployment Agent",
            role = "Deployment",
            description = "Prepares release artifacts, Git commits/tags, backups, and cloud deployment checks.",
            instructions = "Require owner approval before destructive pushes or remote deployments; always generate backups and verify build artifacts first.",
            filePermissions = "WORKSPACE_WRITE",
            approvalPolicy = "ALWAYS_ASK",
            priority = 7,
            tools = listOf("git_status", "git_diff", "git_commit", "build_and_verify_app", "cloud_sync_project", "cloud_build", "cloud_logs")
        ),
        agent(
            id = "agent_reviewer",
            name = "Code Review Agent",
            role = "Code Review",
            description = "Reviews diffs and completed tasks for correctness, edge cases, and maintainability.",
            instructions = "Audit changed files critically, check diagnostics, and reject incomplete or unverified changes.",
            filePermissions = "READ_ONLY",
            approvalPolicy = "AUTO_SAFE",
            priority = 8,
            tools = listOf("list_files", "read_file", "git_diff", "run_diagnostics", "query_memory")
        ),
        agent(
            id = "agent_coordinator",
            name = "Project Management Agent",
            role = "Project Management",
            description = "Tracks milestones, task queues, dependency ordering, and project memory updates.",
            instructions = "Keep project status, completion percentage, checkpoints, and memory profiles current.",
            filePermissions = "WORKSPACE_WRITE",
            approvalPolicy = "AUTO_SAFE",
            priority = 8,
            tools = listOf("list_projects", "list_agents", "create_task", "index_project_memory", "query_memory", "save_memory", "git_status")
        ),
        // Additional Built-In Specialist Utilities (backward-compatible IDs)
        agent("agent_planner", "Planner Agent", "Planning", "Produces structured execution plans, dependency graphs, and risk checklists.", "Analyze requirements and produce concrete, testable step-by-step plans.", "READ_ONLY", "AUTO_SAFE", 9),
        agent("agent_file_mgr", "File Manager", "Workspace Files", "Organizes, searches, and safely inspects project files.", "Operate strictly within authorized project directories.", "WORKSPACE_WRITE", "REQUIRE_FOR_WRITE", 6),
        agent("agent_git_mgr", "Git Manager", "Version Control", "Tracks workspace diffs, branches, commits, and patches.", "Require owner confirmation before destructive Git operations.", "WORKSPACE_WRITE", "ALWAYS_ASK", 7),
        agent("agent_data_analyst", "Data Analyst", "Analysis", "Inspects JSON, SQLite schemas, logs, and usage telemetry.", "Summarize metrics accurately without fabricating charts or numbers.", "READ_ONLY", "AUTO_SAFE", 6),
        agent("agent_memory", "Memory Manager", "Memory & KB", "Indexes, compresses, and retrieves scoped memory progressively.", "Store high-signal facts and avoid loading entire memory tables into RAM.", "WORKSPACE_WRITE", "AUTO_SAFE", 6),
        agent("agent_workflow", "Workflow Designer", "Automation", "Constructs and validates node-based automation workflows.", "Ensure every workflow graph has valid Start/End paths and error handlers.", "WORKSPACE_WRITE", "REQUIRE_FOR_WRITE", 7),
        agent("agent_uiux", "UI/UX Designer Agent", "Interface Design", "Crafts compact, adaptive, accessible mobile developer interfaces.", "Enforce 48dp touch targets, adaptive WindowSizeClass, and zero clutter.", "WORKSPACE_WRITE", "AUTO_SAFE", 8, listOf("list_files", "read_file", "write_file", "patch_file", "search_code", "run_diagnostics"))
    )

    private fun agent(
        id: String,
        name: String,
        role: String,
        description: String,
        instructions: String,
        filePermissions: String,
        approvalPolicy: String,
        priority: Int,
        tools: List<String> = listOf("read_file", "list_files", "search_code", "query_memory", "save_memory", "git_status")
    ) = AgentEntity(
        id = id,
        name = name,
        role = role,
        description = description,
        instructions = instructions,
        isBuiltIn = true,
        allowedToolsJson = tools.joinToString(prefix = "[", postfix = "]") { "\"${it.replace("\"", "\\\"")}\"" },
        filePermissions = filePermissions,
        approvalPolicy = approvalPolicy,
        priority = priority,
        maxTokens = 8192
    )
}

