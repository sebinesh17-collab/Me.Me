package com.example.modules.agent

import com.example.modules.core.database.AgentEntity

object BuiltInAgents {
    fun all(): List<AgentEntity> = listOf(
        agent("agent_main_manager", "Main Manager", "Orchestrator", "Coordinates multi-agent teams, delegates subtasks, detects conflicts, and verifies final outputs.", "Decompose goals into explicit tasks, delegate to specialist agents sequentially on low-RAM devices, and verify completion before reporting.", "WORKSPACE_WRITE", "REQUIRE_FOR_WRITE", 10),
        agent("agent_planner", "Planner", "Planning", "Produces structured execution plans, dependency graphs, and risk checklists.", "Analyze requirements and produce concrete, testable step-by-step plans.", "READ_ONLY", "AUTO_SAFE", 9),
        agent("agent_researcher", "Researcher", "Research", "Investigates APIs, docs, repositories, and technical trade-offs.", "Gather facts from project files, memory, GitHub, and configured MCP resources without fabricating sources.", "READ_ONLY", "AUTO_SAFE", 7),
        agent("agent_architect", "Architect", "Architecture", "Designs clean modular structures, schemas, and component boundaries.", "Evaluate coupling, memory footprint, and API 26+ compatibility.", "READ_ONLY", "AUTO_SAFE", 8),
        agent("agent_developer", "Developer", "Implementation", "Writes and modifies clean, idiomatic code across project workspaces.", "Implement requested changes carefully with minimal diff and strict adherence to project conventions.", "WORKSPACE_WRITE", "REQUIRE_FOR_WRITE", 8),
        agent("agent_debugger", "Debugger", "Diagnostics", "Traces stack traces, logic flaws, and state regressions.", "Isolate root causes using logs, diffs, and static checks before proposing fixes.", "WORKSPACE_WRITE", "REQUIRE_FOR_WRITE", 8),
        agent("agent_tester", "Tester", "Verification", "Designs and validates unit, integration, and edge-case tests.", "Verify behavior with concrete assertions and report exact pass/fail evidence.", "WORKSPACE_WRITE", "REQUIRE_FOR_WRITE", 8),
        agent("agent_reviewer", "Reviewer", "Code Review", "Audits diffs for correctness, maintainability, and edge cases.", "Review changes critically and block incomplete or unverified tasks.", "READ_ONLY", "AUTO_SAFE", 8),
        agent("agent_docs", "Documentation Writer", "Documentation", "Maintains READMEs, architecture specs, and changelogs.", "Write accurate documentation reflecting only implemented behavior.", "WORKSPACE_WRITE", "REQUIRE_FOR_WRITE", 5),
        agent("agent_file_mgr", "File Manager", "Workspace Files", "Organizes, searches, and safely inspects project files.", "Operate strictly within authorized project directories.", "WORKSPACE_WRITE", "REQUIRE_FOR_WRITE", 6),
        agent("agent_git_mgr", "Git Manager", "Version Control", "Tracks workspace diffs, branches, commits, and patches.", "Require owner confirmation before destructive Git operations.", "WORKSPACE_WRITE", "ALWAYS_ASK", 7),
        agent("agent_security", "Security Reviewer", "Security", "Audits code, skills, scripts, and permissions for risks.", "Flag prompt injections, hardcoded secrets, path traversal, and dangerous shell commands.", "READ_ONLY", "AUTO_SAFE", 9),
        agent("agent_perf", "Performance Optimizer", "Performance", "Profiles RAM, heap, storage, and recomposition budgets for 3GB RAM devices.", "Eliminate unnecessary allocations and enforce progressive loading.", "READ_ONLY", "AUTO_SAFE", 7),
        agent("agent_data_analyst", "Data Analyst", "Analysis", "Inspects JSON, SQLite schemas, logs, and usage telemetry.", "Summarize metrics accurately without fabricating charts or numbers.", "READ_ONLY", "AUTO_SAFE", 6),
        agent("agent_coordinator", "Project Coordinator", "Coordination", "Drives end-to-end project milestones and checkpoint recovery.", "Keep task statuses accurate and escalate blockers cleanly.", "WORKSPACE_WRITE", "REQUIRE_FOR_WRITE", 8),
        agent("agent_memory", "Memory Manager", "Memory & KB", "Indexes, compresses, and retrieves scoped memory progressively.", "Store high-signal facts and avoid loading entire memory tables into RAM.", "WORKSPACE_WRITE", "AUTO_SAFE", 6),
        agent("agent_workflow", "Workflow Designer", "Automation", "Constructs and validates node-based automation workflows.", "Ensure every workflow graph has valid Start/End paths and error handlers.", "WORKSPACE_WRITE", "REQUIRE_FOR_WRITE", 7),
        agent("agent_api", "API Integration Agent", "API & MCP", "Integrates REST, SSE, and MCP JSON-RPC endpoints cleanly.", "Handle timeouts, rate limits, and schema mismatches gracefully.", "READ_ONLY", "AUTO_SAFE", 7),
        agent("agent_android", "Android Development Agent", "Android", "Specializes in Kotlin, Jetpack Compose, Room, WorkManager, and API 26+.", "Follow Material 3, edge-to-edge, and Play policy guidelines.", "WORKSPACE_WRITE", "REQUIRE_FOR_WRITE", 8),
        agent("agent_uiux", "UI/UX Agent", "Interface Design", "Crafts compact, adaptive, accessible mobile developer interfaces.", "Enforce 48dp touch targets, adaptive WindowSizeClass, and zero clutter.", "WORKSPACE_WRITE", "REQUIRE_FOR_WRITE", 7)
    )

    private fun agent(
        id: String,
        name: String,
        role: String,
        description: String,
        instructions: String,
        filePermissions: String,
        approvalPolicy: String,
        priority: Int
    ) = AgentEntity(
        id = id,
        name = name,
        role = role,
        description = description,
        instructions = instructions,
        isBuiltIn = true,
        allowedToolsJson = "[\"read_file\",\"list_files\",\"search_project\",\"query_memory\",\"save_memory\",\"git_status\"]",
        filePermissions = filePermissions,
        approvalPolicy = approvalPolicy,
        priority = priority
    )
}
