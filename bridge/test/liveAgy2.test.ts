import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { describe, expect, it, vi } from "vitest";
import { loadConfig } from "../src/config.js";
import {
  AgentApiError,
  AgentApiRunner,
  parseAgentApiBatContent,
  resolveAgentApiCommand,
  type ExecFileImpl,
} from "../src/engines/liveAgy2/agentApiRunner.js";
import { ConversationCache } from "../src/engines/liveAgy2/conversationCache.js";
import {
  ConversationServiceClient,
  ConversationServiceError,
  LIVE_AGY2_CAPABILITIES,
} from "../src/engines/liveAgy2/conversationClient.js";
import {
  LiveAgy2Engine,
  LiveAgy2NotReadyError,
} from "../src/engines/liveAgy2/index.js";

const TEST_LS_ADDRESS = "127.0.0.1:54321";
const TEST_CSRF_TOKEN = "secret-csrf-token-xyz-987";

function createSidecarConfig() {
  return loadConfig({
    POCKET_AGY_LOG_LEVEL: "silent",
    ANTIGRAVITY_LS_ADDRESS: TEST_LS_ADDRESS,
    ANTIGRAVITY_CSRF_TOKEN: TEST_CSRF_TOKEN,
  });
}

function createStandaloneConfig() {
  return loadConfig({
    POCKET_AGY_LOG_LEVEL: "silent",
  });
}

