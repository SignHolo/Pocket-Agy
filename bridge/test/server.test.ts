import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { afterEach, describe, expect, it, vi } from "vitest";
import { loadConfig, type BridgeConfig } from "../src/config.js";
import {
  LiveAgy2Engine,
  type ExecFileImpl,
} from "../src/engines/liveAgy2/index.js";
import { createServer } from "../src/server.js";
import {
  AgyCliService,
  type ExecFileImpl as AgyExecFileImpl,
} from "../src/services/agyCliService.js";
import { UploadStore } from "../src/services/uploadStore.js";

const TEST_CSRF_TOKEN = "csrf-secret-test-token-do-not-leak";

async function waitFor(
  predicate: () => boolean,
  timeoutMs = 3_000,
  stepMs = 20,
): Promise<void> {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (predicate()) {
      return;
    }
    await new Promise((resolve) => setTimeout(resolve, stepMs));
  }
  throw new Error(`Timed out after ${timeoutMs}ms waiting for condition`);
}

function buildMultipartPayload(
  fieldName: string,
  fileName: string,
  mimeType: string,
  content: Buffer,
): { body: Buffer; contentType: string } {
  const boundary = "----PocketAgyTestBoundary7d9f2a";
  const header = Buffer.from(
    `--${boundary}\r\n` +
      `Content-Disposition: form-data; name="${fieldName}"; filename="${fileName}"\r\n` +
      `Content-Type: ${mimeType}\r\n\r\n`,
    "utf8",
  );
  const footer = Buffer.from(`\r\n--${boundary}--\r\n`, "utf8");
  return {
    body: Buffer.concat([header, content, footer]),
    contentType: `multipart/form-data; boundary=${boundary}`,
  };
}

function createTestConfig(
  rootDir: string,
  overrides: Partial<BridgeConfig> = {},
): BridgeConfig {
  const base = loadConfig({
    POCKET_AGY_LOG_LEVEL: "silent",
    POCKET_AGY_ADVERTISE_HOST: "192.168.1.6",
    POCKET_AGY_PORT: "7842",
    ANTIGRAVITY_EXECUTABLE_DATA_DIR: path.join(rootDir, "data"),
  });
  return {
    ...base,
    projectsDir: path.join(rootDir, "projects"),
    antigravityBrainDir: path.join(rootDir, "brain"),
    ...overrides,
  };
}

async function pairTestDevice(
  app: Awaited<ReturnType<typeof createServer>>["app"],
  pairing: Awaited<ReturnType<typeof createServer>>["pairing"],
  deviceName = "Test Android",
): Promise<{ deviceId: string; accessToken: string }> {
  const challenge = pairing.getOrCreateChallenge();
  const res = await app.inject({
    method: "POST",
    url: "/api/v1/pair/exchange",
    payload: { pin: challenge.pin, deviceName, platform: "android" },
  });
  expect(res.statusCode).toBe(200);
  return res.json() as { deviceId: string; accessToken: string };
}

