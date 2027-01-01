import { EventEmitter } from "node:events";
import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { PassThrough } from "node:stream";
import { afterEach, describe, expect, it } from "vitest";
import { loadConfig } from "../src/config.js";
import { AcpClient, type AcpTransport } from "../src/engines/acp/acpClient.js";
import { AcpEngine } from "../src/engines/acp/index.js";
import { listConversationOverview } from "../src/engines/liveAgy2/artifactReader.js";
import { ConversationServiceClient } from "../src/engines/liveAgy2/conversationClient.js";
import { LiveAgy2Engine } from "../src/engines/liveAgy2/index.js";
import type { TranscriptStep } from "../src/engines/types.js";
import { createServer } from "../src/server.js";

class MockAcpTransport extends EventEmitter implements AcpTransport {
  public readonly stdin = new PassThrough();
  public readonly stdout = new PassThrough();
  private buffer = "";

  public constructor(onRpc: (msg: Record<string, unknown>) => void) {
    super();
    this.stdin.setEncoding("utf8");
    this.stdin.on("data", (chunk: string) => {
      this.buffer += chunk;
      let idx = this.buffer.indexOf("\n");
      while (idx >= 0) {
        const line = this.buffer.slice(0, idx).trim();
        this.buffer = this.buffer.slice(idx + 1);
        if (line) {
          onRpc(JSON.parse(line) as Record<string, unknown>);
        }
        idx = this.buffer.indexOf("\n");
      }
    });
  }

