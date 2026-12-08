---
description: Monorepo architecture, Hybrid Dual-Engine boundaries, and cloud-build constraints for Pocket Agy.
---

# Architecture Rules

## Monorepo Boundaries

- `protocol/` owns wire contracts (`openapi.yaml`, `websocket-events.schema.json`). Neither `bridge/` nor `android/` invents undocumented fields.
- `bridge/` owns all host-OS interaction: Antigravity 2.0 Sidecar integration, `ConversationService` HTTP+JSON proxy, `agentapi` execution, `transcript.jsonl` tailing, artifact streaming, `agy acp` process lifecycle, `agy models`/`agy usage --json` wrappers, media upload staging, and device token auth.
- `android/` is a pure native client communicating exclusively with `bridge/` over REST + WebSocket. It never shells out or embeds host logic.

## Hybrid Dual-Engine Discipline

- Every conversation carries an explicit `engine: "live_agy2" | "acp"` discriminator.
- **Default for `+ New Conversation`** is always `live_agy2` so threads appear natively in the user's live Antigravity 2.0 Desktop App.
- Both engines share the same **Project Registry** (`~/.gemini/config/projects/*.json`) so the mobile drawer renders one unified `Projects -> Sessions` hierarchy matching Antigravity 2.0 Desktop.
- Never open or write directly to Antigravity 2.0's internal SQLite conversation `.db` files (`~/.gemini/antigravity/conversations/*.db`); interact solely through official `ConversationService`, `agentapi`, read-only `transcript.jsonl` / artifacts, and `agy acp`.
- When a `live_agy2` thread cannot perform an interactive ACP-only action (e.g., remote `Allow`/`Deny` callback or mid-turn cancel), surface honest capability flags (`capabilities.canApproveTools`, `capabilities.canCancelTurn`) in the protocol and clear UX status banners in Android — never fake or silently drop actions.

## Cloud Android Compilation Contract

- Keep `android/` strictly standard Gradle Kotlin DSL + Version Catalog (`gradle/libs.versions.toml`).
- Never reference absolute Windows paths, custom local Maven repos, or signing keystores outside `.gitignore` in tracked Gradle files.
- Every Kotlin file edit must be audited carefully for imports, Material 3 API signatures, KSP annotations (`@HiltViewModel`, `@Entity`, `@Dao`, `@Serializable`), and XML resource references before committing, because compilation happens in AI Studio Build Mode / GitHub Actions.
