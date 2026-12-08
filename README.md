# Pocket Agy

**Native Android remote client for live Google Antigravity 2.0.**

Pocket Agy replaces the cramped web remote interface (`antigravity.google.com`) with a flagship, 100% native **Kotlin + Jetpack Compose + Material 3** Android experience—inspired by the craft of the Gemini, ChatGPT, and Claude Android apps—connected over your local network (`192.168.1.6:7842` default, Tailscale / Cloudflare Tunnel internet-ready) to a legal, official **Antigravity 2.0 Sidecar + ACP** host bridge running on your laptop.

---

## Architecture Overview

```mermaid
flowchart LR
    Phone["Android App (Pocket Agy)<br/>Kotlin · Jetpack Compose · Material 3<br/>Room Cache · Foreground Monitor"]
    LAN["LAN Wi-Fi (192.168.1.6:7842)<br/>or Tailscale / Cloudflare Tunnel"]
    Bridge["Host Bridge (@pocket-agy/bridge)<br/>TypeScript · Fastify · WebSocket<br/>QR/PIN Pairing · Bearer Auth"]
    Agy2["Live Antigravity 2.0 Desktop App<br/>Official Sidecar · ConversationService<br/>agentapi --as-user · transcript.jsonl · Artifacts"]
    ACP["agy acp (ACP v1 JSON-RPC)<br/>Optional Interactive Mode<br/>Token Stream · Allow/Deny · Elicitation"]
    CLI["agy models · agy usage --json<br/>~/.gemini/config/projects/*.json"]

    Phone <-->|"REST + Cursor-Resumable WS"| LAN
    LAN <--> Bridge
    Bridge <-->|"First-Class Primary Engine"| Agy2
    Bridge <-->|"Opt-In Interactive Engine"| ACP
    Bridge -->|"Read-Only Metadata & Quota"| CLI
```

### Hybrid Dual-Engine (Antigravity 2.0 First-Class)

1. **Live Antigravity 2.0 (`live_agy2` — Primary Default)**
   - Runs as an official **Antigravity 2.0 Sidecar** (`~/.gemini/config/sidecars/pocket-agy/sidecar.json`).
   - Lists, creates, renames, pins, stars, archives, and deletes live Desktop App conversations via documented `product.v1.ConversationService`.
   - Continues any active Desktop App thread **as you** with your chosen model via `agentapi send-message --as-user --model=<id>`.
   - Streams live steps, thoughts, tool calls, and artifacts from documented `transcript.jsonl` and artifact directories, grouped under your exact `~/.gemini/config/projects/*.json` containers.
2. **Interactive ACP (`acp` — Opt-In Secondary Engine)**
   - Uses `agy acp` (Agent Client Protocol v1 over JSON-RPC 2.0) mapped to the same projects when you want token-by-token streaming, native mobile `Allow`/`Deny` tool approvals, `ask_question` forms, and mid-turn Stop/Steer.

---

## Repository Structure

```text
Pocket-Agy/
├── AGENTS.md                 # Antigravity agent operating instructions
├── .agents/rules/            # Scoped rules (architecture, API safety, Compose UX, protocol sync)
├── protocol/                 # Single source of truth: OpenAPI + WebSocket JSON Schema
├── bridge/                   # TypeScript + Node.js (pnpm) Host Bridge + Antigravity Sidecar
│   ├── src/                  # Fastify server, pairing auth, Live Agy 2.0 & ACP engine adapters
│   ├── sidecar/              # Official Antigravity 2.0 sidecar.json template
│   ├── scripts/              # Sidecar installer & Windows Private Firewall helper
│   └── test/                 # Vitest unit & HTTP test suite
├── android/                  # Native Kotlin + Jetpack Compose + Material 3 app (com.pocketagy.app)
│   ├── gradle/               # Standard Version Catalog (libs.versions.toml) + Wrapper
│   └── app/                  # Edge-to-edge UI, Obsidian/OLED/Light themes, Room, Hilt, OkHttp
├── docs/                     # ARCHITECTURE.md, UI_UX_SPEC.md, ROADMAP.md
└── .github/workflows/        # Bridge CI + zero-local-SDK Android APK cloud build
```

---

## Quick Start

### 1. Host Bridge (Laptop at `192.168.1.6`)

Prerequisites: Node.js 22+, `pnpm`, Antigravity 2.0 Desktop App, and `agy` CLI (`v1.5.23+`).

```powershell
# Install dependencies, typecheck, test, and build
pnpm --dir bridge install
pnpm --dir bridge typecheck
pnpm --dir bridge test
pnpm --dir bridge build

# Option A (Recommended): Register as an official Antigravity 2.0 Sidecar
pnpm --dir bridge sidecar:install
# Then restart Antigravity 2.0 Desktop App so it launches pocket-agy with live credentials.

# Option B: Standalone dev server (for local testing / ACP mode without Desktop Sidecar)
pnpm --dir bridge dev
```

#### Windows Firewall (Private LAN only)

If your Android phone cannot reach `http://192.168.1.6:7842/health` over Wi-Fi, run once from an elevated PowerShell prompt:

```powershell
.\bridge\scripts\setup-firewall.ps1
```

#### Pair Your Phone

Open `http://192.168.1.6:7842/pair` in your laptop browser to view the one-time QR code and 6-digit pairing PIN. Enter the PIN or scan the QR in **Pocket Agy** on Android to mint a device-scoped Bearer token stored in Android Keystore.

---

### 2. Building the Android APK (Zero Local Android SDK)

The `android/` project is 100% standard Gradle Kotlin DSL + Version Catalog with zero local machine paths:

- **AI Studio Build Mode**: Connect this GitHub repository (`SignHolo/Pocket-Agy`) and compile `android/` directly into a debug/release APK.
- **GitHub Actions**: Pushing to `main` (or triggering **Actions -> Android APK Build**) runs `./gradlew testDebugUnitTest assembleDebug` in the cloud and uploads `PocketAgy-debug.apk` as a workflow artifact.

---

## Future Internet Access (Tailscale / Cloudflare Tunnel)

Pocket Agy is LAN-first (`192.168.1.6:7842`) and Internet-ready from Day 1:

- All API and WebSocket routes require a paired Bearer token.
- Android's `network_security_config.xml` permits cleartext HTTP/WS **only** on private LAN IP ranges (`192.168.x.x`, `10.x.x.x`, `localhost`) and enforces HTTPS/WSS for any public hostname.
- To access your laptop away from home later, expose `127.0.0.1:7842` behind **Tailscale Serve (`https://...ts.net`)** or a **Cloudflare Tunnel** and enter that HTTPS URL in Pocket Agy Settings—no code changes required.

---

## Documentation

- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — System design, Hybrid Dual-Engine internals, security & reconnect protocol
- [docs/UI_UX_SPEC.md](docs/UI_UX_SPEC.md) — Visual design system, Antigravity 2.0 sidebar adaptation, mobile gestures & haptics
- [docs/ROADMAP.md](docs/ROADMAP.md) — Phased implementation plan from V1 MVP to V1.1/Phase 2
- [protocol/README.md](protocol/README.md) — REST & WebSocket wire contract specification
