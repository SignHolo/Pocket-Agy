import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { PassThrough } from "node:stream";
import { afterEach, describe, expect, it } from "vitest";
import { loadConfig } from "../src/config.js";
import type { AcpTransport } from "../src/engines/acp/acpClient.js";
import { AcpEngine } from "../src/engines/acp/index.js";
import {
  extractUserQuotesFromMetadata,
  parseTranscriptLine,
} from "../src/engines/liveAgy2/transcriptReader.js";
import { createServer } from "../src/server.js";

class MockAcpTransport implements AcpTransport {
  public readonly stdin = new PassThrough();
  public readonly stdout = new PassThrough();
  public readonly received: Record<string, unknown>[] = [];
  private buffer = "";

  public constructor(
    private readonly onClientMessage: (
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
          this.received.push(parsed);
          this.onClientMessage(parsed, (payload) => this.pushFromServer(payload));
        }
        idx = this.buffer.indexOf("\n");
      }
    });
  }

  public pushFromServer(payload: Record<string, unknown>): void {
    this.stdout.write(`${JSON.stringify(payload)}\n`);
  }

  public close(): void {
    this.stdin.end();
    this.stdout.end();
  }

  public onExit(): void {}
}

async function waitFor(predicate: () => boolean, timeoutMs = 2_500): Promise<void> {
  const start = Date.now();
  while (!predicate()) {
    if (Date.now() - start > timeoutMs) {
      throw new Error("Timed out waiting for condition.");
    }
    await new Promise((r) => setTimeout(r, 15));
  }
}