  public push(payload: Record<string, unknown>): void {
    this.stdout.write(`${JSON.stringify(payload)}\n`);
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

describe("Overhauled Overview, Subagents, Steps, Focus & Git Summary", () => {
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

  it("filters child subagents from top-level Live Agy 2.0 listings and lists children by parentConversationId", async () => {
    const capturedBodies: Array<Record<string, unknown>> = [];
    const client = new ConversationServiceClient({
      lsAddress: "http://127.0.0.1:9999",
      csrfToken: "csrf-test",
      fetchImpl: async (_url, init) => {
        const body = JSON.parse(String(init?.body ?? "{}")) as Record<string, unknown>;
        capturedBodies.push(body);
        const isChildQuery = typeof body.parentConversationId === "string";
        const conversations = isChildQuery
          ? [
              {
                id: "11111111-1111-4111-8111-111111111111",
                metadata: {
                  projectId: "proj-1",
                  parentConversationId: body.parentConversationId,
                  createTime: "2026-12-16T07:00:00Z",
                },
                annotations: { title: "Codebase Researcher" },
                state: {
                  runState: "RUN_STATE_RUNNING",
                  summary: "Inspecting drawer components",
                  updateTime: "2026-12-16T07:01:00Z",
                },
              },
            ]
          : [
              {
                id: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
                metadata: { projectId: "proj-1", createTime: "2026-12-16T06:00:00Z" },
                annotations: { title: "Main Session" },
                state: { runState: "RUN_STATE_RUNNING", updateTime: "2026-12-16T07:00:00Z" },
              },
              {
                id: "11111111-1111-4111-8111-111111111111",
                metadata: {
                  projectId: "proj-1",
                  parentConversationId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
                  createTime: "2026-12-16T07:00:00Z",
                },
                annotations: { title: "Leaked Subagent" },
                state: { runState: "RUN_STATE_RUNNING", updateTime: "2026-12-16T07:01:00Z" },
              },
            ];
        return new Response(JSON.stringify({ conversations }), {
          status: 200,
          headers: { "Content-Type": "application/json" },
        });
      },
    });

    const topLevel = await client.listConversations();
    expect(topLevel.conversations.map((c) => c.id)).toEqual([
      "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
    ]);

    const children = await client.listChildConversations("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
    expect(children).toHaveLength(1);
    expect(children[0]!.id).toBe("11111111-1111-4111-8111-111111111111");
    expect(children[0]!.runState).toBe("RUN_STATE_RUNNING");
    expect(capturedBodies[1]).toMatchObject({
      parentConversationId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
    });
  });

  it("reconciles live child subagents, swarm/workflow, manage_subagents kill, manage_task kill, focus, steps, and toolStats", async () => {
    const brainDir = await mkTmp("agy-overview-");
    const parentId = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
    const childId = "11111111-1111-4111-8111-111111111111";
    const killedChildId = "22222222-2222-4222-8222-222222222222";

    // Create child brain transcript + artifact on disk
    const childLogs = path.join(brainDir, childId, ".system_generated", "logs");
    await fs.mkdir(childLogs, { recursive: true });
    await fs.writeFile(path.join(brainDir, childId, "findings.md"), "# Findings\n", "utf8");
    await fs.writeFile(
      path.join(childLogs, "transcript.jsonl"),
      `${JSON.stringify({
        step_index: 0,
        type: "PLANNER_RESPONSE",
        status: "DONE",
        created_at: "2026-12-16T07:01:30Z",
        model: "gemini-test",
        content: "Found 3 subagent bugs in artifactReader.ts",
        tool_calls: [],
      })}\n`,
      "utf8",
    );

    const steps: TranscriptStep[] = [
      {
        stepIndex: 0,
        role: "assistant",
        type: "PLANNER_RESPONSE",
        status: "DONE",
        createdAt: "2026-12-16T07:00:00Z",
        model: null,
        content: null,
        thinking: null,
        toolCalls: [
          {
            id: "f-1",
            name: "update_focus",
            summary: null,
            argsJson: JSON.stringify({ focus: "Auditing drawer subagent telemetry" }),
            outputPreview: null,
            status: "done",
          },
          {
            id: "st-1",
            name: "update_steps",
            summary: null,
            argsJson: JSON.stringify({
              steps: [
                { title: "Audit bridge", status: "done" },
                { title: "Overhaul drawer", status: "in_progress" },
              ],
            }),
            outputPreview: null,
            status: "done",
          },
          {
            id: "sub-launch-1",
            name: "invoke_subagent",
            summary: "Launch researcher",
            argsJson: JSON.stringify({
              TypeName: "research",
              Role: "Codebase Researcher",
              Prompt: "Inspect drawer code",
            }),
            outputPreview: JSON.stringify({ conversationId: childId }),
            status: "done", // Launch returned immediately, but child is still RUNNING!
          },
          {
            id: "sub-launch-2",
            name: "invoke_subagent",
            summary: "Launch browser",
            argsJson: JSON.stringify({
              TypeName: "browser",
              Role: "Browser Tester",
              Prompt: "Check page",
            }),
            outputPreview: `Started subagent ${killedChildId}`,
            status: "done",
          },
          {
            id: "sub-kill-2",
            name: "manage_subagents",
            summary: null,
            argsJson: JSON.stringify({ Action: "kill", ConversationIds: [killedChildId] }),
            outputPreview: "Killed",
            status: "done",
          },
          {
            id: "sw-1",
            name: "swarm",
            summary: null,
            argsJson: JSON.stringify({
              action: "add",
              name: "worker",
              n: 2,
              brief: "Audit files",
            }),
            outputPreview: "ok",
            status: "done",
          },
          {
            id: "sw-kill",
            name: "swarm",
            summary: null,
            argsJson: JSON.stringify({ action: "kill", name: "worker-2" }),
            outputPreview: "killed",
            status: "done",
          },
          {
            id: "bg-1",
            name: "run_command",
            summary: "Start dev server",
            argsJson: JSON.stringify({ CommandLine: "pnpm dev", IsDaemon: true }),
            outputPreview: "running as a background task",
            status: "running",
          },
          {
            id: "bg-kill",
            name: "manage_task",
            summary: null,
            argsJson: JSON.stringify({ Action: "kill", TaskId: "bg-1" }),
            outputPreview: "killed",
            status: "done",
          },
          {
            id: "err-1",
            name: "run_command",
            summary: "Failing test",
            argsJson: JSON.stringify({ CommandLine: "pnpm test" }),
            outputPreview: "AssertionError: boom",
            status: "error",
          },
        ],
      },
    ];

    const overview = await listConversationOverview(brainDir, parentId, steps, undefined, {
      parentIsActive: true,
      liveChildConversations: [
        {
          id: childId,
          engine: "live_agy2",
          projectId: "proj-1",
          title: "Codebase Researcher",
          summary: "Inspecting drawer",
          runState: "RUN_STATE_RUNNING",
          pinned: false,
          starred: false,
          archived: false,
          createdAt: "2026-12-16T07:00:00Z",
          updatedAt: "2026-12-16T07:01:30Z",
          capabilities: {
            tokenStreaming: false,
            canApproveTools: false,
            canAnswerQuestions: false,
            canCancelTurn: false,
            canSteerTurn: false,
          },
        },
      ],
    });

    expect(overview.focus).toBe("Auditing drawer subagent telemetry");
    expect(overview.steps).toEqual([
      { title: "Audit bridge", status: "done" },
      { title: "Overhaul drawer", status: "in_progress" },
    ]);

    // Live child overrides premature "done" with "running", and hydrates child brain stats
    const researcher = overview.subagents.find((s) => s.conversationId === childId);
    expect(researcher).toMatchObject({
      role: "Codebase Researcher",
      typeName: "research",
      status: "running",
      artifactCount: 1,
      stepCount: 1,
      model: "gemini-test",
    });
    expect(researcher?.resultPreview).toContain("Found 3 subagent bugs");

    // Killed subagent marked cancelled
    const browserSub = overview.subagents.find((s) => s.conversationId === killedChildId);
    expect(browserSub?.status).toBe("cancelled");

    // Swarm workers: worker-1 running, worker-2 cancelled
    expect(overview.subagents.find((s) => s.id === "swarm:worker-1")?.status).toBe("running");
    expect(overview.subagents.find((s) => s.id === "swarm:worker-2")?.status).toBe("cancelled");

    // Background daemon killed via manage_task transitions to done, and subagents are NOT duplicated in backgroundTasks
    expect(overview.backgroundTasks).toHaveLength(1);
    expect(overview.backgroundTasks[0]).toMatchObject({
      id: "bg-1",
      kind: "daemon",
      status: "done",
    });

    // Tool stats record error count & error preview
    expect(overview.toolStats?.errorCount).toBe(1);
    expect(overview.toolStats?.recentTools[0]).toMatchObject({
      name: "run_command",
      status: "error",
      errorPreview: "AssertionError: boom",
    });
  });

  it("serves enriched GET /artifacts (with gitSummary & live ACP mid-turn steps) and GET /subagents/:subId with ownership check", async () => {
    const tmp = await mkTmp("agy-srv-overview-");
    const brainDir = path.join(tmp, "brain");
    const projectsDir = path.join(tmp, "projects");
    const projRoot = path.join(tmp, "repo");
    const dataDir = path.join(tmp, "data");
    await fs.mkdir(projectsDir, { recursive: true });
    await fs.mkdir(projRoot, { recursive: true });
    await fs.writeFile(
      path.join(projectsDir, "proj-1.json"),
      JSON.stringify({
        id: "proj-1",
        name: "Demo",
        projectResources: {
          resources: [{ folderUri: projRoot }],
        },
      }),
      "utf8",
    );

    const parentId = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
    const childId = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
    const unrelatedId = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";

    // Parent & child transcripts in Live Agy 2.0 brainDir
    await fs.mkdir(path.join(brainDir, parentId, ".system_generated", "logs"), { recursive: true });
    await fs.writeFile(
      path.join(brainDir, parentId, ".system_generated", "logs", "transcript.jsonl"),
      `${JSON.stringify({
        step_index: 0,
        type: "PLANNER_RESPONSE",
        status: "DONE",
        created_at: "2026-12-16T07:05:00Z",
        content: "Spawning helper",
        tool_calls: [
          {
            id: "tc-sub",
            name: "invoke_subagent",
            status: "DONE",
            args: { TypeName: "research", Role: "Deep Audit", Prompt: "Check logs" },
            output_preview: JSON.stringify({ conversationId: childId }),
          },
        ],
      })}\n`,
      "utf8",
    );

    await fs.mkdir(path.join(brainDir, childId, ".system_generated", "logs"), { recursive: true });
    await fs.writeFile(path.join(brainDir, childId, "audit.md"), "# Child Audit\n", "utf8");
    await fs.writeFile(
      path.join(brainDir, childId, ".system_generated", "logs", "transcript.jsonl"),
      `${JSON.stringify({
        step_index: 0,
        type: "PLANNER_RESPONSE",
        status: "DONE",
        created_at: "2026-12-16T07:05:10Z",
        content: "Child finished auditing.",
        tool_calls: [
          {
            id: "c-edit",
            name: "edit_file",
            status: "DONE",
            args: { Path: "src/foo.ts" },
          },
        ],
      })}\n`,
      "utf8",
    );

    const baseConfig = loadConfig({
      ANTIGRAVITY_LS_ADDRESS: "http://127.0.0.1:9999",
      ANTIGRAVITY_CSRF_TOKEN: "csrf-test",
    });
    const config = {
      ...baseConfig,
      dataDir,
      projectsDir,
      antigravityBrainDir: brainDir,
      antigravityCliBrainDir: path.join(tmp, "cli-brain"),
      akagiHomeDir: path.join(tmp, "akagi"),
      uploadsDir: path.join(dataDir, "uploads"),
    };

    const liveEngine = new LiveAgy2Engine(config, {
      fetchImpl: async (url) => {
        const u = String(url);
        if (u.endsWith("/GetConversation")) {
          return new Response(
            JSON.stringify({
              conversation: {
                id: parentId,
                metadata: { projectId: "proj-1", createTime: "2026-12-16T07:00:00Z" },
                annotations: { title: "Parent" },
                state: { runState: "RUN_STATE_IDLE", updateTime: "2026-12-16T07:05:00Z" },
              },
            }),
            { status: 200, headers: { "Content-Type": "application/json" } },
          );
        }
        return new Response(JSON.stringify({ conversations: [] }), {
          status: 200,
          headers: { "Content-Type": "application/json" },
        });
      },
    });

    const acpClient = new AcpClient(
      () =>
        new MockAcpTransport((msg) => {
          if (msg.method === "initialize") {
            // noop
          }
        }),
    );
    const acpEngine = new AcpEngine({ client: acpClient, projectsDir });

    const { app, pairing } = await createServer(config, {
      liveEngine,
      acpEngine,
      gitRunner: async (args) => {
        if (args[0] === "rev-parse") return "main\n";
        if (args[0] === "status") return " M src/app.ts\n";
        if (args[0] === "diff") {
          return "diff --git a/src/app.ts b/src/app.ts\n--- a/src/app.ts\n+++ b/src/app.ts\n@@ -1 +1,2 @@\n+const x = 1;\n";
        }
        return "";
      },
    });

    try {
      const challenge = pairing.getOrCreateChallenge();
      const ex = pairing.exchangePin(challenge.pin, "Pixel");
      const auth = { authorization: `Bearer ${ex!.accessToken}` };

      const overviewRes = await app.inject({
        method: "GET",
        url: `/api/v1/conversations/${parentId}/artifacts`,
        headers: auth,
      });
      expect(overviewRes.statusCode).toBe(200);
      const body = overviewRes.json();
      expect(body.gitSummary).toMatchObject({
        branch: "main",
        totalFiles: 1,
        additions: 1,
        deletions: 0,
      });
      expect(body.subagents).toHaveLength(1);
      expect(body.subagents[0]).toMatchObject({
        conversationId: childId,
        role: "Deep Audit",
        artifactCount: 1,
      });

      // Authorized subagent drill-down
      const subRes = await app.inject({
        method: "GET",
        url: `/api/v1/conversations/${parentId}/subagents/${childId}`,
        headers: auth,
      });
      expect(subRes.statusCode).toBe(200);
      expect(subRes.json()).toMatchObject({
        parentConversationId: parentId,
        conversationId: childId,
        role: "Deep Audit",
        modifiedFiles: ["src/foo.ts"],
      });
      expect(subRes.json().artifacts.map((a: { name: string }) => a.name)).toEqual(["audit.md"]);
      expect(subRes.json().steps).toHaveLength(1);

      // Unrelated conversation ID rejected with 404
      const deniedRes = await app.inject({
        method: "GET",
        url: `/api/v1/conversations/${parentId}/subagents/${unrelatedId}`,
        headers: auth,
      });
      expect(deniedRes.statusCode).toBe(404);
    } finally {
      await app.close();
    }
  });
});
