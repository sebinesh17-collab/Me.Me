# DevOS — Autonomous AI Agent Development Platform Guide

## Build & Test Instructions
1. Open the project in Android Studio or run via Gradle wrapper:
   - Debug APK: `./gradlew :app:assembleDebug`
   - Unit & Robolectric Tests: `./gradlew :app:testDebugUnitTest`
2. Minimum Android version: Android 7.0 (`minSdk = 24`, recommended Android 8.0+ / API 26+).

## Core Platform Capabilities

### 1. Chat-to-Project Development Engine & Approval Gates
- Configure one or more AI providers in **Settings -> Add Provider** (OpenAI, Anthropic Claude, Google Gemini, NVIDIA NIM, OpenRouter, or any Custom OpenAI-compatible URL). API keys are encrypted locally using Android Keystore AES-GCM.
- **Model Router & Automatic Failover:** DevOS automatically routes requests by chat mode and falls back through enabled secondary providers/models on HTTP errors, timeouts, or rate limits.
- **11-Stage Autonomous Agent Mode:** Enable **Agent Mode** in Chat to plan tasks, inspect existing files and Project Memory, create folders/files, patch source code, create automatic pre-delete backups, commit to workspace Git, index architecture memory, and package verification bundles.
- **Owner Approval Gates & Live Controls:** Risky operations (`delete_file`, `run_terminal`, `git_commit`, `cloud_exec`, `cloud_build`) pause and prompt for explicit owner **Approve** or **Deny** directly in Chat. Quick chips let you **Pause**, **Resume**, or **Cloud Sync** anytime.

### 2. Multi-Agent Orchestration & Centralized Execution API
- Includes **Main Agent** (orchestrator) plus **17 specialized Sub-Agents** (Research, Software Architect, Coding, Frontend, Backend, Android Development, Database, API Integration, Testing, Debugging, Security Review, Documentation, Performance Optimization, Build, Deployment, Code Review, Project Management) and 7 built-in utility agents (25 built-in agents total).
- Supports creating custom agents, tool permission policies, agent priority, task delegation (`delegate_subagent`), `Sequential` or RAM-bounded `Limited Parallel` teams, duplicate-task guards, time budgets, and automatic error-diagnosis retry (`Retry` on failed tasks).

### 3. Continuous Background Execution Engine
- `AgentExecutionService` runs a `dataSync` Foreground Service with `START_REDELIVER_INTENT`, live notification progress, active queue polling, and `onTrimMemory` protection.
- `AgentBackgroundWorker` and `WorkflowScheduleWorker` use `WorkManager` to persist retries, process queued/interrupted agent tasks, and execute scheduled workflows.
- `BootRecoveryReceiver` inspects unfinished tasks on device reboot and schedules safe WorkManager recovery cleanly within Android 14+/15+ background restrictions.

### 4. Cloud Coding Workspace (`DevTools -> Cloud`)
- Connect an external cloud runner or remote container over **HTTPS** (or `http://localhost` / `127.0.0.1` / `10.0.2.2` for local dev). Auth tokens and environment variables are encrypted with Android Keystore.
- Expected Cloud Runner REST API contract:
  - `GET /api/health`
  - `POST /api/workspaces/{id}/files/sync` & `GET /api/workspaces/{id}/files`
  - `POST /api/workspaces/{id}/exec`
  - `POST /api/workspaces/{id}/build`
  - `POST /api/workspaces/{id}/test`
  - `POST /api/workspaces/{id}/git`
  - `GET /api/workspaces/{id}/logs`

### 5. Advanced Workflow Engine & Project Memory Index
- **Workflows:** Visual node graph supporting `CONDITIONAL` branching, RAM-bounded limited-parallel fan-out, `RETRY` nodes, `APPROVAL` pause/resume gates, local `FILE_INPUT`/`FILE_OUTPUT`/`SHELL_COMMAND`, `SUBAGENT` delegation, `Duplicate`, 60-minute `WorkManager` scheduling, and JSON Import/Export.
- **Project Memory Auto-Indexing:** Automatically scans workspace languages, frameworks, dependencies, build configs, static bugs, and completion percentage (`Projects -> Re-Index`).

### 6. Real-Time Monitoring Dashboard (`Owner Control Center`)
- Tap the status pill in the top bar anytime to monitor active vs. idle agents, queued/running/paused/failed/completed task counts, background service & WorkManager health (with **Run Queue** trigger), CPU load estimate, network transport, RAM, JVM heap, battery, thermal state, cloud workspace connection status, API token/cost usage, and inline **Retry** / **Approve** task controls.
