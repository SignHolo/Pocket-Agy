# Pocket Agy Wire Protocol (`v1`)

This directory is the **single source of truth** for all HTTP REST and WebSocket messages exchanged between `@pocket-agy/bridge` (`bridge/`) and the Android app (`android/`).

## Files

- [`openapi.yaml`](./openapi.yaml) — OpenAPI 3.1 contract for pairing, projects, conversations, transcripts, artifacts, models, quota, uploads, and ACP interactive callbacks.
- [`websocket-events.schema.json`](./websocket-events.schema.json) — JSON Schema (Draft 2020-12) for client → server and server → client cursor-resumable WebSocket frames on `/ws`.

## Core Rules

1. **Authentication**:
   - Public endpoints: `GET /health`, `GET /pair` (laptop QR/PIN pairing UI), `POST /api/v1/pair/exchange`.
   - All `/api/v1/*` endpoints (except `/pair/exchange`) require `Authorization: Bearer <device-token>`.
   - WebSocket `/ws` accepts `Authorization: Bearer <device-token>` header (preferred on native OkHttp clients).
2. **Engine Discriminator**:
   - Every conversation explicitly declares `engine`: `"live_agy2"` (first-class Live Antigravity 2.0 Desktop App via Sidecar) or `"acp"` (opt-in Interactive `agy acp`), along with an explicit `capabilities` object.
3. **Cursor Resumption**:
   - Clients persist `lastSeq` / `lastStepIndex` in Room and send them in the `subscribe` frame upon reconnect so the bridge replays any steps missed while the phone slept or switched Wi-Fi.
4. **Forward Compatibility**:
   - Additive fields may be introduced within `v1`. Android serializers must set `ignoreUnknownKeys = true`.
