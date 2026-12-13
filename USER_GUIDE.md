# DevOS — Owner User Guide & Build Instructions

## Build & Test Instructions
1. Open the project in Android Studio or run via Gradle wrapper:
   - Debug APK: `./gradlew :app:assembleDebug`
   - Unit & Robolectric Tests: `./gradlew :app:testDebugUnitTest`
2. Minimum Android version: Android 8.0 (API 26+ recommended; template `minSdk = 24`).

## Quick Start
1. **Configure an AI Provider:** Tap the Settings gear icon -> **Add Provider**. Choose OpenAI, Anthropic Claude, Google Gemini, NVIDIA NIM, OpenRouter, or a Custom OpenAI-compatible URL, paste your personal API key (encrypted with Android Keystore), and tap **Test Connection**.
2. **Chat Workstation:** Switch between 10 Chat Modes, attach images or documents (PDF/text), toggle **Agent Mode**, or tap **Open in Code Editor** on any generated code block.
3. **Agents & Teams:** Open **Agents** to run any of the 20 built-in agents, build custom agents, or execute sequential multi-agent teams.
4. **Projects & Autonomous Execution:** Create an isolated workspace in **Projects**, import files, or run the **Autonomous Project Execution** pipeline.
5. **DevTools:** Use the multi-tab **Code Editor**, path-confined **Local Shell** or **Termux Bridge**, **Git & GitHub** inspector, **GitHub Skills Marketplace** (with mandatory pre-install security review), and **Plugins & MCP** JSON-RPC client.
6. **Owner Control Center:** Tap the top-bar status pill (`RAM · Thermal`) anytime to pause all tasks, resume safe tasks, trigger Emergency Stop, or clean caches via Storage Guardian.