describe("ConversationServiceClient", () => {
  it("constructs Connect HTTP+JSON requests with exact headers and maps ListConversations pagination", async () => {
    const calls: Array<{ url: string; init: RequestInit | undefined }> = [];
    const fetchMock: typeof fetch = async (input, init) => {
      const url = typeof input === "string" ? input : input.toString();
      calls.push({ url, init });
      return new Response(
        JSON.stringify({
          conversations: [
            {
              id: "conv-1",
              metadata: {
                createTime: "2026-12-08T10:00:00Z",
                projectId: "proj-alpha",
              },
              annotations: {
                title: "Auth Refactor",
                pinned: true,
                starred: false,
                archived: false,
              },
              state: {
                summary: "Fallback summary",
                runState: "RUN_STATE_RUNNING",
                updateTime: "2026-12-08T10:05:00Z",
              },
            },
            {
              id: "conv-2",
              metadata: {
                createTime: "2026-12-08T09:00:00Z",
              },
              annotations: {
                title: "   ",
                archived: true,
              },
              state: {
                summary: "Summary title fallback",
                runState: "RUN_STATE_IDLE",
                updateTime: "2026-12-08T09:30:00Z",
              },
            },
            {
              id: "conv-3",
              state: {
                updateTime: "2026-12-08T08:00:00Z",
              },
            },
          ],
          nextPageToken: "page-2-token",
        }),
        { status: 200, headers: { "Content-Type": "application/json" } },
      );
    };

    const client = new ConversationServiceClient({
      lsAddress: TEST_LS_ADDRESS,
      csrfToken: TEST_CSRF_TOKEN,
      fetchImpl: fetchMock,
    });

    const result = await client.listConversations({
      projectId: "proj-alpha",
      includeArchived: true,
      pageSize: 20,
      pageToken: "page-1-token",
    });

    expect(calls).toHaveLength(1);
    expect(calls[0]?.url).toBe(
      "http://127.0.0.1:54321/product.v1.ConversationService/ListConversations",
    );
    expect(calls[0]?.init?.method).toBe("POST");
    expect(calls[0]?.init?.headers).toEqual({
      "Content-Type": "application/json",
      "Connect-Protocol-Version": "1",
      "x-antigravity-csrf-token": TEST_CSRF_TOKEN,
    });
    expect(JSON.parse(String(calls[0]?.init?.body))).toEqual({
      projectId: "proj-alpha",
      includeArchived: true,
      pageSize: 20,
      pageToken: "page-1-token",
    });

    expect(result.nextPageToken).toBe("page-2-token");
    expect(result.conversations).toEqual([
      {
        id: "conv-1",
        engine: "live_agy2",
        projectId: "proj-alpha",
        title: "Auth Refactor",
        summary: "Fallback summary",
        runState: "RUN_STATE_RUNNING",
        pinned: true,
        starred: false,
        archived: false,
        createdAt: "2026-12-08T10:00:00Z",
        updatedAt: "2026-12-08T10:05:00Z",
        capabilities: LIVE_AGY2_CAPABILITIES,
      },
      {
        id: "conv-2",
        engine: "live_agy2",
        projectId: null,
        title: "Summary title fallback",
        summary: "Summary title fallback",
        runState: "RUN_STATE_IDLE",
        pinned: false,
        starred: false,
        archived: true,
        createdAt: "2026-12-08T09:00:00Z",
        updatedAt: "2026-12-08T09:30:00Z",
        capabilities: LIVE_AGY2_CAPABILITIES,
      },
      {
        id: "conv-3",
        engine: "live_agy2",
        projectId: null,
        title: "(untitled)",
        summary: null,
        runState: "RUN_STATE_IDLE",
        pinned: false,
        starred: false,
        archived: false,
        createdAt: null,
        updatedAt: "2026-12-08T08:00:00Z",
        capabilities: LIVE_AGY2_CAPABILITIES,
      },
    ]);
  });

  it("sends prompt as [{ text }] in CreateConversation and omits prompt when empty", async () => {
    const bodies: Array<Record<string, unknown>> = [];
    const fetchMock: typeof fetch = async (_input, init) => {
      bodies.push(JSON.parse(String(init?.body)) as Record<string, unknown>);
      return new Response(
        JSON.stringify({
          conversation: {
            id: "conv-new",
            metadata: { projectId: "proj-1", createTime: "2026-12-08T12:00:00Z" },
            annotations: { title: "New Task" },
            state: { runState: "RUN_STATE_RUNNING", updateTime: "2026-12-08T12:00:01Z" },
          },
        }),
        { status: 200 },
      );
    };

    const client = new ConversationServiceClient({
      lsAddress: TEST_LS_ADDRESS,
      csrfToken: TEST_CSRF_TOKEN,
      fetchImpl: fetchMock,
    });

    const created = await client.createConversation({
      projectId: "proj-1",
      title: "New Task",
      model: "selected-model",
      tags: ["mobile", "urgent"],
      prompt: "Summarize the latest diff.",
    });

    expect(bodies[0]).toEqual({
      projectId: "proj-1",
      title: "New Task",
      model: "selected-model",
      tags: ["mobile", "urgent"],
      prompt: [{ text: "Summarize the latest diff." }],
    });
    expect(created.id).toBe("conv-new");
    expect(created.title).toBe("New Task");
    expect(created.runState).toBe("RUN_STATE_RUNNING");

    await client.createConversation({ title: "Empty Idle", prompt: "" });
    expect(bodies[1]).toEqual({ title: "Empty Idle" });
    expect(bodies[1]).not.toHaveProperty("prompt");
  });

  it("supports GetConversation, UpdateConversation, and DeleteConversation", async () => {
    const calls: Array<{ url: string; body: Record<string, unknown> }> = [];
    const fetchMock: typeof fetch = async (input, init) => {
      const url = typeof input === "string" ? input : input.toString();
      const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
      calls.push({ url, body });

      if (url.endsWith("/GetConversation")) {
        return new Response(
          JSON.stringify({
            id: "conv-42",
            annotations: { title: "Existing" },
            state: { runState: "RUN_STATE_IDLE", updateTime: "2026-12-08T12:10:00Z" },
          }),
          { status: 200 },
        );
      }

      if (url.endsWith("/UpdateConversation")) {
        return new Response(
          JSON.stringify({
            id: "conv-42",
            annotations: { title: "Renamed", pinned: true, starred: true, archived: false },
            state: { runState: "RUN_STATE_IDLE", updateTime: "2026-12-08T12:15:00Z" },
          }),
          { status: 200 },
        );
      }

      return new Response(JSON.stringify({}), { status: 200 });
    };

    const client = new ConversationServiceClient({
      lsAddress: TEST_LS_ADDRESS,
      csrfToken: TEST_CSRF_TOKEN,
      fetchImpl: fetchMock,
    });

    const fetched = await client.getConversation("conv-42");
    expect(fetched.id).toBe("conv-42");
    expect(fetched.title).toBe("Existing");

    const updated = await client.updateConversation("conv-42", {
      title: "Renamed",
      pinned: true,
      starred: true,
      archived: false,
    });
    expect(updated.title).toBe("Renamed");
    expect(updated.pinned).toBe(true);
    expect(updated.starred).toBe(true);

    await client.deleteConversation("conv-42");

    expect(calls[0]).toEqual({
      url: "http://127.0.0.1:54321/product.v1.ConversationService/GetConversation",
      body: { conversationId: "conv-42" },
    });
    expect(calls[1]).toEqual({
      url: "http://127.0.0.1:54321/product.v1.ConversationService/UpdateConversation",
      body: {
        conversationId: "conv-42",
        annotations: {
          title: "Renamed",
          pinned: true,
          starred: true,
          archived: false,
        },
      },
    });
    expect(calls[2]).toEqual({
      url: "http://127.0.0.1:54321/product.v1.ConversationService/DeleteConversation",
      body: { conversationId: "conv-42" },
    });
  });

  it("redacts CSRF token from HTTP and network errors", async () => {
    const httpErrorClient = new ConversationServiceClient({
      lsAddress: TEST_LS_ADDRESS,
      csrfToken: TEST_CSRF_TOKEN,
      fetchImpl: async () =>
        new Response(
          JSON.stringify({
            code: "unauthenticated",
            message: `Rejected header x-antigravity-csrf-token=${TEST_CSRF_TOKEN}`,
          }),
          { status: 401 },
        ),
    });

    let caughtHttp: unknown;
    try {
      await httpErrorClient.getConversation("conv-1");
    } catch (err) {
      caughtHttp = err;
    }

    expect(caughtHttp).toBeInstanceOf(ConversationServiceError);
    expect((caughtHttp as ConversationServiceError).statusCode).toBe(401);
    expect((caughtHttp as ConversationServiceError).code).toBe("unauthenticated");
    expect((caughtHttp as Error).message).not.toContain(TEST_CSRF_TOKEN);
    expect((caughtHttp as Error).message).toContain("[REDACTED]");

    const networkErrorClient = new ConversationServiceClient({
      lsAddress: TEST_LS_ADDRESS,
      csrfToken: TEST_CSRF_TOKEN,
      fetchImpl: async () => {
        throw new Error(`fetch failed with token ${TEST_CSRF_TOKEN}`);
      },
    });

    let caughtNet: unknown;
    try {
      await networkErrorClient.listConversations();
    } catch (err) {
      caughtNet = err;
    }

    expect(caughtNet).toBeInstanceOf(ConversationServiceError);
    expect((caughtNet as Error).message).not.toContain(TEST_CSRF_TOKEN);
    expect((caughtNet as Error).message).toContain("[REDACTED]");
  });
});

