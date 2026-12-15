# DevOS — Autonomous AI Agent Development Platform Guide

## Build & Test Instructions
1. Open the project in Android Studio or run via Gradle wrapper:
   - Debug APK: `./gradlew :app:assembleDebug`
   - Unit & Robolectric Tests: `./gradlew :app:testDebugUnitTest`
2. Minimum Android version: Android 7.0 (`minSdk = 24`, recommended Android 8.0+ / API 26+).

## Core Platform Capabilities

### 1. Live Provider API Model Discovery & Selection
- Add your OpenAI, Anthropic Claude, Google Gemini, NVIDIA NIM, OpenRouter, or Custom OpenAI-compatible key in **Settings -> Add Provider**.
- DevOS automatically calls each provider's live `/models` API on Save/Test (and on demand via **Sync Models** or **Fetch API** in the searchable Chat Model Picker) to populate available chat/coding models with tier, context window, and capability metadata.

### 2. Chat-to-Project Development Engine & Endless Loop (∞)
- **Endless Autonomous Loop (`∞ Endless`):** Runs continuously with automatic rolling context compaction (saving wave checkpoints to SQLite Memory) until 100% of multi-file platform work, diagnostics, git commit, and verification complete or the owner presses **Stop**.
- **Full Workspace Read & Write:** AI tools support paginated full-directory listing (`list_files`), full file slicing (`read_file`), multi-file batch reads (`read_files_batch`), atomic multi-file writes (`batch_write_files`), patches (`patch_file`), and verification (`run_diagnostics`, `build_and_verify_app`).
- **Google AI Studio-Style Live Console:** Watch real-time `PLAN -> READ -> CODE -> TEST -> VERIFY` stages, streaming thought output, elapsed timer, and clickable modified file pills directly in Chat.
- **Research Upload & 24/7 Queue:** Tap **Research** to upload spec files directly into `research/` in the active workspace, and open **24/7 Queue** to queue prompts for continuous background execution.

### 3. 24/7 Background Execution, 1% Battery Override & Reboot Recovery
- **1% Battery Persistence Override (enabled by default in Settings):** Removes WorkManager low-battery deferral and allows autonomous agents/workers to keep running down to 1% battery (subject to device thermal `CRITICAL` safety and Android OS battery optimization settings). Use **Settings -> Open Android Battery Settings** to whitelist DevOS from aggressive OEM battery savers.
- **Auto-Recovery After Reboot/Restart:** `BootRecoveryReceiver` listens for `BOOT_COMPLETED`, `LOCKED_BOOT_COMPLETED`, `QUICKBOOT_POWERON`, and `MY_PACKAGE_REPLACED` and schedules `TaskRecoveryWorker` + `AgentBackgroundWorker` via `WorkManager` with timeout-bounded `PARTIAL_WAKE_LOCK` to automatically resume unfinished agent tasks and 24/7 queued coding prompts.

### 4. Multi-Agent Orchestration & Visual Workflows
- Includes **Main Agent** (orchestrator) plus **17 specialized Sub-Agents** and 7 utility agents (25 built-in agents total), delegation (`delegate_subagent`), sequential & limited-parallel teams, and 25-node visual DAG workflows.

### 5. Cloud Coding Workspace & Owner Control Center
- Connect HTTPS/local containers under **DevTools -> Cloud** for remote `./gradlew assembleDebug` / test runs.
- Tap the topbar telemetry pill anytime to inspect active agents, 24/7 queue status, battery, RAM, thermal state, API cost/tokens, and task controls.
