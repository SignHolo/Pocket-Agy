# Pocket Agy — System Architecture

## 1. Design Goals

1. **First-Class Live Antigravity 2.0 Control**: Every project and conversation on your laptop's Antigravity 2.0 Desktop App is natively visible, readable, organizable, and continuable from your Android phone—100% via official, documented Antigravity APIs.
2. **Flagship Interactive UX**: Combine live Antigravity 2.0 parity with optional `agy acp` Interactive Mode for token-by-token streaming, mobile `Allow`/`Deny` tool permissions, native `ask_question` elicitation sheets, and mid-turn Cancel/Steer.
3. **Resilient Mobile Networking**: Cursor-resumable WebSockets survive screen locks and Wi-Fi handoffs without losing a single step, paired with Room local caching for 0ms perceived startup.
4. **LAN-First, Internet-Ready Security**: Default host `192.168.1.6:7842` on Wi-Fi with one-time QR/PIN pairing to per-device Bearer tokens, engineered to drop behind Tailscale Serve or Cloudflare Tunnel with zero app rewrites.

---

## 2. High-Level Topology

```mermaid
flowchart TB
    subgraph Android["Android Phone (com.pocketagy.app)"]
        UI["Jetpack Compose + Material 3 UI<br/>Drawer · Chat Canvas · Overview Sheet · Pairing"]
        VM["MVI ViewModels + StateFlow"]
        Repo["Sync Repository + Room SQLite Cache"]
        FG["Active Agent Foreground Service<br/>(Completion & Approval Local Notifications)"]
        Net["OkHttp REST + Cursor-Resumable WebSocket<br/>Bearer Token in Encrypted Storage"]
        UI <--> VM <--> Repo <--> Net
        FG <--> Net
    end

    subgraph Host["Windows Laptop (192.168.1.6:7842)"]
        GW["@pocket-agy/bridge (Fastify + @fastify/websocket)<br/>Auth Middleware · Pairing UI (/pair) · Upload Staging"]
        Proj["ProjectRegistry<br/>~/.gemini/config/projects/*.json"]
        Quota["Quota & Models Service<br/>agy usage --json · agy models"]

        subgraph Engines["Hybrid Dual-Engine"]
            Live["LiveAgy2Engine (Primary Default)<br/>ConversationService · agentapi --as-user<br/>transcript.jsonl Watcher · Artifacts Reader"]
            ACP["AcpEngine (Opt-In Interactive)<br/>agy acp JSON-RPC 2.0 over stdio<br/>Token Deltas · Permissions · Elicitation"]
        end

        GW --> Proj
        GW --> Quota
        GW --> Live
        GW --> ACP
    end

    Net <-->|"HTTP/WS (LAN) or HTTPS/WSS (Tunnel)"| GW
```

---

## 3. Hybrid Dual-Engine Architecture

### 3.1 Primary Engine: `LiveAgy2Engine` (Antigravity 2.0 Sidecar)

The bridge is registered as an official Antigravity 2.0 Sidecar (`~/.gemini/config/sidecars/pocket-agy/sidecar.json` with `restart_policy: "always"`). When Antigravity 2.0 starts, it spawns the bridge with:
- `ANTIGRAVITY_LS_ADDRESS` & `ANTIGRAVITY_CSRF_TOKEN` (for Connect HTTP+JSON calls to `product.v1.ConversationService`)
- `agentapi` automatically available on `PATH` with Sidecar-exclusive `--as-user` privilege
- `ANTIGRAVITY_EXECUTABLE_DATA_DIR` for persistent sidecar data (device tokens, paired device registry)

| Capability | Official Mechanism |
| :--- | :--- |
| List Projects | Read `~/.gemini/config/projects/*.json` (project name, UUID, folder URIs) |
| List / Get Conversations | `POST /product.v1.ConversationService/ListConversations`, `GetConversation` |
| Create Conversation in Project | `POST /product.v1.ConversationService/CreateConversation` (`projectId`, `title`, `model`, `prompt`) |
| Continue Existing Thread as User | `agentapi send-message --as-user [--model=<id>] <conversationId> <content>` |
| Rename / Pin / Star / Archive | `POST /product.v1.ConversationService/UpdateConversation` |
| Delete Conversation | `POST /product.v1.ConversationService/DeleteConversation` |
| Live Steps, Thoughts, Tool Calls | Tail `~/.gemini/antigravity/brain/<id>/.system_generated/logs/transcript.jsonl` via `chokidar` + byte-offset reader |
| Live `runState` (`IDLE`/`RUNNING`/`CANCELLING`) | Poll/diff `GetConversation` while active clients subscribe |
| Artifacts & Generated Media | Serve sanitized read-only files from `~/.gemini/antigravity/brain/<id>/` (excluding `.system_generated/` secrets) |
| Media Attachments from Phone | Multipart upload to bridge staging dir -> passed as file path reference in prompt |