describe("AgentApiRunner & Windows command resolution", () => {
  it("parses Windows agentapi.bat wrapper target .exe and prefix args safely", () => {
    const bat = [
      "@echo off",
      '"C:\\Users\\Asus\\AppData\\Local\\Programs\\antigravity\\resources\\bin\\language_server.exe" agentapi %*',
    ].join("\r\n");

    expect(parseAgentApiBatContent(bat)).toEqual({
      command:
        "C:\\Users\\Asus\\AppData\\Local\\Programs\\antigravity\\resources\\bin\\language_server.exe",
      prefixArgs: ["agentapi"],
    });
  });

  it("resolves ~/.gemini/antigravity/bin/agentapi.bat on win32 and falls back to agentapi on POSIX", async () => {
    const batPath =
      "C:\\Users\\Asus\\.gemini\\antigravity\\bin\\agentapi.bat";
    const resolvedWin = await resolveAgentApiCommand({
      platform: "win32",
      homeDir: "C:\\Users\\Asus",
      env: { PATH: "C:\\Windows\\System32" },
      fileExistsImpl: async (p) => p === batPath,
      readFileImpl: async () =>
        '@echo off\r\n"C:\\Program Files\\Antigravity\\language_server.exe" agentapi %*\r\n',
    });

    expect(resolvedWin).toEqual({
      command: "C:\\Program Files\\Antigravity\\language_server.exe",
      prefixArgs: ["agentapi"],
    });

    const resolvedPosix = await resolveAgentApiCommand({
      platform: "linux",
    });
    expect(resolvedPosix).toEqual({
      command: "agentapi",
      prefixArgs: [],
    });
  });

  it("throws AgentApiError when agentapi.bat cannot be resolved on win32", async () => {
    await expect(
      resolveAgentApiCommand({
        platform: "win32",
        homeDir: "C:\\Users\\Missing",
        env: { PATH: "" },
        fileExistsImpl: async () => false,
      }),
    ).rejects.toBeInstanceOf(AgentApiError);
  });

  it("runs send-message --as-user with --model, --title, attachments, and shell: false", async () => {
    const execCalls: Array<{
      file: string;
      args: readonly string[];
      shell: boolean;
      env: NodeJS.ProcessEnv | undefined;
    }> = [];

    const execMock: ExecFileImpl = async (file, args, options) => {
      execCalls.push({
        file,
        args,
        shell: options.shell,
        env: options.env,
      });
      return { stdout: "Message sent", stderr: "" };
    };

    const runner = new AgentApiRunner({
      platform: "win32",
      homeDir: "C:\\Users\\Asus",
      env: { PATH: "C:\\Tools" },
      lsAddress: TEST_LS_ADDRESS,
      csrfToken: TEST_CSRF_TOKEN,
      fileExistsImpl: async (p) => p === "C:\\Tools\\agentapi.bat",
      readFileImpl: async () =>
        '@echo off\r\n"C:\\Antigravity\\language_server.exe" agentapi %*\r\n',
      execFileImpl: execMock,
    });

    const res = await runner.sendMessageAsUser({
      conversationId: "conv-99",
      content: "Please review this screenshot",
      model: "chosen-model-id",
      title: "Mobile prompt",
      attachmentPaths: ["C:\\data\\uploads\\img1.png", "C:\\data\\uploads\\spec.md"],
    });

    expect(res.conversationId).toBe("conv-99");
    expect(execCalls).toHaveLength(1);
    expect(execCalls[0]?.file).toBe("C:\\Antigravity\\language_server.exe");
    expect(execCalls[0]?.shell).toBe(false);
    expect(execCalls[0]?.env?.ANTIGRAVITY_LS_ADDRESS).toBe(TEST_LS_ADDRESS);
    expect(execCalls[0]?.env?.ANTIGRAVITY_CSRF_TOKEN).toBe(TEST_CSRF_TOKEN);
    expect(execCalls[0]?.args).toEqual([
      "agentapi",
      "send-message",
      "--as-user",
      "--model=chosen-model-id",
      "--title=Mobile prompt",
      "conv-99",
      "Please review this screenshot\n\nAttached files:\n- C:\\data\\uploads\\img1.png\n- C:\\data\\uploads\\spec.md",
    ]);
  });

  it("runs get-conversation-metadata and redacts CSRF token on CLI failure", async () => {
    const execMock = vi
      .fn<ExecFileImpl>()
      .mockResolvedValueOnce({
        stdout: JSON.stringify({ id: "conv-99", title: "Live Chat" }),
        stderr: "",
      })
      .mockRejectedValueOnce(
        Object.assign(new Error("Command failed"), {
          stderr: `Failed auth with ${TEST_CSRF_TOKEN}`,
          code: 1,
        }),
      );

    const runner = new AgentApiRunner({
      platform: "linux",
      lsAddress: TEST_LS_ADDRESS,
      csrfToken: TEST_CSRF_TOKEN,
      execFileImpl: execMock,
    });

    const metadata = await runner.getConversationMetadata("conv-99");
    expect(metadata).toEqual({ id: "conv-99", title: "Live Chat" });
    expect(execMock).toHaveBeenNthCalledWith(
      1,
      "agentapi",
      ["get-conversation-metadata", "conv-99"],
      expect.objectContaining({ shell: false }),
    );

    let caught: unknown;
    try {
      await runner.sendMessageAsUser({
        conversationId: "conv-99",
        content: "hello",
      });
    } catch (err) {
      caught = err;
    }

    expect(caught).toBeInstanceOf(AgentApiError);
    expect((caught as AgentApiError).exitCode).toBe(1);
    expect((caught as Error).message).not.toContain(TEST_CSRF_TOKEN);
    expect((caught as Error).message).toContain("[REDACTED]");
  });
});

