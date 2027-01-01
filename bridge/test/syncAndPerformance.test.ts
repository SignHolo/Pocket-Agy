import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { PassThrough } from "node:stream";
import { gunzipSync } from "node:zlib";
import { afterEach, describe, expect, it } from "vitest";
import { loadConfig } from "../src/config.js";
import type { AcpTransport } from "../src/engines/acp/acpClient.js";
import { AcpEngine } from "../src/engines/acp/index.js";
import { ConversationCache } from "../src/engines/liveAgy2/conversationCache.js";
import { ConversationServiceClient } from "../src/engines/liveAgy2/conversationClient.js";
import { LiveAgy2Engine } from "../src/engines/liveAgy2/index.js";
import {
  TranscriptStore,
  TranscriptWatcher,
  type TranscriptStep,
} from "../src/engines/liveAgy2/transcriptReader.js";
import { createServer } from "../src/server.js";
import { AgyCliService } from "../src/services/agyCliService.js";
import { MessageQueueService } from "../src/services/messageQueueService.js";
import { getProjectDiffSummary } from "../src/services/workspaceService.js";

async function waitFor(
  predicate: () => boolean,
  timeoutMs = 3_000,
  stepMs = 20,
): Promise<void> {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (predicate()) return;
    await new Promise((r) => setTimeout(r, stepMs));
  }
  throw new Error(`Timed out after ${timeoutMs}ms waiting for condition`);
}

class SimpleMockAcpTransport implements AcpTransport {
  public readonly stdin = new PassThrough();
  public readonly stdout = new PassThrough();
  private buffer = "";

  public constructor(
    private readonly onMessage: (
      msg: Record<string, unknown>,
      send: (payload: Record<string, unknown>) => void,
    ) => void,
  ) {
    this.stdin.setEncoding("utf8");
    this.stdin.on("data", (chunk: string) => {
      this.buffer += chunk;
      let idx = this.buffer.indexOf("\n");
      while (idx >= 0) {
        const line = this.buffer.slice(0, idx).trim();
        this.buffer = this.buffer.slice(idx + 1);
        if (line.length > 0) {
          const parsed = JSON.parse(line) as Record<string, unknown>;
          this.onMessage(parsed, (payload) => {
            this.stdout.write(`${JSON.stringify(payload)}\n`);
          });
        }
        idx = this.buffer.indexOf("\n");
      }
    });
  }

  public close(): void {
    this.stdin.end();
    this.stdout.end();
  }

  public onExit(): void {
    // No-op in mock
  }
}