#### Honest Capability Boundaries (`live_agy2`)
`ConversationService` + `agentapi` do not expose remote tool-approval callbacks, `ask_question` answer submission, mid-turn cancel, or sub-step token deltas. Each conversation object returns explicit capability flags:
```json
{
  "engine": "live_agy2",
  "capabilities": {
    "tokenStreaming": false,
    "canApproveTools": false,
    "canAnswerQuestions": false,
    "canCancelTurn": false,
    "canSteerTurn": false
  }
}
```
When `runState` stays `RUN_STATE_RUNNING` and the latest transcript step indicates an interactive pause or `ask_question`, the Android client renders a crisp banner indicating laptop action may be awaiting confirmation.

---

### 3.2 Secondary Engine: `AcpEngine` (`agy acp` JSON-RPC 2.0)

When a user toggles **Interactive ACP** on a new conversation (or opens an existing ACP session), `bridge/` manages a long-lived `agy acp` subprocess speaking official **Agent Client Protocol v1** over `stdin`/`stdout` JSON-RPC 2.0.

- **Capabilities**: `tokenStreaming: true`, `canApproveTools: true`, `canAnswerQuestions: true`, `canCancelTurn: true`, `canSteerTurn: true`.
- **Project Mapping**: Resolves the selected Antigravity Project's primary `folderUri` from `~/.gemini/config/projects/*.json` as the ACP session `cwd` (and passes extra project folders via `additionalDirectories`), so ACP sessions appear seamlessly inside the exact same Project containers in the mobile sidebar.
- **Interactive Bridges**:
  - ACP `session/request_permission` → emits `acp.permission_request` over WebSocket → Android shows modal `Allow` / `Deny` sheet → Android posts decision → bridge replies to JSON-RPC request.
  - ACP elicitation / `ask_question` → emits `acp.elicitation_request` → Android renders native option picker sheet → bridge submits answer.

---

## 4. Security, Pairing & Transport

### 4.1 One-Time Pairing Flow

```mermaid
sequenceDiagram
    participant Laptop as Laptop Browser (192.168.1.6:7842/pair)
    participant Bridge as Pocket Agy Bridge
    participant Phone as Android App (Pocket Agy)

    Laptop->>Bridge: GET /pair (localhost or LAN admin view)
    Bridge-->>Laptop: Renders QR code + 6-digit PIN (TTL 5 min, single-use)
    Phone->>Bridge: POST /api/v1/pair/exchange { pin, deviceName, platform: "android" }
    Bridge->>Bridge: Validate PIN (constant-time), burn PIN, generate 256-bit Bearer token
    Bridge->>Bridge: Persist SHA-256(token) + device metadata to sidecar data dir
    Bridge-->>Phone: 200 OK { deviceId, accessToken, hostInfo }
    Phone->>Phone: Store accessToken in encrypted storage (Keystore-backed)
    Phone->>Bridge: GET /api/v1/projects (Authorization: Bearer <token>)
    Bridge-->>Phone: 200 OK
```

### 4.2 Transport Hardening (LAN → Internet)
- **LAN Default**: `http://192.168.1.6:7842` / `ws://192.168.1.6:7842/ws` with mDNS/NSD discovery (`_pocket-agy._tcp.local`).
- **Android Network Security Config**: `res/xml/network_security_config.xml` explicitly disables global cleartext traffic (`cleartextTrafficPermitted="false"`) and whitelists private LAN domains/subnets for local Wi-Fi use while enforcing TLS for all public internet hostnames.
- **Internet Access Path**: Place the bridge behind **Tailscale Serve** (`https://<host>.ts.net`) or a **Cloudflare Tunnel**. Because auth is token-based and all relative URLs respect `X-Forwarded-Proto`, zero bridge or Android protocol changes are required.

---

## 5. Cursor-Resumable WebSocket & Offline Cache

- Every WebSocket message on `/ws` carries a monotonically increasing integer `seq` per conversation subscription (and `stepIndex` for `live_agy2` transcript steps).
- On network drop or screen wake, Android reconnects with exponential backoff (`500ms → 1s → 2s → 5s`, max `15s`) and sends:
  ```json
  { "type": "subscribe", "conversationId": "<uuid>", "lastSeq": 42, "lastStepIndex": 18 }
  ```
- The bridge replays missed steps/events cleanly before resuming live tailing.
- **Room SQLite Cache** stores projects, conversation summaries, and rendered transcript steps locally so cold launch paints immediately (<100ms) before network sync completes.
- **Active Agent Foreground Service** (opt-in): Runs only while at least one watched conversation is `RUN_STATE_RUNNING`, holding a lightweight socket heartbeat and posting local Android notifications on completion, error, or ACP permission/question prompt.