describe("Pocket Agy bridge HTTP & WebSocket server", () => {
  const tempDirs: string[] = [];

  afterEach(async () => {
    await Promise.all(
      tempDirs.splice(0).map((dir) => fs.rm(dir, { recursive: true, force: true })),
    );
  });

  it("exposes /health, /pair HTML, persistent /api/v1/pair/exchange, /api/v1/devices, /api/v1/status, and /api/v1/projects", async () => {
    const tempDir = await fs.mkdtemp(path.join(os.tmpdir(), "pocket-agy-srv-"));
    tempDirs.push(tempDir);

    const config = createTestConfig(tempDir);
    await fs.mkdir(config.projectsDir, { recursive: true });
    await fs.writeFile(
      path.join(config.projectsDir, "sample-project.json"),
      JSON.stringify({
        id: "proj-1",
        name: "Pocket Agy",
        projectResources: {
          resources: [
            { folderUri: "file:///c%3A/Users/Asus/Documents/GitHub/Agy%20Remote" },
          ],
        },
        isWorkspaceOnly: false,
      }),
      "utf8",
    );

    const agyExec: AgyExecFileImpl = async (_file, args) => {
      if (args[0] === "--version") {
        return { stdout: "1.5.25\n", stderr: "" };
      }
      return { stdout: "", stderr: "" };
    };
    const agyCli = new AgyCliService({ execFileImpl: agyExec });

    const server1 = await createServer(config, { agyCli });
    let accessToken = "";
    let deviceId = "";

    try {
      const healthRes = await server1.app.inject({ method: "GET", url: "/health" });
      expect(healthRes.statusCode).toBe(200);
      expect(healthRes.json()).toMatchObject({
        status: "ok",
        service: "@pocket-agy/bridge",
        protocolVersion: "1.0.0",
        hostMode: "standalone",
        engines: { liveAgy2Ready: false, acpReady: true },
      });

      const pairHtmlRes = await server1.app.inject({ method: "GET", url: "/pair" });
      expect(pairHtmlRes.statusCode).toBe(200);
      expect(pairHtmlRes.headers["content-type"]).toContain("text/html");
      expect(pairHtmlRes.body).toContain("data:image/png;base64,");

      const pinMatch = /<div class="pin">(\d{6})<\/div>/.exec(pairHtmlRes.body);
      expect(pinMatch?.[1]).toMatch(/^\d{6}$/);

      const badPairRes = await server1.app.inject({
        method: "POST",
        url: "/api/v1/pair/exchange",
        payload: { pin: "000000", deviceName: "Bad", platform: "android" },
      });
      if (pinMatch?.[1] !== "000000") {
        expect(badPairRes.statusCode).toBe(401);
      }

      const unauthRes = await server1.app.inject({
        method: "GET",
        url: "/api/v1/projects",
      });
      expect(unauthRes.statusCode).toBe(401);

      const pairRes = await server1.app.inject({
        method: "POST",
        url: "/api/v1/pair/exchange",
        payload: {
          pin: pinMatch![1],
          deviceName: "Pixel 9 Pro",
          platform: "android",
        },
      });
      expect(pairRes.statusCode).toBe(200);
      const paired = pairRes.json() as {
        deviceId: string;
        accessToken: string;
        hostName: string;
        protocolVersion: string;
      };
      deviceId = paired.deviceId;
      accessToken = paired.accessToken;
      expect(paired.protocolVersion).toBe("1.0.0");

      const statusRes = await server1.app.inject({
        method: "GET",
        url: "/api/v1/status",
        headers: { authorization: `Bearer ${accessToken}` },
      });
      expect(statusRes.statusCode).toBe(200);
      expect(statusRes.json()).toMatchObject({
        advertiseHost: "192.168.1.6",
        port: 7842,
        hostMode: "standalone",
        agyVersion: "1.5.25",
        engines: { liveAgy2Ready: false, acpReady: true },
      });

      const projectsRes = await server1.app.inject({
        method: "GET",
        url: "/api/v1/projects",
        headers: { authorization: `Bearer ${accessToken}` },
      });
      expect(projectsRes.statusCode).toBe(200);
      expect(projectsRes.json()).toEqual({
        projects: [
          {
            id: "proj-1",
            name: "Pocket Agy",
            folders: ["c:/Users/Asus/Documents/GitHub/Agy Remote"],
            isWorkspaceOnly: false,
            pinned: false,
            starred: false,
          },
        ],
      });

      const pinProjectRes = await server1.app.inject({
        method: "PATCH",
        url: "/api/v1/projects/proj-1",
        headers: { authorization: `Bearer ${accessToken}` },
        payload: { pinned: true, starred: true },
      });
      expect(pinProjectRes.statusCode).toBe(200);
      expect(pinProjectRes.json()).toEqual({
        id: "proj-1",
        name: "Pocket Agy",
        folders: ["c:/Users/Asus/Documents/GitHub/Agy Remote"],
        isWorkspaceOnly: false,
        pinned: true,
        starred: true,
      });

      const missingProjectRes = await server1.app.inject({
        method: "PATCH",
        url: "/api/v1/projects/does-not-exist",
        headers: { authorization: `Bearer ${accessToken}` },
        payload: { pinned: true },
      });
      expect(missingProjectRes.statusCode).toBe(404);
    } finally {
      await server1.app.close();
    }

    // Reload a fresh server against the same dataDir to verify device persistence & revocation
    const failingAgyCli = new AgyCliService({
      execFileImpl: async () => {
        throw new Error("agy missing");
      },
    });
    const server2 = await createServer(config, { agyCli: failingAgyCli });
    await server2.pairing.load();

    try {
      const statusFallback = await server2.app.inject({
        method: "GET",
        url: "/api/v1/status",
        headers: { authorization: `Bearer ${accessToken}` },
      });
      expect(statusFallback.statusCode).toBe(200);
      expect(statusFallback.json().agyVersion).toBeNull();

      const reloadedProjectsRes = await server2.app.inject({
        method: "GET",
        url: "/api/v1/projects",
        headers: { authorization: `Bearer ${accessToken}` },
      });
      expect(reloadedProjectsRes.statusCode).toBe(200);
      expect(reloadedProjectsRes.json()).toEqual({
        projects: [
          {
            id: "proj-1",
            name: "Pocket Agy",
            folders: ["c:/Users/Asus/Documents/GitHub/Agy Remote"],
            isWorkspaceOnly: false,
            pinned: true,
            starred: true,
          },
        ],
      });

      const devicesRes = await server2.app.inject({
        method: "GET",
        url: "/api/v1/devices",
        headers: { authorization: `Bearer ${accessToken}` },
      });
      expect(devicesRes.statusCode).toBe(200);
      const devicesBody = devicesRes.json() as {
        devices: Array<{ deviceId: string; deviceName: string }>;
      };
      expect(devicesBody.devices).toHaveLength(1);
      expect(devicesBody.devices[0]?.deviceId).toBe(deviceId);
      expect(devicesBody.devices[0]?.deviceName).toBe("Pixel 9 Pro");

      const revokeRes = await server2.app.inject({
        method: "DELETE",
        url: `/api/v1/devices/${deviceId}`,
        headers: { authorization: `Bearer ${accessToken}` },
      });
      expect(revokeRes.statusCode).toBe(204);

      const postRevokeRes = await server2.app.inject({
        method: "GET",
        url: "/api/v1/devices",
        headers: { authorization: `Bearer ${accessToken}` },
      });
      expect(postRevokeRes.statusCode).toBe(401);

      const secondPair = await pairTestDevice(
        server2.app,
        server2.pairing,
        "Second Device",
      );
      const missingRevoke = await server2.app.inject({
        method: "DELETE",
        url: "/api/v1/devices/non-existent-device",
        headers: { authorization: `Bearer ${secondPair.accessToken}` },
      });
      expect(missingRevoke.statusCode).toBe(404);
    } finally {
      await server2.app.close();
    }
  });

  it("returns 503 LIVE_AGY2_NOT_READY in standalone mode and 409 UNSUPPORTED_BY_ENGINE on /cancel", async () => {
    const tempDir = await fs.mkdtemp(path.join(os.tmpdir(), "pocket-agy-503-"));
    tempDirs.push(tempDir);

    const config = createTestConfig(tempDir);
    const { app, pairing } = await createServer(config);

    try {
      const { accessToken } = await pairTestDevice(app, pairing);
      const auth = { authorization: `Bearer ${accessToken}` };

      const checks = [
        app.inject({ method: "GET", url: "/api/v1/conversations", headers: auth }),
        app.inject({
          method: "POST",
          url: "/api/v1/conversations",
          headers: auth,
          payload: { title: "New" },
        }),
        app.inject({
          method: "GET",
          url: "/api/v1/conversations/conv-1",
          headers: auth,
        }),
        app.inject({
          method: "PATCH",
          url: "/api/v1/conversations/conv-1",
          headers: auth,
          payload: { pinned: true },
        }),
        app.inject({
          method: "DELETE",
          url: "/api/v1/conversations/conv-1",
          headers: auth,
        }),
        app.inject({
          method: "POST",
          url: "/api/v1/conversations/conv-1/messages",
          headers: auth,
          payload: { content: "Hello" },
        }),
      ];

      for (const res of await Promise.all(checks)) {
        expect(res.statusCode).toBe(503);
        expect(res.json()).toMatchObject({ error: "LIVE_AGY2_NOT_READY" });
      }

      const acpListRes = await app.inject({
        method: "GET",
        url: "/api/v1/conversations?engine=acp",
        headers: auth,
      });
      expect(acpListRes.statusCode).toBe(200);
      expect(acpListRes.json()).toEqual({
        conversations: [],
        nextPageToken: null,
        isCompleteSnapshot: false,
      });

      const cancelRes = await app.inject({
        method: "POST",
        url: "/api/v1/conversations/conv-1/cancel",
        headers: auth,
      });
      expect(cancelRes.statusCode).toBe(409);
      expect(cancelRes.json()).toMatchObject({ error: "UNSUPPORTED_BY_ENGINE" });
    } finally {
      await app.close();
    }
  });

  it("wires sidecar conversation CRUD, multipart /uploads, and /messages with attachmentIds without leaking CSRF secrets", async () => {
    const tempDir = await fs.mkdtemp(path.join(os.tmpdir(), "pocket-agy-live-"));
    tempDirs.push(tempDir);

    const config = createTestConfig(tempDir, {
      hostMode: "sidecar",
      antigravityLsAddress: "127.0.0.1:59999",
      antigravityCsrfToken: TEST_CSRF_TOKEN,
    });

    const recordedFetchCalls: Array<{
      url: string;
      body: Record<string, unknown>;
    }> = [];
    const fetchMock: typeof fetch = async (input, init) => {
      const url = typeof input === "string" ? input : input.toString();
      const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
      recordedFetchCalls.push({ url, body });

      if (url.endsWith("/ListConversations")) {
        return new Response(
          JSON.stringify({
            conversations: [
              {
                id: "conv-live-1",
                metadata: { projectId: "proj-1", createTime: "2026-12-08T10:00:00Z" },
                annotations: { title: "Mobile Bridge" },
                state: {
                  runState: "RUN_STATE_RUNNING",
                  updateTime: "2026-12-08T10:05:00Z",
                },
              },
            ],
            nextPageToken: "next-tok",
          }),
          { status: 200 },
        );
      }

      if (url.endsWith("/CreateConversation")) {
        return new Response(
          JSON.stringify({
            conversation: {
              id: "conv-created-1",
              metadata: { projectId: "proj-1", createTime: "2026-12-08T11:00:00Z" },
              annotations: { title: "Uploaded Spec" },
              state: {
                runState: "RUN_STATE_RUNNING",
                updateTime: "2026-12-08T11:00:01Z",
              },
            },
          }),
          { status: 200 },
        );
      }

      if (url.endsWith("/GetConversation")) {
        if (body.conversationId === "missing-conv") {
          return new Response(
            JSON.stringify({
              code: "not_found",
              message: `Missing conversation (token=${TEST_CSRF_TOKEN})`,
            }),
            { status: 404 },
          );
        }
        return new Response(
          JSON.stringify({
            id: String(body.conversationId),
            annotations: { title: "Mobile Bridge" },
            state: {
              runState: "RUN_STATE_IDLE",
              updateTime: "2026-12-08T11:10:00Z",
            },
          }),
          { status: 200 },
        );
      }

      if (url.endsWith("/UpdateConversation")) {
        return new Response(
          JSON.stringify({
            id: String(body.conversationId),
            annotations: {
              title: "Renamed Title",
              pinned: true,
              starred: false,
              archived: false,
            },
            state: {
              runState: "RUN_STATE_IDLE",
              updateTime: "2026-12-08T11:12:00Z",
            },
          }),
          { status: 200 },
        );
      }

      return new Response("{}", { status: 200 });
    };

    const execCalls: Array<{ args: readonly string[] }> = [];
    const execMock: ExecFileImpl = async (_file, args) => {
      execCalls.push({ args });
      return { stdout: "dispatched", stderr: "" };
    };

    const liveEngine = new LiveAgy2Engine(config, {
      fetchImpl: fetchMock,
      execFileImpl: execMock,
      agentApiOptions: { platform: "linux" },
    });

    const { app, pairing } = await createServer(config, { liveEngine });

    try {
      const { accessToken } = await pairTestDevice(app, pairing);
      const auth = { authorization: `Bearer ${accessToken}` };

      const listRes = await app.inject({
        method: "GET",
        url: "/api/v1/conversations?projectId=proj-1&includeArchived=false&pageSize=15&pageToken=p0",
        headers: auth,
      });
      expect(listRes.statusCode).toBe(200);
      expect(listRes.json()).toMatchObject({
        nextPageToken: "next-tok",
        conversations: [{ id: "conv-live-1", title: "Mobile Bridge" }],
      });
      expect(recordedFetchCalls[0]?.body).toEqual({
        projectId: "proj-1",
        includeArchived: false,
        pageSize: 15,
        pageToken: "p0",
      });

      // Upload attachment via multipart
      const pngPayload = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a]);
      const multipart = buildMultipartPayload(
        "file",
        "screen.png",
        "image/png",
        pngPayload,
      );
      const uploadRes = await app.inject({
        method: "POST",
        url: "/api/v1/uploads",
        headers: {
          ...auth,
          "content-type": multipart.contentType,
        },
        payload: multipart.body,
      });
      expect(uploadRes.statusCode).toBe(201);
      const uploaded = uploadRes.json() as {
        uploadId: string;
        fileName: string;
        mimeType: string;
        sizeBytes: number;
      };
      expect(uploaded.fileName).toBe("screen.png");
      expect(uploaded.mimeType).toBe("image/png");
      expect(uploaded.sizeBytes).toBe(pngPayload.byteLength);

      // Create conversation referencing staged upload
      const createRes = await app.inject({
        method: "POST",
        url: "/api/v1/conversations",
        headers: auth,
        payload: {
          projectId: "proj-1",
          title: "Uploaded Spec",
          model: "chosen-model",
          prompt: "Inspect this screenshot",
          attachmentIds: [uploaded.uploadId],
        },
      });
      expect(createRes.statusCode).toBe(201);
      expect(createRes.json()).toMatchObject({
        id: "conv-created-1",
        title: "Uploaded Spec",
      });
      const createCall = recordedFetchCalls.find((c) =>
        c.url.endsWith("/CreateConversation"),
      );
      expect(JSON.stringify(createCall?.body.prompt)).toContain(uploaded.uploadId);

      // Get, Patch, Delete conversation
      const getRes = await app.inject({
        method: "GET",
        url: "/api/v1/conversations/conv-created-1",
        headers: auth,
      });
      expect(getRes.statusCode).toBe(200);

      const notFoundRes = await app.inject({
        method: "GET",
        url: "/api/v1/conversations/missing-conv",
        headers: auth,
      });
      expect(notFoundRes.statusCode).toBe(404);
      expect(notFoundRes.body).not.toContain(TEST_CSRF_TOKEN);

      const patchRes = await app.inject({
        method: "PATCH",
        url: "/api/v1/conversations/conv-created-1",
        headers: auth,
        payload: { title: "Renamed Title", pinned: true },
      });
      expect(patchRes.statusCode).toBe(200);
      expect(patchRes.json()).toMatchObject({
        title: "Renamed Title",
        pinned: true,
      });

      // Send message with attachmentIds -> 202
      const sendRes = await app.inject({
        method: "POST",
        url: "/api/v1/conversations/conv-created-1/messages",
        headers: auth,
        payload: {
          content: "Please check the attached image",
          model: "chosen-model",
          attachmentIds: [uploaded.uploadId],
        },
      });
      expect(sendRes.statusCode).toBe(202);
      expect(execCalls).toHaveLength(1);
      expect(execCalls[0]?.args).toContain("send-message");
      expect(execCalls[0]?.args).toContain("--as-user");
      expect(execCalls[0]?.args).toContain("--model=chosen-model");
      expect(execCalls[0]?.args[execCalls[0].args.length - 1]).toContain(
        uploaded.uploadId,
      );

      // Unknown attachmentId -> 400
      const badAttachRes = await app.inject({
        method: "POST",
        url: "/api/v1/conversations/conv-created-1/messages",
        headers: auth,
        payload: {
          content: "Hello",
          attachmentIds: ["does-not-exist"],
        },
      });
      expect(badAttachRes.statusCode).toBe(400);

      const deleteRes = await app.inject({
        method: "DELETE",
        url: "/api/v1/conversations/conv-created-1",
        headers: auth,
      });
      expect(deleteRes.statusCode).toBe(204);
    } finally {
      await app.close();
    }
  });

  it("serves transcript cursor replay, artifacts overview & content, traversal rejection, /models, and /quota", async () => {
    const tempDir = await fs.mkdtemp(path.join(os.tmpdir(), "pocket-agy-art-"));
    tempDirs.push(tempDir);

    const config = createTestConfig(tempDir);
    const convId = "conv-artifacts-1";
    const convDir = path.join(config.antigravityBrainDir, convId);
    const logsDir = path.join(convDir, ".system_generated", "logs");
    await fs.mkdir(logsDir, { recursive: true });
    await fs.mkdir(path.join(convDir, "images"), { recursive: true });
    await fs.mkdir(path.join(convDir, "scratch"), { recursive: true });

    await fs.writeFile(
      path.join(logsDir, "transcript.jsonl"),
      [
        JSON.stringify({
          step_index: 0,
          source: "USER_EXPLICIT",
          type: "USER_INPUT",
          status: "DONE",
          created_at: "2026-12-08T15:00:00Z",
          content: "<USER_REQUEST>\nBuild it\n</USER_REQUEST>",
        }),
        JSON.stringify({
          step_index: 1,
          source: "MODEL",
          type: "PLANNER_RESPONSE",
          status: "DONE",
          created_at: "2026-12-08T15:00:05Z",
          content: "Working on it",
          tool_calls: [
            {
              name: "write_file",
              args: { Path: "bridge/src/server.ts" },
            },
            {
              id: "sub-9",
              name: "invoke_subagent",
              args: { Role: "Verifier" },
              status: "done",
            },
          ],
        }),
      ].join("\n") + "\n",
      "utf8",
    );

    await fs.writeFile(path.join(convDir, "plan.md"), "# Phase 1\n", "utf8");
    const pngBytes = Buffer.from([0x89, 0x50, 0x4e, 0x47]);
    await fs.writeFile(path.join(convDir, "images", "shot.png"), pngBytes);
    await fs.writeFile(path.join(convDir, "scratch", "private.md"), "nope", "utf8");

    const agyCli = new AgyCliService({
      execFileImpl: async (_file, args) => {
        if (args[0] === "models") {
          return {
            stdout: "model-alpha\tModel Alpha\nmodel-beta\tModel Beta\n",
            stderr: "",
          };
        }
        if (args[0] === "usage") {
          return {
            stdout: JSON.stringify({
              command: {
                name: "usage",
                data: {
                  groups: [
                    {
                      name: "Core",
                      buckets: [
                        {
                          id: "b1",
                          name: "5h Limit",
                          window: "5h",
                          remaining_fraction: 0.85,
                          reset_time: "2026-12-08T21:00:00Z",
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

    const { app, pairing } = await createServer(config, { agyCli });

    try {
      const { accessToken } = await pairTestDevice(app, pairing);
      const auth = { authorization: `Bearer ${accessToken}` };

      const allTranscriptRes = await app.inject({
        method: "GET",
        url: `/api/v1/conversations/${convId}/transcript`,
        headers: auth,
      });
      expect(allTranscriptRes.statusCode).toBe(200);
      expect(allTranscriptRes.json().steps).toHaveLength(2);

      const cursorRes = await app.inject({
        method: "GET",
        url: `/api/v1/conversations/${convId}/transcript?afterStepIndex=0`,
        headers: auth,
      });
      expect(cursorRes.statusCode).toBe(200);
      expect(
        (cursorRes.json() as { steps: Array<{ stepIndex: number }> }).steps.map(
          (s) => s.stepIndex,
        ),
      ).toEqual([1]);

      const artifactsRes = await app.inject({
        method: "GET",
        url: `/api/v1/conversations/${convId}/artifacts`,
        headers: auth,
      });
      expect(artifactsRes.statusCode).toBe(200);
      expect(artifactsRes.json()).toMatchObject({
        conversationId: convId,
        modifiedFiles: ["bridge/src/server.ts"],
        subagents: [{ id: "sub-9", role: "Verifier", status: "done" }],
      });
      const artifactPaths = (
        artifactsRes.json() as { artifacts: Array<{ path: string }> }
      ).artifacts.map((a) => a.path);
      expect(artifactPaths).toEqual(["images/shot.png", "plan.md"]);

      const mdRes = await app.inject({
        method: "GET",
        url: `/api/v1/conversations/${convId}/artifacts/content?path=plan.md`,
        headers: auth,
      });
      expect(mdRes.statusCode).toBe(200);
      expect(mdRes.headers["content-type"]).toContain("text/markdown");
      expect(mdRes.body).toBe("# Phase 1\n");

      const pngRes = await app.inject({
        method: "GET",
        url: `/api/v1/conversations/${convId}/artifacts/content?path=images/shot.png`,
        headers: auth,
      });
      expect(pngRes.statusCode).toBe(200);
      expect(pngRes.headers["content-type"]).toContain("image/png");
      expect(Buffer.compare(pngRes.rawPayload, pngBytes)).toBe(0);

      for (const badPath of [
        "../secret.txt",
        "scratch/private.md",
        ".system_generated/logs/transcript.jsonl",
      ]) {
        const badRes = await app.inject({
          method: "GET",
          url: `/api/v1/conversations/${convId}/artifacts/content?path=${encodeURIComponent(badPath)}`,
          headers: auth,
        });
        expect(badRes.statusCode).toBe(400);
      }

      const missingArtRes = await app.inject({
        method: "GET",
        url: `/api/v1/conversations/${convId}/artifacts/content?path=does-not-exist.md`,
        headers: auth,
      });
      expect(missingArtRes.statusCode).toBe(404);

      const modelsRes = await app.inject({
        method: "GET",
        url: "/api/v1/models",
        headers: auth,
      });
      expect(modelsRes.statusCode).toBe(200);
      expect(modelsRes.json()).toEqual({
        models: [
          {
            id: "model-alpha",
            displayName: "Model Alpha",
            family: "Model Alpha",
            effort: null,
            provider: null,
            availableOnLiveAgy2: true,
            availableOnAcp: true,
          },
          {
            id: "model-beta",
            displayName: "Model Beta",
            family: "Model Beta",
            effort: null,
            provider: null,
            availableOnLiveAgy2: true,
            availableOnAcp: true,
          },
        ],
      });

      const refreshedModelsRes = await app.inject({
        method: "GET",
        url: "/api/v1/models?refresh=true",
        headers: auth,
      });
      expect(refreshedModelsRes.statusCode).toBe(200);
      expect(refreshedModelsRes.json().models).toHaveLength(2);

      const quotaRes = await app.inject({
        method: "GET",
        url: "/api/v1/quota",
        headers: auth,
      });
      expect(quotaRes.statusCode).toBe(200);
      expect(quotaRes.json()).toMatchObject({
        groups: [
          {
            name: "Core",
            buckets: [{ id: "b1", window: "5h", remainingFraction: 0.85 }],
          },
        ],
      });
    } finally {
      await app.close();
    }
  });

  it("streams cursor-resumable transcript steps and conversation.state over /ws", async () => {
    const tempDir = await fs.mkdtemp(path.join(os.tmpdir(), "pocket-agy-ws-"));
    tempDirs.push(tempDir);

    const config = createTestConfig(tempDir, {
      hostMode: "sidecar",
      antigravityLsAddress: "127.0.0.1:59998",
      antigravityCsrfToken: TEST_CSRF_TOKEN,
    });

    const convId = "conv-ws-1";
    const logsDir = path.join(
      config.antigravityBrainDir,
      convId,
      ".system_generated",
      "logs",
    );
    const transcriptFile = path.join(logsDir, "transcript.jsonl");
    await fs.mkdir(logsDir, { recursive: true });
    await fs.writeFile(
      transcriptFile,
      [
        JSON.stringify({
          step_index: 0,
          source: "USER_EXPLICIT",
          type: "USER_INPUT",
          status: "DONE",
          created_at: "2026-12-08T16:00:00Z",
          content: "<USER_REQUEST>\nInitial step\n</USER_REQUEST>",
        }),
        JSON.stringify({
          step_index: 1,
          source: "MODEL",
          type: "PLANNER_RESPONSE",
          status: "DONE",
          created_at: "2026-12-08T16:00:02Z",
          content: "Replayed step 1",
        }),
      ].join("\n") + "\n",
      "utf8",
    );

    const liveEngine = new LiveAgy2Engine(config, {
      fetchImpl: async () =>
        new Response(
          JSON.stringify({
            id: convId,
            annotations: { title: "Live WS Session" },
            state: {
              runState: "RUN_STATE_RUNNING",
              updateTime: "2026-12-08T16:00:03Z",
            },
          }),
          { status: 200 },
        ),
    });

    const { app, pairing } = await createServer(config, {
      liveEngine,
      pollIntervalMs: 40,
    });

    try {
      await app.ready();
      const { accessToken } = await pairTestDevice(app, pairing);

      // Unauthenticated WS connection is closed with 4001
      const unauthFrames: unknown[] = [];
      let unauthCloseCode: number | undefined;
      const unauthWs = await app.injectWS("/ws", {}, {
        onInit: (ws) => {
          ws.on("message", (d) => unauthFrames.push(JSON.parse(d.toString())));
          ws.on("close", (code) => {
            unauthCloseCode = code;
          });
        },
      });
      await waitFor(() => unauthCloseCode === 4001 || unauthWs.readyState === 3);
      expect(unauthFrames).toHaveLength(0);

      // Authenticated WS connection
      const frames: Array<Record<string, unknown>> = [];
      const ws = await app.injectWS(
        "/ws",
        { headers: { authorization: `Bearer ${accessToken}` } },
        {
          onInit: (socket) => {
            socket.on("message", (raw) => {
              frames.push(JSON.parse(raw.toString()) as Record<string, unknown>);
            });
          },
        },
      );

      await waitFor(() => frames.some((f) => f.type === "hello"));
      expect(frames[0]).toMatchObject({
        type: "hello",
        protocolVersion: "1.0.0",
        hostMode: "sidecar",
      });

      ws.send(JSON.stringify({ type: "ping", ts: 4242 }));
      await waitFor(() => frames.some((f) => f.type === "pong"));
      const pongFrame = frames.find((f) => f.type === "pong");
      expect(pongFrame).toMatchObject({
        type: "pong",
        ts: 4242,
      });
      expect(typeof pongFrame?.serverTs).toBe("number");

      // Subscribe with cursor after step 0 -> replays step 1 and emits conversation.state
      ws.send(
        JSON.stringify({
          type: "subscribe",
          conversationId: convId,
          lastStepIndex: 0,
        }),
      );

      await waitFor(
        () =>
          frames.some(
            (f) =>
              f.type === "transcript.step" &&
              (f.step as { stepIndex?: number }).stepIndex === 1,
          ) && frames.some((f) => f.type === "conversation.state"),
      );

      const replayedSteps = frames.filter((f) => f.type === "transcript.step");
      expect(replayedSteps).toHaveLength(1);
      expect(replayedSteps[0]).toMatchObject({
        type: "transcript.step",
        conversationId: convId,
        step: { stepIndex: 1, content: "Replayed step 1" },
      });

      // Append step 2 with pending ask_question -> live transcript.step + awaitingDesktopInput: true
      await fs.appendFile(
        transcriptFile,
        JSON.stringify({
          step_index: 2,
          source: "MODEL",
          type: "PLANNER_RESPONSE",
          status: "RUNNING",
          created_at: "2026-12-08T16:00:05Z",
          content: "Need your input",
          tool_calls: [{ name: "ask_question", args: { questions: [] } }],
        }) + "\n",
        "utf8",
      );

      await waitFor(() =>
        frames.some(
          (f) =>
            f.type === "transcript.step" &&
            (f.step as { stepIndex?: number }).stepIndex === 2,
        ),
      );
      await waitFor(() =>
        frames.some(
          (f) =>
            f.type === "conversation.state" &&
            f.awaitingDesktopInput === true,
        ),
      );

      const seqs = frames
        .map((f) => f.seq)
        .filter((s): s is number => typeof s === "number");
      for (let i = 1; i < seqs.length; i += 1) {
        expect(seqs[i]!).toBeGreaterThan(seqs[i - 1]!);
      }

      // Unsubscribe stops further step delivery
      const countBeforeUnsub = frames.length;
      ws.send(JSON.stringify({ type: "unsubscribe", conversationId: convId }));
      await new Promise((resolve) => setTimeout(resolve, 60));

      await fs.appendFile(
        transcriptFile,
        JSON.stringify({
          step_index: 3,
          source: "MODEL",
          type: "PLANNER_RESPONSE",
          status: "DONE",
          created_at: "2026-12-08T16:00:09Z",
          content: "Should not be emitted",
        }) + "\n",
        "utf8",
      );
      await new Promise((resolve) => setTimeout(resolve, 120));
      expect(
        frames
          .slice(countBeforeUnsub)
          .some((f) => f.type === "transcript.step"),
      ).toBe(false);

      ws.close();
    } finally {
      await app.close();
    }
  });

  it("seeds latestStep so re-subscribing at the latest ask_question stepIndex emits awaitingDesktopInput: true", async () => {
    const tempDir = await fs.mkdtemp(path.join(os.tmpdir(), "pocket-agy-ws-seed-"));
    tempDirs.push(tempDir);

    const config = createTestConfig(tempDir, {
      hostMode: "sidecar",
      antigravityLsAddress: "127.0.0.1:59997",
      antigravityCsrfToken: TEST_CSRF_TOKEN,
    });

    const convId = "conv-ws-seed";
    const logsDir = path.join(
      config.antigravityBrainDir,
      convId,
      ".system_generated",
      "logs",
    );
    await fs.mkdir(logsDir, { recursive: true });
    await fs.writeFile(
      path.join(logsDir, "transcript.jsonl"),
      [
        JSON.stringify({
          step_index: 0,
          source: "USER_EXPLICIT",
          type: "USER_INPUT",
          status: "DONE",
          created_at: "2026-12-08T16:10:00Z",
          content: "<USER_REQUEST>\nCheck status\n</USER_REQUEST>",
        }),
        JSON.stringify({
          step_index: 1,
          source: "MODEL",
          type: "PLANNER_RESPONSE",
          status: "RUNNING",
          created_at: "2026-12-08T16:10:02Z",
          content: "Please pick an option",
          tool_calls: [{ name: "ask_question", args: { questions: [] } }],
        }),
      ].join("\n") + "\n",
      "utf8",
    );

    const liveEngine = new LiveAgy2Engine(config, {
      fetchImpl: async () =>
        new Response(
          JSON.stringify({
            id: convId,
            annotations: { title: "Question Pending" },
            state: {
              runState: "RUN_STATE_RUNNING",
              updateTime: "2026-12-08T16:10:03Z",
            },
          }),
          { status: 200 },
        ),
    });

    const { app, pairing } = await createServer(config, {
      liveEngine,
      pollIntervalMs: 40,
    });

    try {
      await app.ready();
      const { accessToken } = await pairTestDevice(app, pairing);

      const frames: Array<Record<string, unknown>> = [];
      const ws = await app.injectWS(
        "/ws",
        { headers: { authorization: `Bearer ${accessToken}` } },
        {
          onInit: (socket) => {
            socket.on("message", (raw) => {
              frames.push(JSON.parse(raw.toString()) as Record<string, unknown>);
            });
          },
        },
      );

      await waitFor(() => frames.some((f) => f.type === "hello"));

      // Re-subscribe at the latest stepIndex (1) -> no transcript.step replay,
      // yet initial conversation.state must report awaitingDesktopInput: true.
      ws.send(
        JSON.stringify({
          type: "subscribe",
          conversationId: convId,
          lastStepIndex: 1,
        }),
      );

      await waitFor(() => frames.some((f) => f.type === "conversation.state"));

      const stateFrame = frames.find((f) => f.type === "conversation.state");
      expect(stateFrame).toMatchObject({
        type: "conversation.state",
        conversationId: convId,
        runState: "RUN_STATE_RUNNING",
        title: "Question Pending",
        awaitingDesktopInput: true,
      });
      expect(frames.some((f) => f.type === "transcript.step")).toBe(false);

      ws.close();
    } finally {
      await app.close();
    }
  });

  it("prunes expired uploads during POST /api/v1/uploads", async () => {
    const tempDir = await fs.mkdtemp(path.join(os.tmpdir(), "pocket-agy-prune-"));
    tempDirs.push(tempDir);

    const config = createTestConfig(tempDir);
    const uploadStore = new UploadStore({
      uploadsDir: config.uploadsDir,
      ttlMs: 25,
    });
    const expiredRecord = await uploadStore.saveBuffer({
      fileName: "stale.txt",
      mimeType: "text/plain",
      data: Buffer.from("old-data", "utf8"),
    });

    await new Promise((resolve) => setTimeout(resolve, 45));

    const { app, pairing } = await createServer(config, { uploadStore });
    try {
      const { accessToken } = await pairTestDevice(app, pairing);
      const multipart = buildMultipartPayload(
        "file",
        "fresh.txt",
        "text/plain",
        Buffer.from("fresh-data", "utf8"),
      );
      const uploadRes = await app.inject({
        method: "POST",
        url: "/api/v1/uploads",
        headers: {
          authorization: `Bearer ${accessToken}`,
          "content-type": multipart.contentType,
        },
        payload: multipart.body,
      });
      expect(uploadRes.statusCode).toBe(201);
      const freshBody = uploadRes.json() as { uploadId: string };
      expect(uploadStore.get(expiredRecord.uploadId)).toBeUndefined();
      expect(uploadStore.get(freshBody.uploadId)).toBeDefined();
    } finally {
      await app.close();
    }
  });
});
