---
description: Strict legal and sanctioned Antigravity 2.0 API boundaries for the Pocket Agy host bridge.
---

# Antigravity API Safety & Compliance Rules

## Sanctioned Host Interfaces ONLY

The `bridge/` server MUST interact with Antigravity exclusively through documented, official interfaces:

1. **Antigravity 2.0 Sidecar Runtime** (`~/.gemini/config/sidecars/pocket-agy/sidecar.json`):
   - Lifecycle managed by Antigravity 2.0 (`restart_policy: "always"`).
   - Uses environment variables injected by Antigravity (`ANTIGRAVITY_LS_ADDRESS`, `ANTIGRAVITY_CSRF_TOKEN`, `ANTIGRAVITY_EXECUTABLE_DATA_DIR`).
2. **`product.v1.ConversationService`** (Connect HTTP+JSON on `http://$ANTIGRAVITY_LS_ADDRESS/product.v1.ConversationService/<Method>`):
   - Required headers: `Content-Type: application/json`, `Connect-Protocol-Version: 1`, `x-antigravity-csrf-token: $ANTIGRAVITY_CSRF_TOKEN`.
   - Allowed methods: `CreateConversation`, `ListConversations`, `GetConversation`, `UpdateConversation`, `DeleteConversation`.
3. **`agentapi` CLI** (official Sidecar CLI):
   - `agentapi new-conversation [--model=...] [--title=...] <prompt>`
   - `agentapi send-message --as-user [--model=...] <conversation_id> <content>`
   - `agentapi get-conversation-metadata <conversation_id>`
4. **Documented Disk Files (Read-Only)**:
   - `~/.gemini/config/projects/*.json` (Project definitions and folder URIs)
   - `~/.gemini/antigravity/brain/<conversationId>/.system_generated/logs/transcript.jsonl` (and `transcript_full.jsonl`)
   - `~/.gemini/antigravity/brain/<conversationId>/` (Artifacts and generated media)
5. **Official `agy` CLI & ACP Server**:
   - `agy acp` (JSON-RPC 2.0 over stdio, ACP Protocol v1)
   - `agy models` (dynamic model list)
   - `agy usage --json` (5h and weekly quota buckets)

## Forbidden Actions

- NEVER probe undocumented local ports, scrape Electron memory/DOM, hook Chrome DevTools Protocol into Antigravity Desktop, or call undocumented RPC services.
- NEVER modify or directly query Antigravity's internal `.db` SQLite conversation files.
- NEVER expose `ANTIGRAVITY_CSRF_TOKEN` or `ANTIGRAVITY_LS_ADDRESS` to mobile clients or logs; the bridge terminates mobile Bearer auth and talks to localhost Antigravity strictly inside the host process.
- NEVER log full prompts, secrets, or bearer tokens at `info` level.
- NEVER auto-bypass permissions (`--dangerously-skip-permissions`) in `agy acp` unless the user explicitly enables it per session with a clear warning.
