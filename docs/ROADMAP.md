# Pocket Agy — Master Implementation Roadmap

This roadmap sequences development from our verified **Phase 0 scaffold** through a daily-driver **V1.0** release and **Phase 2 (V1.1)** expansion.

---

## Phase 0 — Foundation Scaffold & Contracts (Current Session)

- [x] Research Antigravity 2.0 legal local surfaces (`Sidecar`, `ConversationService`, `agentapi --as-user`, `transcript.jsonl`, `~/.gemini/config/projects/*.json`, `agy acp`, `agy models`, `agy usage --json`)
- [x] Establish repository governance (`AGENTS.md`, `.agents/rules/`, `README.md`)
- [x] Author architecture, UI/UX spec, and wire contracts (`docs/`, `protocol/`)
- [x] Scaffold and locally verify TypeScript Host Bridge (`bridge/`) with passing Vitest suite + Antigravity Sidecar installer
- [x] Scaffold self-contained Native Kotlin + Jetpack Compose + Material 3 Android app (`android/`) compatible with AI Studio Build Mode & GitHub Actions
- [x] Add `.github/workflows/` CI for Bridge tests and zero-local-SDK Android APK compilation
- [x] Initialize git (`main`) via `git-personal` (`SignHolo`) and link private GitHub repository `SignHolo/Pocket-Agy`

---

## Phase 1 — Host Bridge: Live Antigravity 2.0 First-Class Engine (`bridge/`)

**Goal**: Make `http://192.168.1.6:7842` a rock-solid, Sidecar-managed gateway to your live Antigravity 2.0 Desktop App.

1. **Auth & Pairing Hardening**
   - [x] Persistent SHA-256 device token store in `ANTIGRAVITY_EXECUTABLE_DATA_DIR/devices.json` (with revocation endpoint & device list).
   - [x] Interactive `/pair` HTML page rendering scannable QR code (`pocketagy://pair?...`) + live rotating 6-digit PIN with 5-minute TTL.
   - [ ] mDNS/Bonjour advertisement (`_pocket-agy._tcp.local`) for zero-config LAN discovery *(deferred — pinned `192.168.1.6:7842` / QR scan used directly for now)*.
2. **Live Antigravity 2.0 Adapter (`LiveAgy2Engine`)**
   - [x] Full `ConversationService` Connect HTTP+JSON client (`ListConversations`, `GetConversation`, `CreateConversation`, `UpdateConversation`, `DeleteConversation`) with pagination and project grouping.
   - [x] `agentapi` wrapper for `send-message --as-user --model=<id>` and `get-conversation-metadata`.
   - [x] Real-time `transcript.jsonl` tailer (`fs.watch` + polling fallback + incremental byte-offset JSONL parser) emitting structured `transcript.step` WebSocket frames with cursor resumption (`lastStepIndex`).
   - [x] Live `runState` poller for subscribed threads (`RUN_STATE_RUNNING` / `RUN_STATE_IDLE` / `RUN_STATE_CANCELLING`).
   - [x] Read-only Artifact listing & safe content streaming from `~/.gemini/antigravity/brain/<id>/`.
3. **Metadata, Quota & Uploads**
   - [x] Dynamic `agy models` parser + cached `agy usage --json` (5h & weekly buckets).
   - [x] Multipart upload staging endpoint (`POST /api/v1/uploads`) with MIME/size validation and TTL expiry pruning.
4. **Verification**
   - [x] Comprehensive Vitest unit + integration tests with mocked `ConversationService`, `transcript.jsonl`, and pairing flows.
   - [ ] Live Sidecar smoke test on `192.168.1.6` *(pending live Antigravity Desktop Sidecar session)*.

---

## Phase 2 — Android Core Daily-Driver UX (`android/` — V1 Core)

**Goal**: Deliver a flagship native Gemini/ChatGPT/Claude-caliber Android client wired live to `LiveAgy2Engine`.

1. **Connection & Pairing Flow**
   - Onboarding screen with mDNS auto-discovery + pinned `192.168.1.6:7842` default + QR scan / 6-digit PIN exchange.
   - Keystore-backed encrypted Bearer token storage + connection health indicator.