describe("Mega Features: bg-transparent ACP, queue/delay, permissions, rollback, media, quotes", () => {
  const tempDirs: string[] = [];

  afterEach(async () => {
    await Promise.all(
      tempDirs.splice(0).map((dir) => fs.rm(dir, { recursive: true, force: true })),
    );
  });

  it("extracts multiple @[Quote] blocks and .user_uploaded media from Live Agy 2.0 transcript lines", () => {
    const rawContent = [
      "<USER_REQUEST>",
      "@[Quote] Akagi",
      "@[Quote] 2nd hotswap + prop",
      "</USER_REQUEST>",
      "<ADDITIONAL_METADATA>",
      "The current local time is: 2026-12-13T19:12:27+07:00.",
      "",
      "The user has mentioned some items in the form @[ITEM]:",
      "",
      "@[Quote] is a [Text Block]:",
      "Character name & pack ID for the new Live2D model",
      "@[Quote] is a [Text Block]:",
      "Scope: Main champagne-taupe outfit plus crimson fan prop",
      "The user has uploaded 1 image(s):",
      "- C:/Users/Asus/.gemini/antigravity/brain/conv-1/.user_uploaded/media_123.png",
      "</ADDITIONAL_METADATA>",
    ].join("\n");

    const quotes = extractUserQuotesFromMetadata(rawContent);
    expect(quotes).toHaveLength(2);
    expect(quotes[0]?.fullText).toContain("Character name & pack ID");
    expect(quotes[1]?.fullText).toContain("Scope: Main champagne-taupe");

    const line = JSON.stringify({
      step_index: 5,
      source: "USER_EXPLICIT",
      type: "USER_INPUT",
      status: "DONE",
      created_at: "2026-12-13T12:12:27Z",
      content: rawContent,
      media: [
        {
          mime_type: "image/png",
          uri: "C:/Users/Asus/.gemini/antigravity/brain/conv-1/.user_uploaded/media_123.png",
        },
      ],
    });
    const parsed = parseTranscriptLine(line);
    expect(parsed?.quotes).toHaveLength(2);
    expect(parsed?.attachments).toHaveLength(1);
    expect(parsed?.attachments?.[0]).toMatchObject({
      fileName: "media_123.png",
      mimeType: "image/png",
      mediaId: "media_123.png",
    });

    const assistantLine = JSON.stringify({
      step_index: 6,
      source: "MODEL",
      type: "PLANNER_RESPONSE",
      status: "DONE",
      created_at: "2026-12-13T12:13:00Z",
      input_tokens: 10_000,
      cache_read_tokens: 200_000,
      content: "Done.",
    });
    const parsedAssistant = parseTranscriptLine(assistantLine);
    expect(parsedAssistant?.contextUsage?.usedTokens).toBe(210_000);
    expect(parsedAssistant?.contextUsage?.maxTokens).toBe(1_048_576);
  });

  it("handles background schedule settle, auto-flush queue, delayed send, Turbo + Allow Always, usage meter, and session/fork rollback", async () => {
    const root = await fs.mkdtemp(path.join(os.tmpdir(), "pocket-agy-mega-"));
    tempDirs.push(root);
    const projectsDir = path.join(root, "projects");
    const repoDir = path.join(root, "repo");
    await fs.mkdir(projectsDir, { recursive: true });
    await fs.mkdir(repoDir, { recursive: true });
    await fs.writeFile(
      path.join(projectsDir, "proj-1.json"),
      JSON.stringify({
        id: "proj-1",
        name: "Akagi",
        projectResources: {
          resources: [{ folderUri: `file:///${repoDir.replace(/\\/g, "/")}` }],
        },
      }),
      "utf8",
    );

    // Create a >512 KB PNG inside the workspace to verify raw image streaming
    const pngHeader = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
    const bigPng = Buffer.concat([pngHeader, Buffer.alloc(600 * 1024, 0x42)]);
    await fs.writeFile(path.join(repoDir, "big_portrait.png"), bigPng);

    let forkCounter = 0;
    const clientResponses: Record<string, unknown>[] = [];
    const promptCalls: Array<{ id: number; sessionId: string; text: string }> = [];
    const configOptionCalls: Array<{ configId: string; value: string }> = [];
    let transportRef: MockAcpTransport | null = null;

    const acpEngine = new AcpEngine({
      projectsDir,
      storageFilePath: path.join(root, "acp-sessions.json"),
      mediaDir: path.join(root, "acp-media"),
      backgroundSettleMs: 60,
      transportFactory: () => {
        transportRef = new MockAcpTransport((msg, send) => {
          const id = msg.id as number | undefined;
          const method = msg.method as string | undefined;
          const params = (msg.params ?? {}) as Record<string, unknown>;

          if (!method && id !== undefined) {
            clientResponses.push(msg);
            return;
          }
          if (method === "initialize") {
            send({
              jsonrpc: "2.0",
              id,
              result: {
                protocolVersion: 1,
                agentCapabilities: { sessionCapabilities: { fork: {} } },
              },
            });
            return;
          }
          if (method === "session/new") {
            send({ jsonrpc: "2.0", id, result: { sessionId: "acp-root-1" } });
            return;
          }
          if (method === "session/fork") {
            forkCounter += 1;
            send({ jsonrpc: "2.0", id, result: { sessionId: `acp-fork-${forkCounter}` } });
            return;
          }
          if (method === "session/close") {
            send({ jsonrpc: "2.0", id, result: {} });
            return;
          }
          if (method === "session/set_config_option") {
            configOptionCalls.push({
              configId: String(params.configId),
              value: String(params.value),
            });
            send({ jsonrpc: "2.0", id, result: {} });
            return;
          }
          if (method === "session/prompt") {
            const blocks = (params.prompt as Array<{ text?: string }>) ?? [];
            const text = blocks[0]?.text ?? "";
            const sid = String(params.sessionId);
            promptCalls.push({ id: id!, sessionId: sid, text });

            if (text.includes("arm heartbeat")) {
              // Simulate Run schedule remaining in_progress while assistant finishes replying
              send({
                jsonrpc: "2.0",
                method: "session/update",
                params: {
                  sessionId: sid,
                  update: {
                    sessionUpdate: "tool_call",
                    toolCallId: "sched-1",
                    title: "Run schedule",
                    status: "in_progress",
                    rawInput: { DurationSeconds: 14280, Prompt: "Heartbeat pulse" },
                  },
                },
              });
              send({
                jsonrpc: "2.0",
                method: "session/update",
                params: {
                  sessionId: sid,
                  update: {
                    sessionUpdate: "usage_update",
                    used: 32000,
                    size: 1048576,
                  },
                },
              });
              send({
                jsonrpc: "2.0",
                method: "session/update",
                params: {
                  sessionId: sid,
                  update: {
                    sessionUpdate: "agent_message_chunk",
                    content: { type: "text", text: "Heartbeat armed!" },
                  },
                },
              });
              // Intentionally keep RPC open to simulate agy acp holding prompt for schedule
              return;
            }

            if (text.includes("queued follow-up")) {
              send({
                jsonrpc: "2.0",
                method: "session/update",
                params: {
                  sessionId: sid,
                  update: {
                    sessionUpdate: "agent_message_chunk",
                    content: { type: "text", text: "Handled follow-up!" },
                  },
                },
              });
              send({ jsonrpc: "2.0", id, result: { stopReason: "end_turn" } });
              return;
            }

            send({ jsonrpc: "2.0", id, result: { stopReason: "end_turn" } });
          }
        });
        return transportRef;
      },
    });

    const config = loadConfig({ POCKET_AGY_LOG_LEVEL: "silent", POCKET_AGY_DATA_DIR: root });
    const { app, pairing } = await createServer(
      { ...config, projectsDir },
      { acpEngine },
    );

    try {
      const challenge = pairing.getOrCreateChallenge();
      const pairRes = await app.inject({
        method: "POST",
        url: "/api/v1/pair/exchange",
        payload: { pin: challenge.pin, deviceName: "Phone", platform: "android" },
      });
      const { accessToken } = pairRes.json() as { accessToken: string };
      const auth = { authorization: `Bearer ${accessToken}` };

      // 1. Workspace raw image streaming (>512 KB PNG!)
      const rawImgRes = await app.inject({
        method: "GET",
        url: "/api/v1/projects/proj-1/files/raw?path=big_portrait.png",
        headers: auth,
      });
      expect(rawImgRes.statusCode).toBe(200);
      expect(rawImgRes.headers["content-type"]).toBe("image/png");
      expect(rawImgRes.rawPayload.byteLength).toBe(bigPng.byteLength);

      // 2. Create ACP session with initial prompt that arms a background schedule
      const createRes = await app.inject({
        method: "POST",
        url: "/api/v1/conversations",
        headers: auth,
        payload: {
          engine: "acp",
          projectId: "proj-1",
          prompt: "arm heartbeat",
        },
      });
      expect(createRes.statusCode).toBe(201);
      const convId = createRes.json().id as string;

      // Queue a follow-up while foreground_busy (immediately after creation)
      const queueRes = await app.inject({
        method: "POST",
        url: `/api/v1/conversations/${convId}/messages`,
        headers: auth,
        payload: {
          content: "queued follow-up",
          deliveryMode: "queue",
        },
      });
      expect(queueRes.statusCode).toBe(202);
      expect(queueRes.json().queuedItem?.deliveryMode).toBe("queue");

      // Wait for turn 1 to settle into background_only and auto-flush the queued follow-up!
      await waitFor(() => promptCalls.some((p) => p.text.includes("queued follow-up")));
      await waitFor(() => acpEngine.getConversation(convId)?.runState === "RUN_STATE_IDLE");

      // Check context usage meter was captured
      expect(acpEngine.getConversation(convId)?.contextUsage?.usedTokens).toBe(32000);

      // Check Conversation Overview shows the schedule background task
      const overviewRes = await app.inject({
        method: "GET",
        url: `/api/v1/conversations/${convId}/artifacts`,
        headers: auth,
      });
      expect(overviewRes.statusCode).toBe(200);
      expect(overviewRes.json().backgroundTasks).toEqual(
        expect.arrayContaining([
          expect.objectContaining({
            kind: "schedule",
            title: "Scheduled Timer",
            durationSeconds: 14280,
          }),
        ]),
      );

      // 3. Test Allow Always persistence + Turbo mode auto-approval
      transportRef!.pushFromServer({
        jsonrpc: "2.0",
        id: 701,
        method: "session/request_permission",
        params: {
          sessionId: "acp-root-1",
          toolCall: { kind: "execute", title: "git status" },
          options: [
            { optionId: "allow_once", kind: "allow_once" },
            { optionId: "allow_always", kind: "allow_always" },
          ],
        },
      });
      await waitFor(() => acpEngine.getRecoveryState(convId).pendingPermissions.length === 1);
      const reqId = acpEngine.getRecoveryState(convId).pendingPermissions[0]!.requestId;
      const allowRes = await app.inject({
        method: "POST",
        url: `/api/v1/conversations/${convId}/permissions/${reqId}`,
        headers: auth,
        payload: { decision: "allow_always" },
      });
      expect(allowRes.statusCode).toBe(200);

      // Second execute permission request should auto-approve immediately with zero prompt!
      transportRef!.pushFromServer({
        jsonrpc: "2.0",
        id: 702,
        method: "session/request_permission",
        params: {
          sessionId: "acp-root-1",
          toolCall: { kind: "execute", title: "git commit -m test" },
          options: [{ optionId: "allow_once", kind: "allow_once" }],
        },
      });
      await waitFor(() => clientResponses.some((r) => r.id === 702));
      expect(acpEngine.getRecoveryState(convId).pendingPermissions).toHaveLength(0);

      // Switch permission mode to turbo
      const modeRes = await app.inject({
        method: "PATCH",
        url: `/api/v1/conversations/${convId}/permissions/mode`,
        headers: auth,
        payload: { permissionMode: "turbo" },
      });
      expect(modeRes.statusCode).toBe(200);
      expect(modeRes.json().permissionMode).toBe("turbo");
      expect(configOptionCalls).toContainEqual({ configId: "mode", value: "auto" });

      // 4. Delayed message scheduling + edit + cancel
      const delayRes = await app.inject({
        method: "POST",
        url: `/api/v1/conversations/${convId}/messages`,
        headers: auth,
        payload: {
          content: "remind me later",
          deliveryMode: "delayed",
          delaySeconds: 120,
        },
      });
      expect(delayRes.statusCode).toBe(202);
      const delayedId = delayRes.json().queuedItem?.id as string;
      expect(delayedId).toBeTruthy();

      const patchQueueRes = await app.inject({
        method: "PATCH",
        url: `/api/v1/conversations/${convId}/queue/${delayedId}`,
        headers: auth,
        payload: { content: "remind me later (edited)" },
      });
      expect(patchQueueRes.statusCode).toBe(200);
      expect(patchQueueRes.json().content).toBe("remind me later (edited)");

      const delQueueRes = await app.inject({
        method: "DELETE",
        url: `/api/v1/conversations/${convId}/queue/${delayedId}`,
        headers: auth,
      });
      expect(delQueueRes.statusCode).toBe(204);

      // 5. Session/fork rollback to "queued follow-up" user step!
      const transcriptBefore = acpEngine.getTranscript(convId);
      const followUpStep = transcriptBefore.find(
        (s) => s.role === "user" && s.content === "queued follow-up",
      );
      expect(followUpStep?.canRollback).toBe(true);

      const rbRes = await app.inject({
        method: "POST",
        url: `/api/v1/conversations/${convId}/rollback`,
        headers: auth,
        payload: { targetStepIndex: followUpStep!.stepIndex },
      });
      expect(rbRes.statusCode).toBe(200);
      expect(rbRes.json().restoredText).toBe("queued follow-up");
      expect(rbRes.json().steps.every((s: { stepIndex: number }) => s.stepIndex < followUpStep!.stepIndex)).toBe(true);
    } finally {
      await app.close();
    }
  });

  it("recovers existing user Interactive ACP sessions from agy acp session/list, hydrates CLI brain transcript & media, filters noise, and respects deletedIds", async () => {
    const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), "pocket-agy-acp-discover-"));
    tempDirs.push(tmpDir);

    const projectsDir = path.join(tmpDir, "projects");
    const cliBrainDir = path.join(tmpDir, "cli-brain");
    const storageFilePath = path.join(tmpDir, "acp-sessions.json");
    await fs.mkdir(projectsDir, { recursive: true });
    await fs.mkdir(cliBrainDir, { recursive: true });

    // Register two projects (Akagi and Agy Remote)
    await fs.writeFile(
      path.join(projectsDir, "proj-akagi.json"),
      JSON.stringify({
        id: "proj-akagi",
        name: "Akagi",
        projectResources: {
          resources: [{ folderUri: "file:///c:/Users/Test/GitHub/Akagi" }],
        },
      }),
      "utf8",
    );
    await fs.writeFile(
      path.join(projectsDir, "proj-remote.json"),
      JSON.stringify({
        id: "proj-remote",
        name: "Agy Remote",
        projectResources: {
          resources: [{ folderUri: "file:///c:/Users/Test/GitHub/Agy%20Remote" }],
        },
      }),
      "utf8",
    );

    const writeCliTranscript = async (
      sid: string,
      lines: Record<string, unknown>[],
      mediaFiles?: Record<string, Buffer>,
    ) => {
      const logsDir = path.join(cliBrainDir, sid, ".system_generated", "logs");
      await fs.mkdir(logsDir, { recursive: true });
      await fs.writeFile(
        path.join(logsDir, "transcript.jsonl"),
        `${lines.map((l) => JSON.stringify(l)).join("\n")}\n`,
        "utf8",
      );
      if (mediaFiles) {
        const mediaDir = path.join(cliBrainDir, sid, ".user_uploaded");
        await fs.mkdir(mediaDir, { recursive: true });
        for (const [name, buf] of Object.entries(mediaFiles)) {
          await fs.writeFile(path.join(mediaDir, name), buf);
        }
      }
    };

    const fakeJpg = Buffer.from([0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10]);
    await writeCliTranscript(
      "sess-akagi",
      [
        {
          step_index: 0,
          source: "USER_EXPLICIT",
          type: "USER_INPUT",
          status: "DONE",
          created_at: "2026-12-13T10:00:00Z",
          content: "<USER_REQUEST>Check this outfit photo</USER_REQUEST>",
          media: [
            {
              mime_type: "image/jpeg",
              uri: "C:/Users/Test/.gemini/antigravity-cli/brain/sess-akagi/.user_uploaded/photo.jpg",
            },
          ],
        },
        {
          step_index: 1,
          source: "MODEL",
          type: "PLANNER_RESPONSE",
          status: "DONE",
          created_at: "2026-12-13T10:00:05Z",
          model: "gemini-4-neon-med",
          content: "",
          tool_calls: [{ id: "tc-1", name: "read_file", status: "DONE", args: { Path: "AGENTS.md" } }],
        },
        {
          step_index: 2,
          source: "MODEL",
          type: "GENERIC",
          status: "DONE",
          created_at: "2026-12-13T10:00:06Z",
          content: "Created At: 2026-12-13T10:00:06Z\nCompleted At: 2026-12-13T10:00:06Z\nOK",
        },
        {
          step_index: 3,
          source: "MODEL",
          type: "PLANNER_RESPONSE",
          status: "DONE",
          created_at: "2026-12-13T10:00:10Z",
          model: "gemini-4-neon-med",
          content: "Looks great!",
          input_tokens: 2500,
          cache_read_tokens: 77500,
        },
      ],
      { "photo.jpg": fakeJpg },
    );

    await writeCliTranscript("sess-sidecar", [
      {
        step_index: 0,
        source: "USER_EXPLICIT",
        type: "USER_INPUT",
        status: "DONE",
        created_at: "2026-12-13T07:00:00Z",
        content: "<USER_REQUEST>Quick hello</USER_REQUEST>",
      },
      {
        step_index: 1,
        source: "MODEL",
        type: "PLANNER_RESPONSE",
        status: "DONE",
        created_at: "2026-12-13T07:00:02Z",
        content: "Hi there!",
      },
    ]);

    await writeCliTranscript("sess-crow", [
      {
        step_index: 0,
        source: "USER_EXPLICIT",
        type: "USER_INPUT",
        status: "DONE",
        created_at: "2026-12-08T17:00:00Z",
        content: "<USER_REQUEST># Direct Crow Dispatch — Execution Crow (CROW-1)</USER_REQUEST>",
      },
    ]);

    await writeCliTranscript("sess-scratch", [
      {
        step_index: 0,
        source: "USER_EXPLICIT",
        type: "USER_INPUT",
        status: "DONE",
        created_at: "2026-12-13T08:00:00Z",
        content: "<USER_REQUEST>Write a poem</USER_REQUEST>",
      },
    ]);

    const resumedCwds: string[] = [];
    const makeTransportFactory = () => () =>
      new MockAcpTransport((msg, send) => {
        const id = msg.id;
        const method = msg.method as string | undefined;
        const params = (msg.params as Record<string, unknown>) ?? {};
        if (method === "initialize") {
          send({
            jsonrpc: "2.0",
            id,
            result: {
              protocolVersion: 1,
              agentCapabilities: {
                sessionCapabilities: { list: {}, resume: {}, fork: {} },
              },
            },
          });
          return;
        }
        if (method === "session/list") {
          send({
            jsonrpc: "2.0",
            id,
            result: {
              sessions: [
                {
                  sessionId: "sess-akagi",
                  cwd: "/c:/Users/Test/GitHub/Akagi",
                  title: "Outfit Check",
                  updatedAt: "2026-12-13T10:00:10Z",
                },
                {
                  sessionId: "sess-sidecar",
                  cwd: "/C:/Users/Test/.gemini/config/sidecars/pocket-agy",
                  title: "Casual Hello",
                  updatedAt: "2026-12-13T07:00:02Z",
                },
                {
                  sessionId: "sess-crow",
                  cwd: "/C:/Users/Test/GitHub/Agy%20Remote",
                  title: "Android Audit",
                  updatedAt: "2026-12-08T17:00:00Z",
                },
                {
                  sessionId: "sess-scratch",
                  cwd: "/C:/Users/Test/.gemini/antigravity/brain/abc/scratch/acp_midturn_test",
                  title: "Scratch Test",
                  updatedAt: "2026-12-13T08:00:00Z",
                },
                {
                  sessionId: "sess-empty",
                  cwd: "/c:/Users/Test/GitHub/Akagi",
                  title: "Empty Shell",
                  updatedAt: "2026-12-13T09:00:00Z",
                },
              ],
            },
          });
          return;
        }
        if (method === "session/resume") {
          resumedCwds.push(String(params.cwd ?? ""));
          send({ jsonrpc: "2.0", id, result: { sessionId: params.sessionId } });
          return;
        }
        if (method === "session/fork") {
          send({ jsonrpc: "2.0", id, result: { sessionId: "fork-ckpt-1" } });
          return;
        }
        if (method === "session/set_config_option" || method === "session/close") {
          send({ jsonrpc: "2.0", id, result: {} });
          return;
        }
        if (method === "session/prompt") {
          send({
            jsonrpc: "2.0",
            method: "session/update",
            params: {
              sessionId: params.sessionId,
              update: {
                sessionUpdate: "agent_message_chunk",
                content: { type: "text", text: "Resumed cleanly!" },
              },
            },
          });
          send({ jsonrpc: "2.0", id, result: { stopReason: "end_turn" } });
        }
      });

    const engine = new AcpEngine({
      projectsDir,
      cliBrainDir,
      storageFilePath,
      transportFactory: makeTransportFactory(),
    });
    try {
      await engine.load();
      const recovered = await engine.discoverCliSessions();
      expect(recovered).toBe(2);

      const list = await engine.listConversations();
      expect(list.conversations.map((c) => c.id)).toEqual(["sess-akagi", "sess-sidecar"]);

      const akagi = engine.getConversation("sess-akagi");
      expect(akagi?.projectId).toBe("proj-akagi");
      expect(akagi?.title).toBe("Outfit Check");
      expect(akagi?.contextUsage?.usedTokens).toBe(80_000);

      const sidecar = engine.getConversation("sess-sidecar");
      expect(sidecar?.projectId).toBeNull();

      // Folded transcript drops step 2 boilerplate tool result and keeps image attachment on step 0
      const steps = engine.getTranscript("sess-akagi");
      expect(steps.map((s) => s.stepIndex)).toEqual([0, 1, 3]);
      expect(steps[0]?.attachments?.[0]?.mediaId).toBe("photo.jpg");

      // CLI brain `.user_uploaded/` media fallback serves photo.jpg cleanly
      const media = await engine.openMedia("sess-akagi", "photo.jpg");
      expect(media.mimeType).toBe("image/jpeg");
      expect(media.sizeBytes).toBe(fakeJpg.length);
      media.createReadStream().destroy();

      // Continuing hydrated session resumes with normalized Windows cwd & strictly monotonic stepIndex
      await engine.sendMessage({
        conversationId: "sess-akagi",
        content: "Follow up after restart",
      });
      await waitFor(() =>
        engine.getTranscript("sess-akagi").some((s) => s.content === "Resumed cleanly!"),
      );
      expect(resumedCwds).toEqual(["c:/Users/Test/GitHub/Akagi"]);
      const updatedIndices = engine.getTranscript("sess-akagi").map((s) => s.stepIndex);
      expect(updatedIndices).toEqual([0, 1, 3, 4, 5]);

      // Delete sess-sidecar and verify restart + re-discovery never resurrects it
      await engine.deleteConversation("sess-sidecar");
      await engine.flush();
    } finally {
      engine.close();
    }

    const reloaded = new AcpEngine({
      projectsDir,
      cliBrainDir,
      storageFilePath,
      transportFactory: makeTransportFactory(),
    });
    try {
      await reloaded.load();
      const newlyDiscovered = await reloaded.discoverCliSessions();
      expect(newlyDiscovered).toBe(0);
      const afterReload = await reloaded.listConversations();
      expect(afterReload.conversations.map((c) => c.id)).toEqual(["sess-akagi"]);
    } finally {
      reloaded.close();
    }
  });
});