describe("Bridge sync, caching & performance regressions", () => {
  const tempDirs: string[] = [];

  afterEach(async () => {
    await Promise.all(
      tempDirs.splice(0).map((dir) => fs.rm(dir, { recursive: true, force: true })),
    );
  });

  it("ConversationCache preserves concurrent local mutations/deletes across slow sweeps and skips identical upserts", async () => {
    const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), "pocket-agy-tomb-"));
    tempDirs.push(tmpDir);
    const cacheFilePath = path.join(tmpDir, "conversations-cache.json");

    let releasePage2!: () => void;
    const page2Gate = new Promise<void>((resolve) => {
      releasePage2 = resolve;
    });

    const fetchMock: typeof fetch = async (_input, init) => {
      const body = JSON.parse(String(init?.body ?? "{}")) as { pageToken?: string };
      if (!body.pageToken) {
        return new Response(
          JSON.stringify({
            conversations: [
              {
                id: "conv-keep",
                annotations: { title: "Old Title" },
                state: { runState: "RUN_STATE_IDLE", updateTime: "2026-12-10T01:00:00Z" },
              },
              {
                id: "conv-delete",
                annotations: { title: "To Delete" },
                state: { runState: "RUN_STATE_IDLE", updateTime: "2026-12-10T00:50:00Z" },
              },
            ],
            nextPageToken: "page-2",
          }),
          { status: 200 },
        );
      }
      await page2Gate;
      return new Response(
        JSON.stringify({
          conversations: [
            {
              id: "conv-old",
              annotations: { title: "Older Chat" },
              state: { runState: "RUN_STATE_IDLE", updateTime: "2026-12-09T01:00:00Z" },
            },
          ],
        }),
        { status: 200 },
      );
    };

    const client = new ConversationServiceClient({
      lsAddress: "127.0.0.1:54321",
      csrfToken: "tok",
      fetchImpl: fetchMock,
    });

    const deltas: Array<{ upserted: number; deleted: number }> = [];
    const cache = new ConversationCache(client, {
      cacheFilePath,
      pageSize: 2,
      maxPages: 4,
      saveDebounceMs: 25,
      onDelta: (d) =>
        deltas.push({ upserted: d.upserted.length, deleted: d.deletedIds.length }),
    });

    const sweepPromise = cache.triggerBackgroundRefresh();
    await waitFor(() => cache.size() === 2);

    // Mutate while sweep is still waiting on Page 2
    const renamed = cache.getCached("conv-keep")!;
    expect(cache.upsert({ ...renamed }, { localMutation: false })).toBe(false);
    expect(
      cache.upsert({ ...renamed, title: "Renamed Live", pinned: true }, { localMutation: true }),
    ).toBe(true);
    cache.remove("conv-delete");
    cache.upsert(
      {
        ...renamed,
        id: "conv-new-idle",
        title: "Created Mid-Sweep",
        pinned: false,
      },
      { localMutation: true },
    );

    releasePage2();
    await sweepPromise;

    const listed = await cache.listConversations({ pageSize: 10 });
    expect(listed.conversations.map((c) => c.id)).toContain("conv-new-idle");
    expect(listed.conversations.map((c) => c.id)).not.toContain("conv-delete");
    expect(listed.conversations.find((c) => c.id === "conv-keep")?.title).toBe(
      "Renamed Live",
    );
    expect(deltas.some((d) => d.deleted > 0)).toBe(true);
    await cache.flush();
  });

  it("TranscriptWatcher emits updated in-place step transitions (RUNNING -> DONE)", async () => {
    const brainDir = await fs.mkdtemp(path.join(os.tmpdir(), "pocket-agy-inplace-"));
    tempDirs.push(brainDir);

    const convId = "conv-inplace";
    const logsDir = path.join(brainDir, convId, ".system_generated", "logs");
    const transcriptFile = path.join(logsDir, "transcript.jsonl");
    await fs.mkdir(logsDir, { recursive: true });
    await fs.writeFile(
      transcriptFile,
      JSON.stringify({
        step_index: 0,
        source: "MODEL",
        type: "PLANNER_RESPONSE",
        status: "RUNNING",
        created_at: "2026-12-10T01:00:00Z",
        content: "Working...",
        tool_calls: [{ name: "ask_question", status: "RUNNING" }],
      }) + "\n",
      "utf8",
    );

    const received: TranscriptStep[] = [];
    const watcher = new TranscriptWatcher({
      brainDir,
      conversationId: convId,
      afterStepIndex: -1,
      pollIntervalMs: 40,
      onStep: (step) => received.push(step),
    });

    try {
      watcher.start();
      await waitFor(() => received.length === 1);
      expect(received[0]?.status).toBe("RUNNING");

      // Append updated line with the SAME step_index: 0 transitioning to DONE
      await fs.appendFile(
        transcriptFile,
        JSON.stringify({
          step_index: 0,
          source: "MODEL",
          type: "PLANNER_RESPONSE",
          status: "DONE",
          created_at: "2026-12-10T01:00:05Z",
          content: "Finished cleanly!",
          tool_calls: [{ name: "ask_question", status: "DONE" }],
        }) + "\n",
        "utf8",
      );

      await waitFor(() => received.length === 2);
      expect(received[1]?.stepIndex).toBe(0);
      expect(received[1]?.status).toBe("DONE");
      expect(received[1]?.content).toBe("Finished cleanly!");
    } finally {
      watcher.stop();
    }
  });

  it("replays ACP activeTurn snapshot & pending permission on reconnect, supports subscribe_global, gzip, and ETag/pagination", async () => {
    const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), "pocket-agy-acp-rec-"));
    tempDirs.push(tmpDir);

    const acpEngine = new AcpEngine({
      transportFactory: () =>
        new SimpleMockAcpTransport((msg, send) => {
          const id = msg.id as number | undefined;
          const method = msg.method as string | undefined;
          if (method === "initialize") {
            send({ jsonrpc: "2.0", id, result: { protocolVersion: 1 } });
          } else if (method === "session/new") {
            send({ jsonrpc: "2.0", id, result: { sessionId: "acp-rec-1" } });
          } else if (method === "session/prompt") {
            send({
              jsonrpc: "2.0",
              method: "session/update",
              params: {
                sessionId: "acp-rec-1",
                update: {
                  sessionUpdate: "agent_message_chunk",
                  content: { type: "text", text: "In-flight partial response" },
                },
              },
            });
            send({
              jsonrpc: "2.0",
              id: 700,
              method: "session/request_permission",
              params: {
                sessionId: "acp-rec-1",
                toolCall: { title: "run_command", rawInput: { CommandLine: "pnpm test" } },
                options: [{ optionId: "allow", kind: "allow_once" }],
              },
            });
          }
        }),
    });

    const baseConfig = loadConfig({
      POCKET_AGY_LOG_LEVEL: "silent",
      ANTIGRAVITY_EXECUTABLE_DATA_DIR: path.join(tmpDir, "data"),
    });
    const config = {
      ...baseConfig,
      antigravityBrainDir: path.join(tmpDir, "brain"),
      projectsDir: path.join(tmpDir, "projects"),
    };

    // Write a large transcript to test pagination + ETag + gzip compression
    const largeLogs = path.join(
      config.antigravityBrainDir,
      "conv-big",
      ".system_generated",
      "logs",
    );
    await fs.mkdir(largeLogs, { recursive: true });
    const bigLines: string[] = [];
    for (let i = 0; i < 10; i += 1) {
      bigLines.push(
        JSON.stringify({
          step_index: i,
          source: i % 2 === 0 ? "USER_EXPLICIT" : "MODEL",
          type: i % 2 === 0 ? "USER_INPUT" : "PLANNER_RESPONSE",
          status: "DONE",
          created_at: `2026-12-10T01:00:0${i}Z`,
          content: `Step ${i} payload ${"x".repeat(250)}`,
        }),
      );
    }
    await fs.writeFile(
      path.join(largeLogs, "transcript.jsonl"),
      `${bigLines.join("\n")}\n`,
      "utf8",
    );

    const { app, pairing } = await createServer(config, { acpEngine });

    try {
      await app.ready();
      const challenge = pairing.getOrCreateChallenge();
      const pairRes = await app.inject({
        method: "POST",
        url: "/api/v1/pair/exchange",
        payload: { pin: challenge.pin, deviceName: "Test Phone", platform: "android" },
      });
      const { accessToken, deviceId } = pairRes.json() as {
        accessToken: string;
        deviceId: string;
      };
      const auth = { authorization: `Bearer ${accessToken}` };

      // 1. Test gzip compression + ETag + limit/beforeStepIndex pagination
      const pageRes = await app.inject({
        method: "GET",
        url: "/api/v1/conversations/conv-big/transcript?limit=4",
        headers: { ...auth, "accept-encoding": "gzip" },
      });
      expect(pageRes.statusCode).toBe(200);
      expect(pageRes.headers["content-encoding"]).toBe("gzip");
      expect(pageRes.headers.etag).toBeTruthy();
      const unzipped = JSON.parse(gunzipSync(pageRes.rawPayload).toString("utf8")) as {
        steps: Array<{ stepIndex: number }>;
        hasMore: boolean;
      };
      expect(unzipped.steps.map((s) => s.stepIndex)).toEqual([6, 7, 8, 9]);
      expect(unzipped.hasMore).toBe(true);

      const notModRes = await app.inject({
        method: "GET",
        url: "/api/v1/conversations/conv-big/transcript?limit=4",
        headers: { ...auth, "if-none-match": String(pageRes.headers.etag) },
      });
      expect(notModRes.statusCode).toBe(304);

      // 2. Test subscribe_global + ACP create -> live conversations.delta
      const globalFrames: Array<Record<string, unknown>> = [];
      const globalWs = await app.injectWS(
        "/ws",
        { headers: auth },
        {
          onInit: (s) => {
            s.on("message", (d) =>
              globalFrames.push(JSON.parse(d.toString()) as Record<string, unknown>),
            );
          },
        },
      );
      await waitFor(() => globalFrames.some((f) => f.type === "hello"));
      globalWs.send(JSON.stringify({ type: "subscribe_global" }));

      const createRes = await app.inject({
        method: "POST",
        url: "/api/v1/conversations",
        headers: auth,
        payload: { engine: "acp", title: "Reconnect Test", prompt: "Start turn" },
      });
      expect(createRes.statusCode).toBe(201);

      await waitFor(() =>
        globalFrames.some((f) => f.type === "conversations.delta"),
      );

      // Wait until ACP mock emits in-flight delta & permission BEFORE subscribing a fresh WS
      await waitFor(() => acpEngine.getRecoveryState("acp-rec-1").pendingPermissions.length === 1);

      // 3. Connect fresh WS and subscribe -> receives acp.turn_snapshot + pending permission + subscribe.ack!
      const recFrames: Array<Record<string, unknown>> = [];
      let closedCode: number | undefined;
      const recWs = await app.injectWS(
        "/ws",
        { headers: auth },
        {
          onInit: (s) => {
            s.on("message", (d) =>
              recFrames.push(JSON.parse(d.toString()) as Record<string, unknown>),
            );
            s.on("close", (code) => {
              closedCode = code;
            });
          },
        },
      );
      await waitFor(() => recFrames.some((f) => f.type === "hello"));
      recWs.send(
        JSON.stringify({
          type: "subscribe",
          conversationId: "acp-rec-1",
          lastStepIndex: -1,
        }),
      );

      await waitFor(
        () =>
          recFrames.some((f) => f.type === "acp.turn_snapshot") &&
          recFrames.some((f) => f.type === "acp.permission_request") &&
          recFrames.some((f) => f.type === "subscribe.ack"),
      );
      const snap = recFrames.find((f) => f.type === "acp.turn_snapshot");
      expect(snap?.text).toBe("In-flight partial response");

      // 4. Revoking device immediately disconnects active WebSockets
      const revokeRes = await app.inject({
        method: "DELETE",
        url: `/api/v1/devices/${deviceId}`,
        headers: auth,
      });
      expect(revokeRes.statusCode).toBe(204);
      await waitFor(() => closedCode === 4001 || recWs.readyState === 3);

      globalWs.close();
      recWs.close();
    } finally {
      await app.close();
    }
  });

  it("broadcasts projects.updated on PATCH /projects and splits ACP variant model IDs into base model + thought_level", async () => {
    const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), "pocket-agy-proj-acp-"));
    tempDirs.push(tmpDir);

    const setConfigCalls: Array<{ configId: unknown; value: unknown }> = [];
    const acpEngine = new AcpEngine({
      transportFactory: () =>
        new SimpleMockAcpTransport((msg, send) => {
          if (msg.method === "initialize") {
            send({ jsonrpc: "2.0", id: msg.id, result: { protocolVersion: 1 } });
          } else if (msg.method === "session/new") {
            send({
              jsonrpc: "2.0",
              id: msg.id,
              result: {
                sessionId: "acp-model-1",
                models: {
                  availableModels: [
                    { modelId: "family-a-high", name: "Family A (High)" },
                    { modelId: "family-a-xhigh", name: "Family A (XHigh)" },
                  ],
                },
                configOptions: [
                  {
                    id: "model",
                    options: [{ value: "family-a", name: "Family A" }],
                  },
                  {
                    id: "thought_level",
                    options: [
                      { value: "low", name: "Low" },
                      { value: "high", name: "High" },
                      { value: "xhigh", name: "Extra" },
                    ],
                  },
                ],
              },
            });
          } else if (msg.method === "session/set_config_option") {
            const params = (msg.params ?? {}) as Record<string, unknown>;
            setConfigCalls.push({
              configId: params.configId,
              value: params.value,
            });
            send({ jsonrpc: "2.0", id: msg.id, result: {} });
          } else if (msg.method === "session/close") {
            send({ jsonrpc: "2.0", id: msg.id, result: {} });
          }
        }),
    });

    const baseConfig = loadConfig({
      POCKET_AGY_LOG_LEVEL: "silent",
      ANTIGRAVITY_EXECUTABLE_DATA_DIR: path.join(tmpDir, "data"),
    });
    const config = {
      ...baseConfig,
      antigravityBrainDir: path.join(tmpDir, "brain"),
      projectsDir: path.join(tmpDir, "projects"),
    };
    await fs.mkdir(config.projectsDir, { recursive: true });
    await fs.writeFile(
      path.join(config.projectsDir, "p1.json"),
      JSON.stringify({ id: "proj-pin-1", name: "Core Repo" }),
      "utf8",
    );

    const agyCli = new AgyCliService({
      execFileImpl: async (_file, args) => {
        if (args[0] === "models") {
          return {
            stdout: [
              "family-a-high\tFamily A (High)",
              "family-a-xhigh\tFamily A (XHigh)",
              "live-only-pro\tLive Only Pro",
            ].join("\n"),
            stderr: "",
          };
        }
        return { stdout: "", stderr: "" };
      },
    });

    const { app, pairing } = await createServer(config, { acpEngine, agyCli });

    try {
      await app.ready();
      const challenge = pairing.getOrCreateChallenge();
      const pairRes = await app.inject({
        method: "POST",
        url: "/api/v1/pair/exchange",
        payload: { pin: challenge.pin, deviceName: "Test Phone", platform: "android" },
      });
      const { accessToken } = pairRes.json() as { accessToken: string };
      const auth = { authorization: `Bearer ${accessToken}` };

      // Subscribe globally and verify PATCH /api/v1/projects/:id broadcasts projects.updated
      const wsFrames: Array<Record<string, unknown>> = [];
      const ws = await app.injectWS(
        "/ws",
        { headers: auth },
        {
          onInit: (s) => {
            s.on("message", (d) =>
              wsFrames.push(JSON.parse(d.toString()) as Record<string, unknown>),
            );
          },
        },
      );
      await waitFor(() => wsFrames.some((f) => f.type === "hello"));
      ws.send(JSON.stringify({ type: "subscribe_global" }));

      const patchRes = await app.inject({
        method: "PATCH",
        url: "/api/v1/projects/proj-pin-1",
        headers: auth,
        payload: { pinned: true, starred: true },
      });
      expect(patchRes.statusCode).toBe(200);
      expect(patchRes.json()).toMatchObject({
        id: "proj-pin-1",
        pinned: true,
        starred: true,
      });

      await waitFor(() =>
        wsFrames.some((f) => f.type === "projects.updated"),
      );
      const projEvent = wsFrames.find((f) => f.type === "projects.updated") as {
        projects: Array<{ id: string; pinned: boolean; starred: boolean }>;
      };
      expect(projEvent.projects[0]).toMatchObject({
        id: "proj-pin-1",
        pinned: true,
        starred: true,
      });

      // Create ACP session with variant model ID -> splits cleanly into base model + thought_level
      const createAcpRes = await app.inject({
        method: "POST",
        url: "/api/v1/conversations",
        headers: auth,
        payload: {
          engine: "acp",
          projectId: "proj-pin-1",
          model: "family-a-xhigh",
        },
      });
      expect(createAcpRes.statusCode).toBe(201);
      expect(setConfigCalls).toContainEqual({
        configId: "model",
        value: "family-a",
      });
      expect(setConfigCalls).toContainEqual({
        configId: "thought_level",
        value: "xhigh",
      });

      // GET /api/v1/models reflects observed live ACP availability
      const modelsRes = await app.inject({
        method: "GET",
        url: "/api/v1/models",
        headers: auth,
      });
      expect(modelsRes.statusCode).toBe(200);
      const modelsBody = modelsRes.json() as {
        models: Array<{ id: string; availableOnAcp: boolean }>;
      };
      expect(
        modelsBody.models.find((m) => m.id === "family-a-xhigh")?.availableOnAcp,
      ).toBe(true);
      expect(
        modelsBody.models.find((m) => m.id === "live-only-pro")?.availableOnAcp,
      ).toBe(false);

      ws.close();
    } finally {
      await app.close();
    }
  });

  it("retains StreamHub ring buffer across brief disconnects, emits resyncRequired on stale seq, keeps TranscriptStore hot, and flushes live_agy2 queue with 0 subscribers", async () => {
    const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), "pocket-agy-grace-"));
    tempDirs.push(tmpDir);

    const convId = "conv-grace-1";
    const logsDir = path.join(tmpDir, "brain", convId, ".system_generated", "logs");
    const transcriptFile = path.join(logsDir, "transcript.jsonl");
    await fs.mkdir(logsDir, { recursive: true });
    await fs.writeFile(
      transcriptFile,
      JSON.stringify({
        step_index: 0,
        source: "USER_EXPLICIT",
        type: "USER_INPUT",
        status: "DONE",
        created_at: "2026-12-10T01:00:00Z",
        content: "<USER_REQUEST>Initial message</USER_REQUEST>",
      }) + "\n",
      "utf8",
    );

    let currentRunState = "RUN_STATE_RUNNING";
    const dispatchedLiveMessages: string[] = [];
    const baseConfig = loadConfig({
      POCKET_AGY_LOG_LEVEL: "silent",
      ANTIGRAVITY_EXECUTABLE_DATA_DIR: path.join(tmpDir, "data"),
      ANTIGRAVITY_LS_ADDRESS: "127.0.0.1:59991",
      ANTIGRAVITY_CSRF_TOKEN: "csrf-grace",
    });
    const config = {
      ...baseConfig,
      hostMode: "sidecar" as const,
      antigravityBrainDir: path.join(tmpDir, "brain"),
      projectsDir: path.join(tmpDir, "projects"),
    };

    const liveEngine = new LiveAgy2Engine(config, {
      fetchImpl: async () =>
        new Response(
          JSON.stringify({
            id: convId,
            annotations: { title: "Grace Test" },
            state: {
              runState: currentRunState,
              updateTime: new Date().toISOString(),
            },
          }),
          { status: 200 },
        ),
      execFileImpl: async (_file, args) => {
        dispatchedLiveMessages.push(args[args.length - 1] ?? "");
        return { stdout: "ok", stderr: "" };
      },
      agentApiOptions: { platform: "linux" },
    });

    const { app, pairing, streamHub } = await createServer(config, {
      liveEngine,
      pollIntervalMs: 30,
    });

    try {
      await app.ready();
      const healthRes = await app.inject({ method: "GET", url: "/health" });
      expect(healthRes.statusCode).toBe(200);
      expect(typeof healthRes.json().serverTime).toBe("string");
      expect(typeof healthRes.json().serverEpochMs).toBe("number");

      const challenge = pairing.getOrCreateChallenge();
      const pairRes = await app.inject({
        method: "POST",
        url: "/api/v1/pair/exchange",
        payload: { pin: challenge.pin, deviceName: "Phone", platform: "android" },
      });
      const { accessToken } = pairRes.json() as { accessToken: string };
      const auth = { authorization: `Bearer ${accessToken}` };

      // 1. Connect WS #1, subscribe, and record seq
      const frames1: Array<Record<string, unknown>> = [];
      const ws1 = await app.injectWS(
        "/ws",
        { headers: auth },
        {
          onInit: (s) => {
            s.on("message", (d) =>
              frames1.push(JSON.parse(d.toString()) as Record<string, unknown>),
            );
          },
        },
      );
      await waitFor(() => frames1.some((f) => f.type === "hello"));
      ws1.send(JSON.stringify({ type: "subscribe", conversationId: convId, lastStepIndex: -1 }));
      await waitFor(() => frames1.some((f) => f.type === "subscribe.ack"));
      const ack1 = frames1.find((f) => f.type === "subscribe.ack") as { latestSeq: number };
      const seqBeforeDisconnect = ack1.latestSeq;

      // Queue a follow-up while RUNNING
      const queueRes = await app.inject({
        method: "POST",
        url: `/api/v1/conversations/${convId}/messages`,
        headers: auth,
        payload: { content: "Queued while phone sleeps", deliveryMode: "queue" },
      });
      expect(queueRes.statusCode).toBe(202);
      await waitFor(() => frames1.some((f) => f.type === "conversation.queue_updated"));

      // 2. Disconnect WS #1 completely (0 subscribers!)
      ws1.close();
      await new Promise((r) => setTimeout(r, 40));

      // Append step 1 while 0 clients are connected AND transition conversation to IDLE
      await fs.appendFile(
        transcriptFile,
        JSON.stringify({
          step_index: 1,
          source: "MODEL",
          type: "PLANNER_RESPONSE",
          status: "DONE",
          created_at: "2026-12-10T01:00:05Z",
          content: "Arrived during disconnect",
        }) + "\n",
        "utf8",
      );
      currentRunState = "RUN_STATE_IDLE";

      // Queued live_agy2 message MUST auto-dispatch even with 0 subscribers!
      await waitFor(() => dispatchedLiveMessages.some((m) => m.includes("Queued while phone sleeps")));

      // TranscriptStore retained incremental entry across live onStep (not wiped!)
      const snapAfter = await streamHub
        .getTranscriptStore()
        .readSnapshot(config.antigravityBrainDir, convId);
      expect(snapAfter.steps.map((s) => s.stepIndex)).toEqual([0, 1]);

      // 3. Reconnect WS #2 with seqBeforeDisconnect -> hits warm ringBuffer (resyncRequired: false!)
      const frames2: Array<Record<string, unknown>> = [];
      const ws2 = await app.injectWS(
        "/ws",
        { headers: auth },
        {
          onInit: (s) => {
            s.on("message", (d) =>
              frames2.push(JSON.parse(d.toString()) as Record<string, unknown>),
            );
          },
        },
      );
      await waitFor(() => frames2.some((f) => f.type === "hello"));
      ws2.send(
        JSON.stringify({
          type: "subscribe",
          conversationId: convId,
          lastSeq: seqBeforeDisconnect,
          lastStepIndex: 0,
        }),
      );
      await waitFor(() => frames2.some((f) => f.type === "subscribe.ack"));
      const ack2 = frames2.find((f) => f.type === "subscribe.ack") as {
        resyncRequired: boolean;
        replayedCount: number;
      };
      expect(ack2.resyncRequired).toBe(false);
      expect(ack2.replayedCount).toBeGreaterThan(0);
      expect(
        frames2.some(
          (f) =>
            f.type === "transcript.step" &&
            (f.step as { stepIndex?: number }).stepIndex === 1,
        ),
      ).toBe(true);

      // 4. Subscribing to a fresh conversation with stale lastSeq > 0 emits resyncRequired: true
      const frames3: Array<Record<string, unknown>> = [];
      const ws3 = await app.injectWS(
        "/ws",
        { headers: auth },
        {
          onInit: (s) => {
            s.on("message", (d) =>
              frames3.push(JSON.parse(d.toString()) as Record<string, unknown>),
            );
          },
        },
      );
      await waitFor(() => frames3.some((f) => f.type === "hello"));
      ws3.send(
        JSON.stringify({
          type: "subscribe",
          conversationId: "conv-after-restart",
          lastSeq: 99,
          lastStepIndex: 3,
        }),
      );
      await waitFor(() => frames3.some((f) => f.type === "subscribe.ack"));
      expect(frames3.find((f) => f.type === "subscribe.ack")?.resyncRequired).toBe(true);

      ws2.close();
      ws3.close();
    } finally {
      await app.close();
    }
  });

  it("persists MessageQueueService across restart, parses git --numstat in getProjectDiffSummary, and detects same-size transcript rewrites", async () => {
    const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), "pocket-agy-persist-q-"));
    tempDirs.push(tmpDir);

    const queueFile = path.join(tmpDir, "message-queue.json");
    let nowMs = 1_700_000_000_000;

    // 1. Enqueue queued + delayed messages and flush to disk
    const q1 = new MessageQueueService({
      storageFilePath: queueFile,
      now: () => nowMs,
    });
    q1.enqueue({
      conversationId: "c-q1",
      content: "Queued across restart",
      deliveryMode: "queue",
    });
    q1.enqueue({
      conversationId: "c-q1",
      content: "Delayed overdue across restart",
      deliveryMode: "delayed",
      delaySeconds: 10,
    });
    await q1.flush();
    q1.close();

    // Advance time past delayed sendAt and reload in a fresh MessageQueueService
    nowMs += 30_000;
    const dispatched: string[] = [];
    const q2 = new MessageQueueService({
      storageFilePath: queueFile,
      now: () => nowMs,
    });
    q2.setDispatcher(async (payload) => {
      dispatched.push(payload.content);
    });
    await q2.load();
    await waitFor(() => dispatched.includes("Delayed overdue across restart"));
    expect(q2.list("c-q1").map((i) => i.content)).toEqual(["Queued across restart"]);
    q2.close();

    // 2. getProjectDiffSummary parses `--numstat` without full unified diff
    const summary = await getProjectDiffSummary("p1", tmpDir, async (args) => {
      if (args[0] === "rev-parse") return "main\n";
      if (args[0] === "status") return " M src/a.ts\n A src/b.ts\n";
      if (args[0] === "diff" && args[1] === "--numstat") {
        return "12\t3\tsrc/a.ts\n45\t0\tsrc/b.ts\n";
      }
      return "";
    });
    expect(summary).toMatchObject({
      branch: "main",
      totalFiles: 2,
      additions: 57,
      deletions: 3,
    });

    // 3. TranscriptStore detects same-size rewrite via mtimeMs change
    const store = new TranscriptStore();
    const logsDir = path.join(tmpDir, "brain", "conv-rw", ".system_generated", "logs");
    const filePath = path.join(logsDir, "transcript.jsonl");
    await fs.mkdir(logsDir, { recursive: true });
    await fs.writeFile(
      filePath,
      JSON.stringify({
        step_index: 0,
        source: "MODEL",
        type: "PLANNER_RESPONSE",
        status: "DONE",
        created_at: "2026-12-10T01:00:00Z",
        content: "AAAA",
      }) + "\n",
      "utf8",
    );
    const snap1 = await store.readSnapshot(path.join(tmpDir, "brain"), "conv-rw");
    expect(snap1.steps[0]?.content).toBe("AAAA");

    // Overwrite with identical byte length and bumped mtime
    const sameSizeLine =
      JSON.stringify({
        step_index: 0,
        source: "MODEL",
        type: "PLANNER_RESPONSE",
        status: "DONE",
        created_at: "2026-12-10T01:00:00Z",
        content: "BBBB",
      }) + "\n";
    await fs.writeFile(filePath, sameSizeLine, "utf8");
    const bumped = new Date(Date.now() + 5_000);
    await fs.utimes(filePath, bumped, bumped);

    const snap2 = await store.readSnapshot(path.join(tmpDir, "brain"), "conv-rw");
    expect(snap2.steps[0]?.content).toBe("BBBB");
  });
});