describe("LiveAgy2Engine", () => {
  it("throws LiveAgy2NotReadyError (LIVE_AGY2_NOT_READY) when invoked in standalone mode", async () => {
    const engine = new LiveAgy2Engine(createStandaloneConfig());
    expect(engine.isReady()).toBe(false);

    const invocations: Array<() => Promise<unknown>> = [
      () => engine.listConversations(),
      () => engine.getConversation("conv-1"),
      () => engine.createConversation({ title: "Test" }),
      () => engine.updateConversation("conv-1", { pinned: true }),
      () => engine.deleteConversation("conv-1"),
      () => engine.sendMessage({ conversationId: "conv-1", content: "Hi" }),
      () => engine.getConversationMetadata("conv-1"),
    ];

    for (const invoke of invocations) {
      let caught: unknown;
      try {
        await invoke();
      } catch (err) {
        caught = err;
      }
      expect(caught).toBeInstanceOf(LiveAgy2NotReadyError);
      expect((caught as LiveAgy2NotReadyError).code).toBe("LIVE_AGY2_NOT_READY");
    }
  });

  it("composes ConversationServiceClient and AgentApiRunner when ready", async () => {
    const fetchMock: typeof fetch = async (input) => {
      const url = typeof input === "string" ? input : input.toString();
      if (url.endsWith("/CreateConversation")) {
        return new Response(
          JSON.stringify({
            conversation: {
              id: "conv-live-1",
              annotations: { title: "Live Session" },
              state: { runState: "RUN_STATE_IDLE", updateTime: "2026-12-08T12:30:00Z" },
            },
          }),
          { status: 200 },
        );
      }
      return new Response(
        JSON.stringify({
          conversations: [
            {
              id: "conv-live-1",
              annotations: { title: "Live Session" },
              state: { runState: "RUN_STATE_IDLE", updateTime: "2026-12-08T12:30:00Z" },
            },
          ],
        }),
        { status: 200 },
      );
    };

    const execMock: ExecFileImpl = async (_file, args) => ({
      stdout: `Dispatched ${args.join(" ")}`,
      stderr: "",
    });

    const engine = new LiveAgy2Engine(createSidecarConfig(), {
      fetchImpl: fetchMock,
      execFileImpl: execMock,
      agentApiOptions: {
        platform: "linux",
      },
    });

    expect(engine.isReady()).toBe(true);

    const created = await engine.createConversation({
      title: "Live Session",
      prompt: "Hello Antigravity",
    });
    expect(created.id).toBe("conv-live-1");

    const listed = await engine.listConversations();
    expect(listed.conversations).toHaveLength(1);
    expect(listed.conversations[0]?.id).toBe("conv-live-1");

    const sent = await engine.sendMessage({
      conversationId: "conv-live-1",
      content: "Continue task",
      model: "user-selected-model",
    });
    expect(sent.conversationId).toBe("conv-live-1");
    expect(sent.stdout).toContain("send-message --as-user --model=user-selected-model");
  });

  it("progressively caches paginated ListConversations, serves instant filtered reads, and persists snapshots to disk", async () => {
    const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), "pocket-agy-cache-"));
    const cacheFilePath = path.join(tmpDir, "conversations-cache.json");

    let callCount = 0;
    const fetchMock: typeof fetch = async (_input, init) => {
      callCount += 1;
      const body = JSON.parse(String(init?.body ?? "{}")) as { pageToken?: string };
      if (!body.pageToken) {
        return new Response(
          JSON.stringify({
            conversations: [
              {
                id: "conv-p1",
                metadata: { projectId: "proj-a", createTime: "2026-12-09T01:00:00Z" },
                annotations: { title: "Page 1 Session" },
                state: { runState: "RUN_STATE_IDLE", updateTime: "2026-12-09T02:00:00Z" },
              },
            ],
            nextPageToken: "tok-2",
          }),
          { status: 200 },
        );
      }
      return new Response(
        JSON.stringify({
          conversations: [
            {
              id: "conv-p2",
              metadata: { projectId: "proj-b", createTime: "2026-12-08T01:00:00Z" },
              annotations: { title: "Page 2 Session" },
              state: { runState: "RUN_STATE_IDLE", updateTime: "2026-12-08T02:00:00Z" },
            },
          ],
        }),
        { status: 200 },
      );
    };

    try {
      const client = new ConversationServiceClient({
        lsAddress: TEST_LS_ADDRESS,
        csrfToken: TEST_CSRF_TOKEN,
        fetchImpl: fetchMock,
      });
      const cache = new ConversationCache(client, {
        cacheFilePath,
        pageSize: 1,
        maxPages: 4,
        staleAfterMs: 60_000,
      });

      const refreshPromise = cache.triggerBackgroundRefresh();
      await refreshPromise;

      expect(callCount).toBe(2);
      const all = await cache.listConversations({ pageSize: 10 });
      expect(all.conversations.map((c) => c.id)).toEqual(["conv-p1", "conv-p2"]);

      const projB = await cache.listConversations({ projectId: "proj-b" });
      expect(projB.conversations.map((c) => c.id)).toEqual(["conv-p2"]);

      // Disk snapshot restores immediately into a fresh cache without calling upstream
      const coldClient = new ConversationServiceClient({
        lsAddress: TEST_LS_ADDRESS,
        csrfToken: TEST_CSRF_TOKEN,
        fetchImpl: async () => {
          throw new Error("Should not hit upstream while warm from disk");
        },
      });
      const restored = new ConversationCache(coldClient, {
        cacheFilePath,
        staleAfterMs: 60_000,
      });
      await restored.loadFromDisk();
      const fromDisk = await restored.listConversations({ pageSize: 10 });
      expect(fromDisk.conversations).toHaveLength(2);
    } finally {
      await fs.rm(tmpDir, { recursive: true, force: true });
    }
  });
});
