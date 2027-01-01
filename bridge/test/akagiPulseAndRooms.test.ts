import { EventEmitter } from "node:events";
import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { PassThrough } from "node:stream";
import { afterEach, describe, expect, it } from "vitest";
import { loadConfig } from "../src/config.js";
import { AcpClient, type AcpTransport } from "../src/engines/acp/acpClient.js";
import { AcpEngine } from "../src/engines/acp/index.js";
import { createServer } from "../src/server.js";
import { AgyCliService } from "../src/services/agyCliService.js";
import {
  AkagiPulseService,
  type AkagiTimer,
} from "../src/services/akagiPulseService.js";

class ScriptedAcpTransport extends EventEmitter implements AcpTransport {
  public readonly stdin = new PassThrough();
  public readonly stdout = new PassThrough();
  private buffer = "";

  public constructor(
    private readonly handler: (
      msg: Record<string, unknown>,
      send: (payload: Record<string, unknown>) => void,
    ) => void,
  ) {
    super();
    this.stdin.setEncoding("utf8");
    this.stdin.on("data", (chunk: string) => {
      this.buffer += chunk;
      let idx = this.buffer.indexOf("\n");
      while (idx >= 0) {
        const line = this.buffer.slice(0, idx).trim();
        this.buffer = this.buffer.slice(idx + 1);
        if (line) {
          this.handler(JSON.parse(line) as Record<string, unknown>, (p) =>
            this.stdout.write(`${JSON.stringify(p)}\n`),
          );
        }
        idx = this.buffer.indexOf("\n");
      }
    });
  }

  public close(): void {
    this.emit("exit", 0, null);
  }

  public onExit(
    listener: (code: number | null, signal: NodeJS.Signals | null) => void,
  ): void {
    this.once("exit", listener);
  }
}

async function waitFor(fn: () => boolean, timeoutMs = 2000): Promise<void> {
  const start = Date.now();
  while (!fn()) {
    if (Date.now() - start > timeoutMs) {
      throw new Error("waitFor timed out");
    }
    await new Promise((r) => setTimeout(r, 15));
  }
}