2. **Left Navigation Drawer (Image 1 Adaptation)**
   - Expandable `Projects → Sessions` tree with Room cache for instant startup, live pulsing `RUNNING` dots, relative timestamps (`2h`, `2d`), inline `Show N More` pagination, search bar, and long-press sheet (Pin / Star / Rename / Archive / Delete).
   - Compact 5h & Weekly Quota footer bars.
3. **Flagship Chat Canvas & Pill Composer**
   - Full-width editorial Markdown renderer (headings, lists, tables, syntax-highlighted code cards with 1-tap Copy).
   - Collapsible **Thought Process** accordion, compact expandable **Tool Execution** pills, and tappable **Artifact Cards**.
   - Floating edge-to-edge **Pill Composer** with dynamic Model/Effort selector sheet, `/` slash command picker, `@` mention picker, smart auto-scroll + scroll-to-bottom FAB, and refined haptics.
4. **Cloud APK Build Verification**
   - Push to `SignHolo/Pocket-Agy`, verify `.github/workflows/android-apk.yml` + AI Studio Build Mode compile cleanly, sideload & test live on phone over `192.168.1.6`.

---

## Phase 3 — Media, Voice, Overview Sheet & Background Monitor (`android/` + `bridge/`)

**Goal**: Complete the full V1 daily-driver experience for long-running Antigravity 2.0 sessions.

1. **Overview Bottom Sheet (Mobile Side Pane)**
   - One-handed modal sheet listing Artifacts (with dedicated full-screen Markdown/Code reader), Modified Files summary, Subagents/Background Tasks, and Session Info.
2. **Photo/File Attachments & Voice Dictation**
   - Android Photo Picker, Camera capture, and Document Picker wired to `POST /api/v1/uploads` with upload progress and thumbnail chips.
   - One-tap on-device Android `SpeechRecognizer` dictation directly into the composer.
3. **Resilient Sync & Active Agent Foreground Service**
   - Cursor-resumable WebSocket reconnect (`lastSeq` / `lastStepIndex`) with Room write-through persistence.
   - Opt-in Android Foreground Service active while watched conversations are `RUN_STATE_RUNNING`, firing instant local notifications on completion or error.
4. **Appearance Polish**
   - Obsidian Dark, Pure OLED Black, Clean Light, and Material You dynamic color toggle in Settings.

---

## Phase 4 — Interactive ACP Engine (`agy acp` Hybrid Mode)

**Goal**: Unlock full token-by-token streaming and interactive mobile control via official `agy acp`.

1. **Bridge `AcpEngine`**
   - Manage `agy acp` JSON-RPC 2.0 stdio workers mapped to Antigravity Project folders (`cwd` + `additionalDirectories`).
   - Stream `acp.delta` text/thinking chunks, `acp.tool_call` progress, `acp.permission_request`, and `acp.elicitation_request` over WebSocket.
   - Expose `POST /api/v1/conversations/:id/permissions/:reqId`, `.../elicitations/:reqId`, and `.../cancel` + mid-turn steer.
2. **Android Interactive ACP UI**
   - Subtle `Live Agy 2.0 | Interactive ACP` pill on New Conversation composer + ACP thread badges in drawer.
   - Native modal `Allow`/`Deny` Tool Permission bottom sheet and `ask_question` picker sheet, plus Stop button during active turns and local notification triggers when an ACP turn waits for user input.

---

## Phase 5 — V1.1 / Phase 2 Expansion & Internet Access

- **Internet Remote Access Guide & Presets**: One-click Tailscale Serve / Cloudflare Tunnel profile switching in Android Settings (LAN auto-fallback vs. HTTPS remote URL).
- **Automations Management**: View, toggle, and inspect Antigravity 2.0 scheduled Sidecars (`~/.gemini/config/sidecars/`).
- **Plugins & Crowd-Control Monitor Pane**: Sandboxed WebView/native cards rendering MCP App side-panel plugins (e.g., Crowd-Control Murder Monitor).
- **Full Git Diff & Project File Tree Browser**: Syntax-highlighted unified/split diff viewer and read-only workspace file explorer inside Overview.
- **Internet Push Notifications**: Optional UnifiedPush / self-hosted relay notifications when away from LAN Wi-Fi.
