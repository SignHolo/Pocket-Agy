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

- [x] **Connection & Pairing Flow**: Onboarding screen with pinned `192.168.1.6:7842` default + `pocketagy://pair` QR deep link / 6-digit PIN exchange, AndroidKeyStore AES-256-GCM Bearer token encryption, and live host health indicator. *(mDNS auto-discovery deferred to bridge mDNS pass.)*
- [x] **Left Navigation Drawer (Image 1 Adaptation)**: Expandable `Projects → Sessions` tree with Room cache, live pulsing `RUNNING` dots, relative timestamps (`2h`, `2d`), inline `Show N More` pagination, live search, long-press action sheet (Pin / Star / Rename / Archive / Delete), and 5h/Weekly Quota footer bars.
- [x] **Flagship Chat Canvas & Pill Composer**: Dependency-free Markdown renderer (headings, lists, tables, code cards with 1-tap Copy), collapsible **Thought Process** accordion, expandable **Tool Execution** pills, tappable **Artifact Cards**, floating edge-to-edge **Pill Composer** with dynamic Model/Effort selector sheet, `/` slash command picker, smart auto-scroll + scroll-to-bottom FAB, and haptics.
- [x] **Cloud APK Build Verification**: Verified green on GitHub Actions `android-apk.yml` (`testDebugUnitTest assembleDebug` + `PocketAgy-debug-apk` artifact).

---

## Phase 3 — Media, Voice, Overview Sheet & Background Monitor (`android/` + `bridge/`)

**Goal**: Complete the full V1 daily-driver experience for long-running Antigravity 2.0 sessions.

- [x] **Overview Bottom Sheet (Mobile Side Pane)**: One-handed modal sheet listing Artifacts (with dedicated full-screen `ArtifactReaderDialog` Markdown/Code viewer), Modified Files summary, Subagents/Background Tasks, and Session Engine Info.
- [x] **Photo/File Attachments & Voice Dictation**: Android Photo Picker and Document Picker wired to `POST /api/v1/uploads` with live chip progress & 25 MB client guard; one-tap on-device Android `SpeechRecognizer` dictation directly into the Pill Composer.
- [x] **Resilient Sync & Active Agent Foreground Service**: Cursor-resumable WebSocket reconnect (`lastStepIndex`) with Room write-through persistence, plus opt-in `AgentMonitorService` (`dataSync` Foreground Service) firing local Android notifications when an agent finishes (`RUN_STATE_RUNNING → RUN_STATE_IDLE`) or waits for desktop confirmation.
- [x] **Appearance Polish**: Persisted Obsidian Dark, Pure OLED Black, Clean Light, System theme, and Material You dynamic accent toggle in Settings.

---

## Phase 4 — Interactive ACP Engine (`agy acp` Hybrid Mode)

**Goal**: Unlock full token-by-token streaming and interactive mobile control via official `agy acp`.

- [x] **Bridge `AcpEngine`**: Managed `agy acp` JSON-RPC 2.0 stdio worker mapped to Antigravity Project folders (`cwd` + `additionalDirectories`), streaming `acp.delta` text/thinking chunks, `acp.tool_call` updates, `acp.permission_request`, and `acp.elicitation_request` over `StreamHub`, with `POST /permissions/:requestId`, `POST /elicitations/:requestId`, and `POST /cancel` endpoints.
- [x] **Android Interactive ACP UI**: Live token/thinking/tool streaming accumulation in `ChatViewModel`, native non-dismissible `AcpPermissionSheet` (`Allow Once` / `Allow Always` / `Deny`) and `AcpElicitationSheet` (`ask_question` single/multi/free-text forms), real Stop button cancellation, and `AgentMonitorService` local alerts when an ACP turn requests permission or input.

---

## Phase 5 — V1.1 / Phase 2 Expansion & Internet Access

- [x] **Internet Remote Access Guide & Presets**: Tailscale Serve / Cloudflare Tunnel setup guide ([`docs/REMOTE_ACCESS.md`](./REMOTE_ACCESS.md)) + LAN vs. Remote (HTTPS-only) profile switcher in Android Settings preserving the encrypted Bearer token and auto-reconnecting WebSocket.
- [x] **Automations Management**: View and toggle Antigravity 2.0 Sidecars and scheduled automations (`~/.gemini/config/sidecars/` + `~/.gemini/config/config.json`) with remote protection for the active `pocket-agy` bridge sidecar (`409 SELF_SIDECAR_PROTECTED`).
- [x] **Plugins & Crowd-Control Monitor Pane**: Installed plugins list (`~/.gemini/config/plugins/`) + Crowd-Control Runs dashboard viewer (`.crowd-control/runs/*/dashboard.md`) accessible straight from the Image 1 sidebar drawer.
- [x] **Full Git Diff & Project File Tree Browser**: Path-contained workspace file explorer (with secret & binary blocking) and unified Git Diff viewer (`+add`/`-del` badges, color-coded diff lines, 1-tap copy) inside Overview.
- [ ] **Internet Push Notifications (Future Backlog)**: Optional UnifiedPush / self-hosted relay notifications when away from LAN Wi-Fi without an active Foreground Service.