describe("Akagi Persistent Timers, 5h Cooldown Manual Recovery & Room Hop/Summon", () => {
  const tempDirs: string[] = [];

  afterEach(async () => {
    for (const dir of tempDirs.splice(0)) {
      await fs.rm(dir, { recursive: true, force: true });
    }
  });

  async function mkTmp(prefix: string): Promise<string> {
    const dir = await fs.mkdtemp(path.join(os.tmpdir(), prefix));
    tempDirs.push(dir);
    return dir;
  }

  function createMockAgyCli(fiveHourRemaining: () => number, resetTime = "2026-12-16T12:30:00Z") {
    return new AgyCliService({
      quotaTtlMs: 0,
      execFileImpl: async (_file, args) => {
        if (args[0] === "usage") {
          return {
            stdout: JSON.stringify({
              command: {
                name: "usage",
                data: {
                  groups: [
                    {
                      name: "Gemini 4",
                      buckets: [
                        {
                          id: "g4-5h",
                          name: "5h Limit",
                          window: "5h",
                          remaining_fraction: fiveHourRemaining(),
                          reset_time: resetTime,
                        },
                        {
                          id: "g4-weekly",
                          name: "Weekly Limit",
                          window: "weekly",
                          remaining_fraction: 0.75,
                          reset_time: "2026-12-22T00:00:00Z",
                        },
                      ],
                    },
                  ],
                },
              },
            }),
            stderr: "",
          };
        }
        return { stdout: "", stderr: "" };
      },
    });
  }

  it("AT4 + AT6 + security: queues pulse mutations offline to disk, survives bridge restart, compacts on phone ACK, projects offline timer.list, and blocks CSRF/bad token", async () => {
    const tmp = await mkTmp("agy-pulse-at4-");
    const dataDir = path.join(tmp, "data");
    const akagiHomeDir = path.join(tmp, "akagi");

    const baseCfg = loadConfig({ POCKET_AGY_LOCAL_TOKEN: "secret-local-token" });
    const config = {
      ...baseCfg,
      dataDir,
      projectsDir: path.join(tmp, "projects"),
      antigravityBrainDir: path.join(tmp, "brain"),
      antigravityCliBrainDir: path.join(tmp, "cli-brain"),
      akagiHomeDir,
      uploadsDir: path.join(dataDir, "uploads"),
    };

    const { app, pairing } = await createServer(config);
    try {
      // Browser Origin rejected
      const csrfRes = await app.inject({
        method: "POST",
        url: "/akagi/pulse",
        headers: {
          origin: "https://evil.example",
          authorization: "Bearer secret-local-token",
        },
        payload: { cmd: "timer.list" },
      });
      expect(csrfRes.statusCode).toBe(403);

      // Missing local token rejected
      const noTokRes = await app.inject({
        method: "POST",
        url: "/akagi/pulse",
        payload: { cmd: "timer.list" },
      });
      expect(noTokRes.statusCode).toBe(403);

      // AT6 + AT4: Re-arm heartbeat twice while phone is disconnected -> 202 queued
      const localAuth = { authorization: "Bearer secret-local-token" };
      const arm1 = await app.inject({
        method: "POST",
        url: "/akagi/pulse",
        headers: localAuth,
        payload: {
          cmd: "timer.set",
          timer: {
            id: "heartbeat",
            kind: "heartbeat",
            room_id: "room-a",
            fire_at: "2026-12-16T09:00:00+07:00",
            prompt: "Beat 1",
            on_late: "deliver",
          },
        },
      });
      expect(arm1.statusCode).toBe(202);
      expect(arm1.json().queued).toBe(true);

      const arm2 = await app.inject({
        method: "POST",
        url: "/akagi/pulse",
        headers: localAuth,
        payload: {
          cmd: "timer.set",
          timer: {
            id: "heartbeat",
            kind: "heartbeat",
            room_id: "room-a",
            fire_at: "2026-12-16T10:30:00+07:00",
            prompt: "Beat 2",
            on_late: "deliver",
          },
        },
      });
      expect(arm2.statusCode).toBe(202);

      // Offline timer.list NEVER queues; returns projected state with only second fire_at
      const listRes = await app.inject({
        method: "POST",
        url: "/akagi/pulse",
        headers: localAuth,
        payload: { cmd: "timer.list" },
      });
      expect(listRes.statusCode).toBe(200);
      expect(listRes.json().queued).toBe(false);
      expect(listRes.json().stale).toBe(true);
      expect(listRes.json().timers).toHaveLength(1);
      expect(listRes.json().timers[0].fire_at).toBe("2026-12-16T10:30:00+07:00");

      // Validation rejects on_late=skip without max_late_minutes
      const badSkip = await app.inject({
        method: "POST",
        url: "/akagi/pulse",
        headers: localAuth,
        payload: {
          cmd: "timer.set",
          timer: {
            id: "alarm-bad",
            kind: "alarm",
            room_id: "room-a",
            fire_at: "2026-12-16T11:00:00+07:00",
            prompt: "Bad",
            on_late: "skip",
          },
        },
      });
      expect(badSkip.statusCode).toBe(400);

      // Pair phone before closing so token persists
      const ch = pairing.getOrCreateChallenge();
      const ex = await pairing.exchangePinAndPersist(ch.pin, "Android");
      expect(ex).not.toBeNull();
    } finally {
      await app.close();
    }

    // Restart bridge completely from same dataDir -> outbox survives!
    const restarted = await createServer(config);
    await restarted.pairing.load();
    try {
      const ch2 = restarted.pairing.getOrCreateChallenge();
      const ex2 = restarted.pairing.exchangePin(ch2.pin, "Android2");
      const phoneAuth = { authorization: `Bearer ${ex2!.accessToken}` };

      const pendingRes = await restarted.app.inject({
        method: "GET",
        url: "/api/v1/akagi/pulse/pending",
        headers: phoneAuth,
      });
      expect(pendingRes.statusCode).toBe(200);
      const ops = pendingRes.json().ops as Array<{ opId: string; cmd: string }>;
      expect(ops).toHaveLength(2);

      // Phone applies & ACKs both ops
      const finalTimer: AkagiTimer = {
        id: "heartbeat",
        kind: "heartbeat",
        roomId: "room-a",
        fireAt: "2026-12-16T10:30:00+07:00",
        prompt: "Beat 2",
        label: "",
        onLate: "deliver",
        maxLateMinutes: null,
        status: "pending",
        createdAt: "2026-12-16T07:00:00+07:00",
        deliveredAt: null,
      };
      const ackRes = await restarted.app.inject({
        method: "POST",
        url: "/api/v1/akagi/pulse/ack",
        headers: phoneAuth,
        payload: { ackedOpIds: ops.map((o) => o.opId), timers: [finalTimer] },
      });
      expect(ackRes.statusCode).toBe(200);
      expect(ackRes.json().remainingOps).toBe(0);

      const pendingAfter = await restarted.app.inject({
        method: "GET",
        url: "/api/v1/akagi/pulse/pending",
        headers: phoneAuth,
      });
      expect(pendingAfter.json().ops).toHaveLength(0);
    } finally {
      await restarted.app.close();
    }
  });

  it("AT1 + AT2 + busy deferral + 5h quota cooldown + manual 1-click recover + reactive quota interruption + missing room notice", async () => {
    const tmp = await mkTmp("agy-deliver-");
    const dataDir = path.join(tmp, "data");
    const cliBrainDir = path.join(tmp, "cli-brain");
    const akagiHomeDir = path.join(tmp, "akagi");

    const roomA = "a045e97f-f464-4669-a80b-dfd5e0d185e0";
    const roomFallback = "1c99ebe5-cc6e-4aca-b1b4-c5acd7a0bd05";
    const deadRoom = "99999999-9999-4999-8999-999999999999";

    // Create CLI brain directories on disk (simulating post-restart ACP recovery AT1)
    for (const rid of [roomA, roomFallback]) {
      const logs = path.join(cliBrainDir, rid, ".system_generated", "logs");
      await fs.mkdir(logs, { recursive: true });
      await fs.writeFile(
        path.join(logs, "transcript.jsonl"),
        `${JSON.stringify({
          step_index: 0,
          type: "USER_INPUT",
          status: "DONE",
          created_at: "2026-12-16T06:00:00Z",
          content: "<USER_REQUEST>Morning Akagi</USER_REQUEST>",
        })}\n`,
        "utf8",
      );
    }
    await fs.mkdir(path.join(akagiHomeDir, "state"), { recursive: true });
    await fs.writeFile(
      path.join(akagiHomeDir, "state", "rooms.json"),
      JSON.stringify({
        version: 1,
        current_room: roomFallback,
        heartbeat: { room_id: roomA },
        rooms: {
          [roomA]: { name: "Main Room", brief: "Working on timers" },
          [roomFallback]: { name: "Fallback Room", brief: "Safe harbor" },
        },
      }),
      "utf8",
    );

    let holdPromptResolve: (() => void) | null = null;
    let failNextPromptWithQuota = false;
    const deliveredPrompts: Array<{ sessionId: string; text: string }> = [];

    const transportFactory = () =>
      new ScriptedAcpTransport((msg, send) => {
        const id = msg.id;
        if (msg.method === "initialize") {
          send({ jsonrpc: "2.0", id, result: { protocolVersion: 1, agentCapabilities: {} } });
          return;
        }
        if (msg.method === "session/list") {
          send({ jsonrpc: "2.0", id, result: { sessions: [] } });
          return;
        }
        if (msg.method === "session/resume" || msg.method === "session/load") {
          send({ jsonrpc: "2.0", id, result: { sessionId: (msg.params as { sessionId: string }).sessionId } });
          return;
        }
        if (msg.method === "session/set_config_option" || msg.method === "session/close") {
          send({ jsonrpc: "2.0", id, result: {} });
          return;
        }
        if (msg.method === "session/prompt") {
          const p = msg.params as { sessionId: string; prompt: Array<{ text?: string }> };
          const text = p.prompt[0]?.text ?? "";
          deliveredPrompts.push({ sessionId: p.sessionId, text });
          if (failNextPromptWithQuota) {
            failNextPromptWithQuota = false;
            send({
              jsonrpc: "2.0",
              id,
              error: { code: -32000, message: "RESOURCE_EXHAUSTED: 5h quota limit reached" },
            });
            return;
          }
          if (holdPromptResolve === null && text.includes("HOLD_BUSY")) {
            holdPromptResolve = () => {
              send({ jsonrpc: "2.0", id, result: { stopReason: "end_turn" } });
            };
            return;
          }
          send({ jsonrpc: "2.0", id, result: { stopReason: "end_turn" } });
        }
      });

    let remaining5h = 0; // Start on 5h quota cooldown!
    const agyCli = createMockAgyCli(() => remaining5h, "2026-12-16T14:00:00Z");
    const acpEngine = new AcpEngine({
      client: new AcpClient(transportFactory),
      cliBrainDir,
      extraAllowedCwds: [akagiHomeDir],
    });
    const config = {
      ...loadConfig({}),
      dataDir,
      projectsDir: path.join(tmp, "projects"),
      antigravityBrainDir: path.join(tmp, "brain"),
      antigravityCliBrainDir: cliBrainDir,
      akagiHomeDir,
      uploadsDir: path.join(dataDir, "uploads"),
    };

    const { app, pairing, akagiPulse } = await createServer(config, {
      acpEngine,
      agyCli,
    });
    const interruptedEvents: Array<{ timerId: string; reason: string }> = [];
    akagiPulse.onTimerInterrupted((ev) => interruptedEvents.push(ev));

    try {
      const ch = pairing.getOrCreateChallenge();
      const ex = pairing.exchangePin(ch.pin, "Pixel");
      const phoneAuth = { authorization: `Bearer ${ex!.accessToken}` };

      // 1. 5h quota cooldown blocks delivery cleanly with resetAt (does NOT dispatch to ACP)
      const cooldownRes = await app.inject({
        method: "POST",
        url: "/api/v1/akagi/timers/deliver",
        headers: phoneAuth,
        payload: {
          timerId: "alarm-1",
          kind: "alarm",
          roomId: roomA,
          fireAt: "2026-12-16T09:00:00+07:00",
          prompt: "Check dinner",
          lateByMinutes: 2,
          deliveryKey: "alarm-1:2026-12-16T09:00:00+07:00",
        },
      });
      expect(cooldownRes.statusCode).toBe(200);
      expect(cooldownRes.json()).toMatchObject({
        status: "quota_cooldown",
        window: "5h",
        resetAt: "2026-12-16T14:00:00Z",
      });
      expect(deliveredPrompts).toHaveLength(0);

      // 2. Quota resets -> User triggers Manual 1-Click Recover!
      remaining5h = 0.85;
      const recoverRes = await app.inject({
        method: "POST",
        url: "/api/v1/akagi/timers/deliver",
        headers: phoneAuth,
        payload: {
          timerId: "alarm-1",
          kind: "alarm",
          roomId: roomA,
          fireAt: "2026-12-16T09:00:00+07:00",
          prompt: "Check dinner",
          lateByMinutes: 120,
          deliveryKey: "alarm-1:2026-12-16T09:00:00+07:00",
          manualRecover: true,
          recoveryReason: "quota_5h_cooldown",
        },
      });
      expect(recoverRes.statusCode).toBe(200);
      expect(recoverRes.json()).toMatchObject({ status: "delivered", duplicate: false });
      await waitFor(() => deliveredPrompts.length === 1);
      expect(deliveredPrompts[0]!.text).toContain(
        "[AKAGI-TIMER kind=alarm id=alarm-1 due=2026-12-16T09:00:00+07:00 late_by=120m recovered=manual recovery_reason=quota_5h_cooldown]",
      );

      // 3. AT2 Idempotency: duplicate non-manual retry returns duplicate=true without re-sending
      const dupRes = await app.inject({
        method: "POST",
        url: "/api/v1/akagi/timers/deliver",
        headers: phoneAuth,
        payload: {
          timerId: "alarm-1",
          kind: "alarm",
          roomId: roomA,
          fireAt: "2026-12-16T09:00:00+07:00",
          prompt: "Check dinner",
          lateByMinutes: 121,
          deliveryKey: "alarm-1:2026-12-16T09:00:00+07:00",
        },
      });
      expect(dupRes.json()).toMatchObject({ status: "delivered", duplicate: true });
      expect(deliveredPrompts).toHaveLength(1);

      // 4. Busy deferral: start a held turn, verify timer returns busy without interrupting
      await acpEngine.sendMessage({ conversationId: roomA, content: "HOLD_BUSY turn" });
      expect(acpEngine.isForegroundBusy(roomA)).toBe(true);
      const busyRes = await app.inject({
        method: "POST",
        url: "/api/v1/akagi/timers/deliver",
        headers: phoneAuth,
        payload: {
          timerId: "heartbeat",
          kind: "heartbeat",
          roomId: roomA,
          fireAt: "2026-12-16T10:00:00+07:00",
          prompt: "Pulse",
          lateByMinutes: 0,
          deliveryKey: "heartbeat:2026-12-16T10:00:00+07:00",
        },
      });
      expect(busyRes.json()).toMatchObject({ status: "busy" });
      holdPromptResolve!();
      await waitFor(() => !acpEngine.isForegroundBusy(roomA));

      // 5. Reactive quota error mid-turn emits akagi.timer_interrupted & clears deliveryKey
      failNextPromptWithQuota = true;
      const reactiveRes = await app.inject({
        method: "POST",
        url: "/api/v1/akagi/timers/deliver",
        headers: phoneAuth,
        payload: {
          timerId: "alarm-reactive",
          kind: "alarm",
          roomId: roomA,
          fireAt: "2026-12-16T11:00:00+07:00",
          prompt: "Reactive check",
          lateByMinutes: 0,
          deliveryKey: "alarm-reactive:2026-12-16T11:00:00+07:00",
        },
      });
      expect(reactiveRes.json().status).toBe("delivered");
      await waitFor(() => interruptedEvents.length === 1);
      expect(interruptedEvents[0]).toMatchObject({
        timerId: "alarm-reactive",
        reason: "quota_5h_cooldown",
      });

      // 6. Deleted room -> returns room_not_found and sends fallback notice to current_room
      const missingRes = await app.inject({
        method: "POST",
        url: "/api/v1/akagi/timers/deliver",
        headers: phoneAuth,
        payload: {
          timerId: "alarm-dead",
          kind: "alarm",
          roomId: deadRoom,
          fireAt: "2026-12-16T11:30:00+07:00",
          prompt: "Ghost",
          lateByMinutes: 0,
          deliveryKey: "alarm-dead:2026-12-16T11:30:00+07:00",
        },
      });
      expect(missingRes.json()).toMatchObject({
        status: "room_not_found",
        fallbackNotified: true,
      });
      await waitFor(() =>
        deliveredPrompts.some(
          (p) => p.sessionId === roomFallback && p.text.includes("[AKAGI-NOTICE"),
        ),
      );
    } finally {
      await app.close();
    }
  });

  it("AT3 + Summon: hop writes tail, updates rooms.json, moves heartbeat preserving fire_at, and summon sends [AKAGI-SUMMON] without moving heartbeat", async () => {
    const tmp = await mkTmp("agy-rooms-");
    const dataDir = path.join(tmp, "data");
    const cliBrainDir = path.join(tmp, "cli-brain");
    const akagiHomeDir = path.join(tmp, "akagi");

    const roomA = "a045e97f-f464-4669-a80b-dfd5e0d185e0";
    const roomB = "1c99ebe5-cc6e-4aca-b1b4-c5acd7a0bd05";
    const roomC = "3d88ebe5-cc6e-4aca-b1b4-c5acd7a0bd99";

    for (const rid of [roomA, roomB, roomC]) {
      const logs = path.join(cliBrainDir, rid, ".system_generated", "logs");
      await fs.mkdir(logs, { recursive: true });
      await fs.writeFile(
        path.join(logs, "transcript.jsonl"),
        `${JSON.stringify({
          step_index: 0,
          type: "USER_INPUT",
          status: "DONE",
          created_at: "2026-12-16T06:10:00Z",
          content: `<USER_REQUEST>Hello from ${rid}</USER_REQUEST><ADDITIONAL_METADATA>meta</ADDITIONAL_METADATA>`,
        })}\n${JSON.stringify({
          step_index: 1,
          type: "PLANNER_RESPONSE",
          status: "DONE",
          created_at: "2026-12-16T06:11:00Z",
          content: "Hey Shine, ready when you are.",
        })}\n`,
        "utf8",
      );
    }

    await fs.mkdir(path.join(akagiHomeDir, "state"), { recursive: true });
    await fs.writeFile(
      path.join(akagiHomeDir, "state", "rooms.json"),
      JSON.stringify({
        version: 1,
        current_room: roomA,
        heartbeat: { room_id: roomA },
        rooms: {
          [roomA]: { name: "Main Room", brief: "Finished testing pulse." },
          [roomB]: { name: "Bedroom", brief: "Morning chat." },
        },
      }),
      "utf8",
    );

    const prompts: Array<{ sessionId: string; text: string }> = [];
    const acpEngine = new AcpEngine({
      client: new AcpClient(
        () =>
          new ScriptedAcpTransport((msg, send) => {
            const id = msg.id;
            if (msg.method === "initialize") {
              send({ jsonrpc: "2.0", id, result: { protocolVersion: 1, agentCapabilities: {} } });
            } else if (msg.method === "session/list") {
              send({ jsonrpc: "2.0", id, result: { sessions: [] } });
            } else if (msg.method === "session/resume" || msg.method === "session/load") {
              send({
                jsonrpc: "2.0",
                id,
                result: { sessionId: (msg.params as { sessionId: string }).sessionId },
              });
            } else if (
              msg.method === "session/set_config_option" ||
              msg.method === "session/close"
            ) {
              send({ jsonrpc: "2.0", id, result: {} });
            } else if (msg.method === "session/prompt") {
              const p = msg.params as { sessionId: string; prompt: Array<{ text?: string }> };
              prompts.push({ sessionId: p.sessionId, text: p.prompt[0]?.text ?? "" });
              send({ jsonrpc: "2.0", id, result: { stopReason: "end_turn" } });
            }
          }),
      ),
      cliBrainDir,
      extraAllowedCwds: [akagiHomeDir],
    });

    const config = {
      ...loadConfig({}),
      dataDir,
      projectsDir: path.join(tmp, "projects"),
      antigravityBrainDir: path.join(tmp, "brain"),
      antigravityCliBrainDir: cliBrainDir,
      akagiHomeDir,
      uploadsDir: path.join(dataDir, "uploads"),
    };

    const { app, pairing } = await createServer(config, { acpEngine });
    try {
      // Arm heartbeat in roomA first
      const fireAt = "2026-12-16T15:45:00+07:00";
      await app.inject({
        method: "POST",
        url: "/akagi/pulse",
        payload: {
          cmd: "timer.set",
          timer: {
            id: "heartbeat",
            kind: "heartbeat",
            room_id: roomA,
            fire_at: fireAt,
            prompt: "Pulse",
          },
        },
      });

      // AT3: Hop from roomA -> roomB
      const hopRes = await app.inject({
        method: "POST",
        url: "/akagi/rooms/hop",
        payload: { to: roomB },
      });
      expect(hopRes.statusCode).toBe(200);
      expect(hopRes.json()).toMatchObject({
        ok: true,
        fromRoomId: roomA,
        toRoomId: roomB,
        tailCount: 2,
        nextHeartbeatFireAt: fireAt,
        dispatched: true,
      });
      expect(hopRes.json().message).toContain(`Next beat at ${fireAt}.`);
      await waitFor(() =>
        prompts.some((p) => p.sessionId === roomB && p.text.includes("[AKAGI-HOP")),
      );

      // Verify tail file was written cleanly (no wrapper tags)
      const tailText = await fs.readFile(
        path.join(akagiHomeDir, "state", "last-room-tail.md"),
        "utf8",
      );
      expect(tailText).toContain(`Hello from ${roomA}`);
      expect(tailText).not.toContain("<USER_REQUEST>");
      expect(tailText).not.toContain("<ADDITIONAL_METADATA>");

      // Verify heartbeat moved to roomB while keeping original fire_at
      const listAfterHop = await app.inject({
        method: "POST",
        url: "/akagi/pulse",
        payload: { cmd: "timer.list" },
      });
      expect(listAfterHop.json().timers[0]).toMatchObject({
        id: "heartbeat",
        room_id: roomB,
        fire_at: fireAt,
      });

      // User-initiated Summon into brand-new roomC (does NOT move heartbeat!)
      const ch = pairing.getOrCreateChallenge();
      const ex = pairing.exchangePin(ch.pin, "Pixel");
      const phoneAuth = { authorization: `Bearer ${ex!.accessToken}` };

      const summonRes = await app.inject({
        method: "POST",
        url: `/api/v1/akagi/rooms/${roomC}/summon`,
        headers: phoneAuth,
        payload: { name: "Side Study" },
      });
      expect(summonRes.statusCode).toBe(202);
      expect(summonRes.json().message).toContain('[AKAGI-SUMMON room="Side Study"');
      expect(summonRes.json().message).toContain(`still in "Bedroom" (${roomB})`);

      const roomsAfterSummon = await app.inject({
        method: "GET",
        url: "/api/v1/akagi/rooms",
        headers: phoneAuth,
      });
      expect(roomsAfterSummon.statusCode).toBe(200);
      // Heartbeat stayed in roomB!
      expect(roomsAfterSummon.json().heartbeatRoomId).toBe(roomB);
      expect(
        (roomsAfterSummon.json().rooms as Array<{ id: string; name: string }>).some(
          (r) => r.id === roomC && r.name === "Side Study",
        ),
      ).toBe(true);

      // Summon on non-ACP / missing room returns 409
      const badSummon = await app.inject({
        method: "POST",
        url: "/api/v1/akagi/rooms/nonexistent-live-session/summon",
        headers: phoneAuth,
        payload: {},
      });
      expect(badSummon.statusCode).toBe(409);
    } finally {
      await app.close();
    }
  });

  it("resolves rollback-rebound acpSessionId across ensureRoomSession, hop, deliverTimer, getSnapshot, getTimersForRoom, and syncs room name on conversation rename", async () => {
    const tmp = await mkTmp("agy-rebound-room-");
    const dataDir = path.join(tmp, "data");
    const akagiHomeDir = path.join(tmp, "akagi");
    const cliBrainDir = path.join(tmp, "cli-brain");
    await fs.mkdir(path.join(akagiHomeDir, "state"), { recursive: true });

    const convIdA = "11111111-1111-4111-8111-111111111111";
    const convIdB = "22222222-2222-4222-8222-222222222222";
    const reboundAcpIdB = "a045e97f-f464-4669-a80b-dfd5e0d185e0";

    // Create cliBrainDir/<reboundAcpIdB> on disk — previously this caused ensureRoomSession
    // to spawn a duplicate phantom session when called with reboundAcpIdB!
    await fs.mkdir(path.join(cliBrainDir, reboundAcpIdB), { recursive: true });
    await fs.mkdir(dataDir, { recursive: true });

    // Pre-persist two ACP sessions where convIdB has been rollback-rebound to reboundAcpIdB
    const nowIso = "2026-12-16T08:00:00.000Z";
    const makeSummary = (id: string, title: string) => ({
      id,
      engine: "acp",
      projectId: null,
      title,
      summary: null,
      runState: "RUN_STATE_IDLE",
      activityPhase: "idle",
      activeBackgroundTaskCount: 0,
      permissionMode: "request_review",
      contextUsage: null,
      pinned: false,
      starred: false,
      archived: false,
      createdAt: nowIso,
      updatedAt: nowIso,
      capabilities: {
        tokenStreaming: true,
        canApproveTools: true,
        canAnswerQuestions: true,
        canCancelTurn: true,
        canSteerTurn: true,
      },
    });
    await fs.writeFile(
      path.join(dataDir, "acp-sessions.json"),
      JSON.stringify(
        {
          version: 2,
          sessions: [
            {
              summary: makeSummary(convIdA, "Living Room"),
              acpSessionId: convIdA,
              steps: [],
              cwd: akagiHomeDir,
            },
            {
              summary: makeSummary(convIdB, "Study"),
              acpSessionId: reboundAcpIdB,
              steps: [],
              cwd: akagiHomeDir,
            },
          ],
          deletedIds: [],
        },
        null,
        2,
      ),
      "utf8",
    );

    // Register rooms.json using reboundAcpIdB (what Akagi sees in ANTIGRAVITY_CONVERSATION_ID)
    await fs.writeFile(
      path.join(akagiHomeDir, "state", "rooms.json"),
      JSON.stringify(
        {
          version: 1,
          current_room: convIdA,
          heartbeat: { room_id: convIdA },
          rooms: {
            [convIdA]: { name: "Living Room", purpose: "main", brief: "Chilling" },
            [reboundAcpIdB]: { name: "Study", purpose: "focus", brief: "Deep work" },
          },
        },
        null,
        2,
      ),
      "utf8",
    );

    const promptedSessionIds: string[] = [];
    const customAcpEngine = new AcpEngine({
      client: new AcpClient(
        () =>
          new ScriptedAcpTransport((msg, send) => {
            const id = msg.id;
            if (msg.method === "initialize") {
              send({ jsonrpc: "2.0", id, result: { protocolVersion: 1, agentCapabilities: {} } });
            } else if (
              msg.method === "session/resume" ||
              msg.method === "session/load" ||
              msg.method === "session/set_config_option" ||
              msg.method === "session/set_mode"
            ) {
              send({ jsonrpc: "2.0", id, result: {} });
            } else if (msg.method === "session/fork") {
              send({ jsonrpc: "2.0", id, result: { sessionId: `fork-${id}` } });
            } else if (msg.method === "session/list") {
              send({ jsonrpc: "2.0", id, result: { sessions: [] } });
            } else if (msg.method === "session/prompt") {
              const sid = (msg.params as Record<string, unknown>).sessionId as string;
              promptedSessionIds.push(sid);
              send({
                jsonrpc: "2.0",
                method: "session/update",
                params: {
                  sessionId: sid,
                  update: {
                    sessionUpdate: "agent_message_chunk",
                    content: { type: "text", text: "Roger that!" },
                  },
                },
              });
              send({ jsonrpc: "2.0", id, result: { stopReason: "end_turn" } });
            }
          }),
      ),
      storageFilePath: path.join(dataDir, "acp-sessions.json"),
      cliBrainDir,
      extraAllowedCwds: [akagiHomeDir],
      idleTimeoutMs: 0,
    });

    const baseCfg = loadConfig();
    const config = {
      ...baseCfg,
      dataDir,
      projectsDir: path.join(tmp, "projects"),
      antigravityBrainDir: path.join(tmp, "brain"),
      antigravityCliBrainDir: cliBrainDir,
      akagiHomeDir,
      uploadsDir: path.join(dataDir, "uploads"),
    };

    const { app, pairing, acpEngine, akagiPulse, akagiRooms } = await createServer(config, {
      acpEngine: customAcpEngine,
      agyCli: createMockAgyCli(() => 0.9),
    });

    try {
      const ch = pairing.getOrCreateChallenge();
      const ex = pairing.exchangePin(ch.pin, "Pixel");
      const phoneAuth = { authorization: `Bearer ${ex!.accessToken}` };

      // 1. resolveConversationId maps both canonical ID and rebound acpSessionId -> convIdB
      expect(acpEngine.resolveConversationId(convIdB)).toBe(convIdB);
      expect(acpEngine.resolveConversationId(reboundAcpIdB)).toBe(convIdB);

      // 2. ensureRoomSession(reboundAcpIdB) returns ready WITHOUT creating a duplicate session
      const ready = await acpEngine.ensureRoomSession(reboundAcpIdB, akagiHomeDir, "Study");
      expect(ready).toBe("ready");
      expect((await acpEngine.listConversations()).conversations).toHaveLength(2);

      // 3. PATCH /api/v1/conversations/:convIdB syncs room name in state/rooms.json
      const renameRes = await app.inject({
        method: "PATCH",
        url: `/api/v1/conversations/${convIdB}`,
        headers: phoneAuth,
        payload: { title: "Cozy Study" },
      });
      expect(renameRes.statusCode).toBe(200);
      expect(renameRes.json().title).toBe("Cozy Study");

      // 4. GET /api/v1/akagi/rooms exposes canonical conversationId and updated room name
      const roomsRes = await app.inject({
        method: "GET",
        url: "/api/v1/akagi/rooms",
        headers: phoneAuth,
      });
      expect(roomsRes.statusCode).toBe(200);
      const studyRoom = (
        roomsRes.json().rooms as Array<{ id: string; conversationId: string; name: string }>
      ).find((r) => r.id === reboundAcpIdB);
      expect(studyRoom).toMatchObject({
        id: reboundAcpIdB,
        conversationId: convIdB,
        name: "Cozy Study",
      });

      // 5. Hop into reboundAcpIdB delivers into canonical convIdB with no duplicate session
      const hopRes = await app.inject({
        method: "POST",
        url: "/akagi/rooms/hop",
        payload: { to: reboundAcpIdB, from: convIdA },
      });
      expect(hopRes.statusCode).toBe(200);
      await waitFor(() => acpEngine.getTranscript(convIdB).length >= 2);
      expect((await acpEngine.listConversations()).conversations).toHaveLength(2);
      expect(acpEngine.getTranscript(convIdB)[0]?.content).toContain("[AKAGI-HOP");
      expect(promptedSessionIds[0]).toBe(reboundAcpIdB);

      // 6. Timer registered against reboundAcpIdB matches getTimersForRoom(convIdB) and delivers cleanly
      await akagiPulse.syncTimers([
        {
          id: "alarm-rebound",
          kind: "alarm",
          roomId: reboundAcpIdB,
          fireAt: "2026-12-16T10:00:00.000Z",
          prompt: "Check the kettle.",
          label: "Kettle",
          onLate: "deliver",
          maxLateMinutes: null,
          status: "pending",
          createdAt: nowIso,
          deliveredAt: null,
        },
      ]);
      expect(akagiPulse.getTimersForRoom(convIdB).map((t) => t.id)).toEqual(["alarm-rebound"]);
      expect(akagiPulse.getTimersForRoom(reboundAcpIdB).map((t) => t.id)).toEqual([
        "alarm-rebound",
      ]);

      const deliverRes = await app.inject({
        method: "POST",
        url: "/api/v1/akagi/timers/deliver",
        headers: phoneAuth,
        payload: {
          timerId: "alarm-rebound",
          kind: "alarm",
          roomId: reboundAcpIdB,
          fireAt: "2026-12-16T10:00:00.000Z",
          prompt: "Check the kettle.",
          label: "Kettle",
          lateByMinutes: 0,
          deliveryKey: "alarm-rebound:2026-12-16T10:00:00.000Z",
        },
      });
      expect(deliverRes.statusCode).toBe(200);
      expect(deliverRes.json()).toMatchObject({
        status: "delivered",
        deliveredToRoomId: convIdB,
      });
      await waitFor(() => acpEngine.getTranscript(convIdB).length >= 4);
      expect((await acpEngine.listConversations()).conversations).toHaveLength(2);
      expect(
        acpEngine.getTranscript(convIdB).some((s) => s.content?.includes("[AKAGI-TIMER")),
      ).toBe(true);

      // Snapshot still reports canonical conversationId
      const snap = await akagiRooms.getSnapshot();
      expect(snap.rooms.find((r) => r.id === reboundAcpIdB)?.conversationId).toBe(convIdB);
    } finally {
      await app.close();
    }
  });

  it("fast-paths ensureRoomSession via direct cliBrainDir without session/list and includes clock-synced timing context in [AKAGI-TIMER ...]", async () => {
    const tmp = await mkTmp("agy-fast-room-");
    const dataDir = path.join(tmp, "data");
    const cliBrainDir = path.join(tmp, "cli-brain");
    const akagiHomeDir = path.join(tmp, "akagi");
    const roomId = "77777777-7777-4777-8777-777777777777";

    const logs = path.join(cliBrainDir, roomId, ".system_generated", "logs");
    await fs.mkdir(logs, { recursive: true });
    await fs.writeFile(
      path.join(logs, "transcript.jsonl"),
      `${JSON.stringify({
        step_index: 0,
        type: "USER_INPUT",
        status: "DONE",
        created_at: "2026-12-16T06:00:00Z",
        content: "<USER_REQUEST>Wake up room</USER_REQUEST>",
      })}\n`,
      "utf8",
    );

    let sessionListCalls = 0;
    const deliveredTexts: string[] = [];
    const customAcpEngine = new AcpEngine({
      client: new AcpClient(
        () =>
          new ScriptedAcpTransport((msg, send) => {
            const id = msg.id;
            if (msg.method === "initialize") {
              send({ jsonrpc: "2.0", id, result: { protocolVersion: 1, agentCapabilities: {} } });
            } else if (msg.method === "session/list") {
              sessionListCalls += 1;
              send({ jsonrpc: "2.0", id, result: { sessions: [] } });
            } else if (
              msg.method === "session/resume" ||
              msg.method === "session/load" ||
              msg.method === "session/set_config_option"
            ) {
              send({ jsonrpc: "2.0", id, result: {} });
            } else if (msg.method === "session/prompt") {
              const p = msg.params as { prompt: Array<{ text?: string }> };
              deliveredTexts.push(p.prompt[0]?.text ?? "");
              send({ jsonrpc: "2.0", id, result: { stopReason: "end_turn" } });
            }
          }),
      ),
      cliBrainDir,
      extraAllowedCwds: [akagiHomeDir],
      idleTimeoutMs: 0,
    });

    const config = {
      ...loadConfig({}),
      dataDir,
      projectsDir: path.join(tmp, "projects"),
      antigravityBrainDir: path.join(tmp, "brain"),
      antigravityCliBrainDir: cliBrainDir,
      akagiHomeDir,
      uploadsDir: path.join(dataDir, "uploads"),
    };

    const { app, pairing } = await createServer(config, {
      acpEngine: customAcpEngine,
      agyCli: createMockAgyCli(() => 0.9),
    });

    try {
      const ch = pairing.getOrCreateChallenge();
      const ex = pairing.exchangePin(ch.pin, "Pixel");
      const phoneAuth = { authorization: `Bearer ${ex!.accessToken}` };

      const res = await app.inject({
        method: "POST",
        url: "/api/v1/akagi/timers/deliver",
        headers: phoneAuth,
        payload: {
          timerId: "heartbeat",
          kind: "heartbeat",
          roomId,
          fireAt: "2026-12-16T10:00:00Z",
          prompt: "Delayed check-in",
          lateByMinutes: 4,
          lateBySeconds: 265,
          clientClockOffsetMs: -3200,
          triggerSource: "delayed_catchup",
          deliveryKey: "heartbeat:2026-12-16T10:00:00Z",
        },
      });
      expect(res.statusCode).toBe(200);
      expect(res.json()).toMatchObject({ status: "delivered", duplicate: false });
      await waitFor(() => deliveredTexts.length === 1);

      // Zero session/list calls because cliBrainDir/<roomId> fast-path succeeded directly!
      expect(sessionListCalls).toBe(0);
      expect(deliveredTexts[0]).toContain("late_by=4m");
      expect(deliveredTexts[0]).toContain("late_sec=265s");
      expect(deliveredTexts[0]).toContain("trigger=delayed_catchup");
      expect(deliveredTexts[0]).toContain("clock_offset_ms=-3200");
    } finally {
      await app.close();
    }
  });
});
