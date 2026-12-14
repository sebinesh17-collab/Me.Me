# Personal AI Developer OS (DevOS) — Autonomous AI Agent Platform Architecture

## 1. Phase 1 Codebase Inspection & Upgrade Summary
- **Existing Architecture Preserved:** Built on `com.example` (`applicationId = "com.aistudio.devos.krmvqp"`), Kotlin + Jetpack Compose + Material 3, Room local persistence, Android Keystore (`AES/GCM/NoPadding`), OkHttp SSE/REST networking, Navigation Compose (`@Serializable` type-safe routes), and `WorkstationViewModel` / `ChatViewModel` backed by `AppContainer`.
- **Upgraded Capabilities Integrated Across 12 Phases:**
  1. **Continuous Background Execution Engine (`modules.background`):** `dataSync` `ForegroundService` (`START_REDELIVER_INTENT`), WorkManager `AgentBackgroundWorker` & `TaskRecoveryWorker` with exponential backoff and battery/network constraints, `WorkflowScheduleWorker` for periodic automation, and Play-compliant `BootRecoveryReceiver` (`RECEIVE_BOOT_COMPLETED`).
  2. **Chat-to-Project Development Engine (`modules.chat`, `modules.project`):** 11-stage autonomous execution protocol (`UNDERSTAND -> PLAN -> DELEGATE -> EXECUTE -> INSPECT -> TEST -> DEBUG -> IMPROVE -> VERIFY -> SAVE -> REPORT`), real project file creation/patching/deletion with backups, dependency detection, Git commits, and inline file/task/approval actions in Chat.
  3. **Multi-Agent Orchestration & 17 Specialized Sub-Agents (`modules.agent`, `modules.orchestrator`):** Main Agent (`Main Orchestrator`) coordinating 17+ specialized sub-agents (Research, Software Architect, Coding, Frontend, Backend, Android Development, Database, API Integration, Testing, Debugging, Security Review, Documentation, Performance Optimization, Build, Deployment, Code Review, Project Management) plus additional built-ins and unlimited custom agents.
  4. **Centralized Sub-Agent Execution API & Provider Failover (`modules.orchestrator`, `modules.modelrouter`, `modules.aiprovider`):** `registerAgent`, `executeAgent`, `assignTask`, `delegateTask`, `executeMultipleAgents`, `monitorExecution`, `receiveResults`, `retryFailedTask`, `cancelExecution`, `pauseTask`, `resumeSafeTasks`, `shareApprovedProjectContext`, and ordered fallback provider routing (`selectModelChain`) across OpenAI, Anthropic, Gemini, NVIDIA NIM, OpenRouter, and Custom endpoints.
  5. **Cloud Coding Workspace (`modules.cloud`):** Authenticated REST/HTTP workspace client supporting remote file sync, remote terminal/code execution, dependency installation, build/test pipelines, Git sync, artifact metadata, encrypted bearer tokens & env vars, and session recovery.
  6. **Autonomous Task Loop Guards & Project Memory (`modules.chat`, `modules.memory`, `modules.project`):** Max iteration/time/token/retry budgets, duplicate tool-call detection, human approval gates for risky operations, and auto-indexed `ProjectMemoryProfileEntity` architecture/dependency/bug tracking.
  7. **Advanced Workflow Engine (`modules.workflow`, `modules.workflowbuilder`):** Sequential and RAM-bounded limited-parallel branch execution, conditional routing, retry nodes, pause/resume approval gates, local shell/file/git/subagent nodes, workflow scheduling, duplication, and JSON import/export.
  8. **Real-Time Monitoring Dashboard (`modules.notification`, `modules.resource`):** Live active/idle agent counts, running/paused/completed/failed task timelines, CPU load, RAM, heap, thermal state, battery %, network transport, Cloud connection status, API token/cost usage, and execution logs.

## 2. Subsystem Map (41 Modules under `com.example.modules.*`)
1. `core` (`app-core`): `AppContainer`, `WorkstationViewModel`, `DevOSDatabase` (v2), `FeatureImplementationTracker`.
2. `designsystem` (`design-system`): Deep graphite Material 3 theme, `IBM Plex Sans` + `JetBrains Mono`, technical surface primitives.
3. `navigation` (`navigation-engine`): Adaptive `NavigationBar` (Compact) / `NavigationRail` (Medium/Expanded) + type-safe Navigation Compose routes.
4. `chat` (`chat-engine`): Streaming SSE chat, 10 modes, 11-stage autonomous multi-step tool loop, provider failover, approval gates, branching, attachments, voice/TTS, export.
5. `aiprovider` (`ai-provider-engine`): Real OkHttp SSE adapters for OpenAI, Anthropic Claude, Google Gemini, NVIDIA NIM, OpenRouter, and Custom OpenAI-compatible endpoints.
6. `modelrouter` (`model-router`): Mode-, capability-, rate-limit-, and cost-aware routing with ordered fallback chains (`selectModelChain`) and owner override.
7. `agent`, `orchestrator`, `agentbuilder`: Main Agent + 17+ specialized Sub-Agents, Centralized Execution API, tool permissions, I/O validation, and checkpointed recovery.
8. `skills`, `skillmarketplace`: `SKILL.md` frontmatter parser, progressive disclosure, GitHub REST search, raw/ZIP inspection, security review gate.
9. `plugins`, `extension`: Manifest compatibility validator & least-privilege per-plugin permission matrix.
10. `mcp`: JSON-RPC 2.0 MCP client over HTTP/SSE (`initialize`, `tools/list`, `tools/call`, `resources/list`, `resources/read`, `prompts/list`).
11. `workflow`, `workflowbuilder`: Interactive drag-and-drop node canvas (25 node types), limited-parallel branching, retry/approval/subagent nodes, scheduling, duplicate, JSON import/export.
12. `background`, `scheduler`, `checkpoint`: `dataSync` ForegroundService + `WorkManager` `AgentBackgroundWorker`, `TaskRecoveryWorker`, `WorkflowScheduleWorker`, `BootRecoveryReceiver`, and Room `TaskCheckpointEntity`.
13. `resource`, `thermal`, `battery`, `storage`: Live RAM, CPU load, heap, thermal (`NORMAL/WARM/HOT/CRITICAL/RECOVERY`), battery, network transport, and Storage Guardian cleanup.
14. `memory`, `knowledge`: Scoped SQLite progressive retrieval, auto-indexed `ProjectMemoryProfileEntity`, and memory compression.
15. `project`, `filemanager`, `workspace`, `codeeditor`: Path-confined workspaces, dependency/framework scanner, auto-backups, SAF import, multi-tab code editor with syntax highlighting, diff, and static diagnostics.
16. `terminal`, `termux`: Path-confined local workspace shell + optional `com.termux.RUN_COMMAND` bridge.
17. `git`, `github`: Local workspace snapshot VCS (`status`, `diff`, `commit`, `branch`, `log`) + GitHub REST API inspector.
18. `cloud` (`cloud-workspace`): Authenticated remote cloud workspace REST client, remote terminal/build/test/git runner, Keystore-encrypted auth tokens & env vars.
19. `security`, `notification`, `monitoring`, `analytics`, `backup`, `testing`: Android Keystore AES-GCM, PBKDF2 owner PIN lock, Real-Time Monitoring Dashboard & Control Center, API usage ledger, JSON backup/restore, Robolectric & JVM tests.
