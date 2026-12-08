---
description: Primary project instructions and engineering rules for Pocket Agy (Android native remote wrapper + Antigravity 2.0 host bridge).
---

# AGENTS.md — Pocket Agy

**Pocket Agy** is a legal, native Android remote client (`com.pocketagy.app`) paired with a local Windows/LAN host bridge (`@pocket-agy/bridge`) for driving **live Google Antigravity 2.0** from mobile with flagship Android UI/UX quality (Gemini, ChatGPT, and Claude Android caliber).

## Repository Layout

- `bridge/` — TypeScript + Node.js (`pnpm`) HTTP/WebSocket host bridge on `192.168.1.6:7842`, packaged as an official **Antigravity 2.0 Sidecar** (`pocket-agy`) with standalone `pnpm dev` fallback.
- `android/` — 100% Native **Kotlin + Jetpack Compose + Material 3** Android app (`com.pocketagy.app`, `minSdk 26`, `targetSdk 35`). Built in cloud via **AI Studio Build Mode** or **GitHub Actions** (the host laptop intentionally has no local Android SDK).
- `protocol/` — Single source of truth for REST OpenAPI (`openapi.yaml`) and cursor-resumable WebSocket event schemas (`websocket-events.schema.json`).
- `docs/` — Architecture (`ARCHITECTURE.md`), mobile UI/UX specification (`UI_UX_SPEC.md`), and phased implementation roadmap (`ROADMAP.md`).
- `.agents/rules/` — Specialized domain rules automatically loaded for architecture, Antigravity legal API boundaries, Compose UX standards, and protocol contract sync.

## Non-Negotiable Principles

1. **Antigravity 2.0 Live First-Class (Hybrid Dual-Engine)**:
   - **Primary Engine (`live_agy2`)**: Official Antigravity 2.0 Sidecar (`~/.gemini/config/sidecars/pocket-agy/sidecar.json`), `product.v1.ConversationService` (`ANTIGRAVITY_LS_ADDRESS` + `ANTIGRAVITY_CSRF_TOKEN`), `agentapi` (`send-message --as-user --model=<id>`, `new-conversation`, `get-conversation-metadata`), `~/.gemini/config/projects/*.json`, `~/.gemini/antigravity/brain/<id>/.system_generated/logs/transcript.jsonl`, and conversation artifact directories.
   - **Secondary Engine (`acp`)**: Official `agy acp` (Agent Client Protocol v1 over stdio JSON-RPC 2.0) for opt-in Interactive ACP sessions with token-by-token streaming, mobile `Allow`/`Deny` tool permissions, native `ask_question` elicitation forms, and mid-turn cancel/steer.
   - **Never** reverse-engineer, intercept, scrape, or probe undocumented Antigravity internals or bypass authentication/sandbox controls.
2. **Zero Local Android SDK Assumption**:
   - Never assume `ANDROID_HOME`, `sdkmanager`, or Android Studio exists on the laptop.
   - Keep `android/` 100% self-contained with standard Gradle Kotlin DSL, `gradle/libs.versions.toml`, and `gradlew`, with zero hardcoded machine paths so AI Studio Build Mode and `.github/workflows/android-apk.yml` compile cleanly on first run.
   - Always verify `bridge/` locally via `pnpm --dir bridge typecheck`, `pnpm --dir bridge test`, and `pnpm --dir bridge build`.
3. **Dynamic Model Discovery (No Hardcoded Model IDs)**:
   - Never hardcode Gemini or third-party model identifiers in app or bridge logic; fetch available models dynamically via `agy models` / ACP session options and let the user select in UI.
4. **Version Number Discipline**:
   - Never modify dependency, Gradle, SDK, or package version numbers without explicit user confirmation.
5. **Security & LAN-to-Internet Readiness**:
   - Pairing uses one-time QR/PIN exchange (`http://192.168.1.6:7842/pair`) yielding SHA-256 hashed per-device Bearer tokens stored in Android Keystore / encrypted storage.
   - Android cleartext HTTP/WS is restricted via `network_security_config.xml` exclusively to private LAN IP ranges (`192.168.x.x`, `10.x.x.x`, `localhost`); public internet access (Tailscale, WireGuard, Cloudflare Tunnel) enforces HTTPS/WSS.

## Common Commands

```powershell
# Bridge verification (run on host laptop)
pnpm --dir bridge install
pnpm --dir bridge typecheck
pnpm --dir bridge test
pnpm --dir bridge build

# Bridge local dev server (standalone fallback)
pnpm --dir bridge dev

# Register official Antigravity 2.0 Sidecar (writes ~/.gemini/config/sidecars/pocket-agy/)
pnpm --dir bridge sidecar:install
```

## Git Workflow

- Default branch is `main`.
- Personal GitHub identity (`SignHolo`) is managed by the user's `git-personal` script.
- Keep commits atomic, conventional (`feat:`, `fix:`, `docs:`, `chore:`), and never commit `.env`, pairing tokens, device keys, or `local.properties`.
