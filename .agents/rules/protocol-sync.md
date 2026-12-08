---
description: Contract-first discipline keeping protocol/, bridge/ Zod schemas, and android/ Kotlinx Serialization DTOs synchronized.
---

# Protocol Synchronization Rules

1. **Single Source of Truth**: Every REST endpoint, query parameter, error shape, and WebSocket event MUST be defined first in `protocol/openapi.yaml` and `protocol/websocket-events.schema.json`.
2. **Simultaneous Updates**: Any breaking or additive wire change must update in the same commit:
   - `protocol/openapi.yaml` or `protocol/websocket-events.schema.json`
   - `bridge/` Zod schemas and route/WS handlers
   - `android/` `@Serializable` DTOs in `com.pocketagy.app.core.model`
3. **Wire Conventions**:
   - JSON field names use `camelCase` across REST and WebSocket payloads.
   - Timestamps are RFC 3339 UTC strings (`2026-12-08T15:36:01Z`).
   - Enums serialize as explicit `snake_case` or documented Antigravity enum strings (`live_agy2`, `acp`, `RUN_STATE_IDLE`, `RUN_STATE_RUNNING`, `RUN_STATE_CANCELLING`).
   - Android deserializers MUST configure `ignoreUnknownKeys = true` and `coerceInputValues = true` so minor additive bridge updates never crash older APKs.
4. **Cursor Resumption Guarantee**:
   - Every WebSocket event on a conversation stream carries a monotonically increasing `seq` (and `stepIndex` for transcript events). Reconnecting clients send `lastSeq` / `lastStepIndex` to replay missed events cleanly.
