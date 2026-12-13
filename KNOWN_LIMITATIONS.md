# Known Limitations & Honest Operational Notes

1. **No Bundled Local Compilers or LLMs:** To keep runtime RAM and storage footprints safe on 3GB RAM / 32GB devices, DevOS does not bundle local GGUF LLMs, JDK, Python, or Node.js binaries. LLM inference uses your configured external API providers, and external runtimes (`python3`, `node`, `git`) require an authorized Termux installation on-device.
2. **Android Background Execution Constraints:** While `AgentExecutionService` uses an explicit `dataSync` Foreground Service and `WorkManager` checkpoints for task recovery, Android OEM battery savers (Doze / OEM task killers) can still suspend background execution if the device is idle, low on battery, or thermally throttled.
3. **MCP Transport Scope:** On-device Android sandboxing does not allow spawning arbitrary stdio server binaries directly; MCP connects via JSON-RPC 2.0 over HTTP/SSE (`http://` or `https://`) or local bridge endpoints.
4. **Local Workspace Git:** Built-in Git (`status`, `diff`, `commit`, `branch`, `log`) uses a pure-Kotlin workspace snapshot engine (`.devos-git/`) so it works without Termux. Full remote `git clone`/`push` over SSH requires Termux `git`.
5. **PDF Extraction Scope:** On-device PDF attachment reading extracts uncompressed ASCII text streams without heavy native PDF rendering libraries to preserve APK size and memory.
