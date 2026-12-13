# Personal AI Developer OS (DevOS) — Architecture

## 1. Design Principles
- **Mobile-First, Low-RAM Optimized (3GB RAM / Android 8.0+):** External HTTP/SSE AI inference with local SQLite/Room persistence, sequential default agent execution, bounded bitmap downsampling, and progressive memory/skill retrieval.
- **No Cloud Server Required:** Runs standalone on-device with owner-supplied personal API keys encrypted via Android Keystore (`AES/GCM/NoPadding`).
- **Zero-Trust Extension & Command Handling:** Downloaded `SKILL.md` manifests, scripts, plugins, MCP tools, and dangerous terminal commands are statically scanned and gated behind explicit owner confirmation.

## 2. Subsystem Map (39 Modules under `com.example.modules.*`)
1. `core` (`app-core`): `AppContainer`, `WorkstationViewModel`, `DevOSDatabase`, `FeatureImplementationTracker`.
2. `designsystem` (`design-system`): Deep graphite Material 3 theme, `IBM Plex Sans` + `JetBrains Mono`, technical surface primitives.
3. `navigation` (`navigation-engine`): Adaptive `NavigationBar` (Compact) / `NavigationRail` (Medium/Expanded) + type-safe Navigation Compose routes.
4. `chat` (`chat-engine`): Streaming chat, 10 modes, branching, attachments (`PickVisualMedia`, SAF), voice/TTS, Markdown code blocks, export.
5. `aiprovider` (`ai-provider-engine`): Real OkHttp SSE adapters for OpenAI, Anthropic Claude, Google Gemini, NVIDIA NIM, OpenRouter, and Custom OpenAI-compatible endpoints.
6. `modelrouter` (`model-router`): Mode-, capability-, rate-limit-, and cost-aware routing with owner override.
7. `agent`, `orchestrator`, `agentbuilder`: 20 built-in specialist agents, custom Agent Builder, sequential Team Builder, checkpointed execution.
8. `skills`, `skillmarketplace`: `SKILL.md` frontmatter parser, progressive disclosure, GitHub REST search, raw/ZIP inspection, security review gate.
9. `plugins`, `extension`: Manifest compatibility validator & least-privilege per-plugin permission matrix.
10. `mcp`: JSON-RPC 2.0 MCP client over HTTP/SSE (`initialize`, `tools/list`, `tools/call`, `resources/list`, `resources/read`, `prompts/list`).
11. `workflow`, `workflowbuilder`: Interactive drag-and-drop node canvas (25 node types), graph validator, live step tracing, JSON export.
12. `background`, `scheduler`, `checkpoint`: `dataSync` ForegroundService + `WorkManager` `TaskRecoveryWorker` + Room `TaskCheckpointEntity`.
13. `resource`, `thermal`, `battery`, `storage`: Live RAM/heap/thermal/battery/storage telemetry, `NORMAL/WARM/HOT/CRITICAL/RECOVERY` state machine, Storage Guardian cleanup.
14. `memory`, `knowledge`: Scoped SQLite progressive retrieval + memory compression.
15. `project`, `filemanager`, `workspace`, `codeeditor`: Path-confined workspaces, SAF import, multi-tab code editor with syntax highlighting, diff, and static diagnostics.
16. `terminal`, `termux`: Path-confined local workspace shell + optional `com.termux.RUN_COMMAND` bridge.
17. `git`, `github`: Local workspace snapshot VCS (`status`, `diff`, `commit`, `branch`, `log`) + GitHub REST API inspector.
18. `security`, `notification`, `analytics`, `backup`, `testing`: Android Keystore encryption, PBKDF2 owner PIN lock, Owner Control Center, API usage ledger, JSON backup/restore, Robolectric & JVM tests.
