import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import {
  listConversationOverview,
  readArtifactFile,
} from "../src/engines/liveAgy2/artifactReader.js";
import {
  detectAwaitingDesktopInput,
  extractCleanUserText,
  foldToolResultSteps,
  parseTranscriptLine,
  readTranscript,
  TranscriptStore,
  TranscriptWatcher,
  type TranscriptStep,
} from "../src/engines/liveAgy2/transcriptReader.js";

async function waitFor(
  predicate: () => boolean,
  timeoutMs = 3_000,
  stepMs = 25,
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

describe("transcriptReader & artifactReader", () => {
  const tempDirs: string[] = [];
  const watchers: TranscriptWatcher[] = [];

  afterEach(async () => {
    for (const watcher of watchers.splice(0)) {
      watcher.stop();
    }
    await Promise.all(
      tempDirs.splice(0).map((dir) => fs.rm(dir, { recursive: true, force: true })),
    );
  });

  it("extracts clean user request text and parses real transcript.jsonl lines", () => {
    expect(
      extractCleanUserText(
        "<USER_REQUEST>\n  Build Phase 1 bridge  \n</USER_REQUEST>\n<ADDITIONAL_METADATA>\ntime\n</ADDITIONAL_METADATA>",
      ),
    ).toBe("Build Phase 1 bridge");

    const userStep = parseTranscriptLine(
      JSON.stringify({
        step_index: 0,
        source: "USER_EXPLICIT",
        type: "USER_INPUT",
        status: "DONE",
        created_at: "2026-12-08T15:36:01Z",
        content: "<USER_REQUEST>\nHello Pocket Agy\n</USER_REQUEST>\n<EXTRA>x</EXTRA>",
      }),
    );
    expect(userStep).toEqual({
      stepIndex: 0,
      role: "user",
      type: "USER_INPUT",
      status: "DONE",
      createdAt: "2026-12-08T15:36:01Z",
      model: null,
      content: "Hello Pocket Agy",
      thinking: null,
      toolCalls: [],
    });

    const assistantStep = parseTranscriptLine(
      JSON.stringify({
        step_index: 1,
        source: "MODEL",
        type: "PLANNER_RESPONSE",
        status: "DONE",
        created_at: "2026-12-08T15:36:05Z",
        model: "sample-model-id",
        thinking: "Checking files",
        content: "Reading config",
        tool_calls: [
          {
            name: "read_file",
            args: { Path: "\"C:\\\\repo\\\\bridge\\\\src\\\\config.ts\"" },
          },
        ],
      }),
    );
    expect(assistantStep).toMatchObject({
      stepIndex: 1,
      role: "assistant",
      type: "PLANNER_RESPONSE",
      status: "DONE",
      model: "sample-model-id",
      thinking: "Checking files",
      content: "Reading config",
    });
    expect(assistantStep?.toolCalls).toEqual([
      {
        id: null,
        name: "read_file",
        summary: null,
        argsJson: JSON.stringify({
          Path: "\"C:\\\\repo\\\\bridge\\\\src\\\\config.ts\"",
        }),
        outputPreview: null,
        status: "done",
      },
    ]);

    const toolStep = parseTranscriptLine(
      JSON.stringify({
        step_index: 2,
        source: "MODEL",
        type: "GENERIC",
        status: "DONE",
        created_at: "2026-12-08T15:36:06Z",
        content: "File contents...",
      }),
    );
    expect(toolStep?.role).toBe("tool");

    const systemStep = parseTranscriptLine(
      JSON.stringify({
        step_index: 3,
        source: "SYSTEM",
        type: "SYSTEM_MESSAGE",
        status: "DONE",
        created_at: "2026-12-08T15:36:07Z",
        content: "System notice",
      }),
    );
    expect(systemStep?.role).toBe("system");

    expect(parseTranscriptLine("")).toBeNull();
    expect(parseTranscriptLine("{not valid json")).toBeNull();
  });

  it("filters transcript steps with afterStepIndex cursor and detects awaiting desktop input", async () => {
    const brainDir = await fs.mkdtemp(path.join(os.tmpdir(), "agy-brain-"));
    tempDirs.push(brainDir);

    const convId = "conv-123";
    expect(await readTranscript(brainDir, convId)).toEqual([]);

    const logsDir = path.join(brainDir, convId, ".system_generated", "logs");
    await fs.mkdir(logsDir, { recursive: true });
    await fs.writeFile(
      path.join(logsDir, "transcript.jsonl"),
      [
        JSON.stringify({
          step_index: 0,
          source: "USER_EXPLICIT",
          type: "USER_INPUT",
          status: "DONE",
          created_at: "2026-12-08T15:36:01Z",
          content: "<USER_REQUEST>\nStart\n</USER_REQUEST>",
        }),
        "malformed-line",
        JSON.stringify({
          step_index: 1,
          source: "MODEL",
          type: "PLANNER_RESPONSE",
          status: "RUNNING",
          created_at: "2026-12-08T15:36:02Z",
          tool_calls: [{ name: "ask_question", args: { questions: [] } }],
        }),
      ].join("\n") + "\n",
      "utf8",
    );

    const allSteps = await readTranscript(brainDir, convId);
    expect(allSteps.map((s) => s.stepIndex)).toEqual([0, 1]);
    expect(detectAwaitingDesktopInput(allSteps)).toBe(true);

    const afterZero = await readTranscript(brainDir, convId, 0);
    expect(afterZero.map((s) => s.stepIndex)).toEqual([1]);

    expect(
      detectAwaitingDesktopInput([
        {
          ...allSteps[1]!,
          status: "DONE",
          toolCalls: [
            {
              id: null,
              name: "ask_question",
              summary: null,
              argsJson: null,
              outputPreview: null,
              status: "done",
            },
          ],
        },
      ]),
    ).toBe(false);

    expect(
      detectAwaitingDesktopInput([
        {
          ...allSteps[0]!,
          status: "AWAITING_USER",
        },
      ]),
    ).toBe(true);
  });

  it("streams appended transcript lines via TranscriptWatcher and stops cleanly", async () => {
    const brainDir = await fs.mkdtemp(path.join(os.tmpdir(), "agy-watch-"));
    tempDirs.push(brainDir);

    const convId = "conv-live";
    const logsDir = path.join(brainDir, convId, ".system_generated", "logs");
    const transcriptFile = path.join(logsDir, "transcript.jsonl");
    await fs.mkdir(logsDir, { recursive: true });
    await fs.writeFile(
      transcriptFile,
      JSON.stringify({
        step_index: 0,
        source: "USER_EXPLICIT",
        type: "USER_INPUT",
        status: "DONE",
        created_at: "2026-12-08T15:36:01Z",
        content: "<USER_REQUEST>\nInitial\n</USER_REQUEST>",
      }) + "\n",
      "utf8",
    );

    const received: TranscriptStep[] = [];
    const watcher = new TranscriptWatcher({
      brainDir,
      conversationId: convId,
      afterStepIndex: 0,
      pollIntervalMs: 50,
      onStep: (step) => received.push(step),
    });
    watchers.push(watcher);
    watcher.start();

    const line1 = JSON.stringify({
      step_index: 1,
      source: "MODEL",
      type: "PLANNER_RESPONSE",
      status: "DONE",
      created_at: "2026-12-08T15:36:05Z",
      content: "Step one",
    });

    // Simulate a partial line write followed by completion
    await fs.appendFile(transcriptFile, line1.slice(0, 20), "utf8");
    await new Promise((resolve) => setTimeout(resolve, 75));
    expect(received).toHaveLength(0);

    await fs.appendFile(transcriptFile, line1.slice(20) + "\n", "utf8");
    await waitFor(() => received.length === 1);
    expect(received[0]?.stepIndex).toBe(1);
    expect(received[0]?.content).toBe("Step one");

    watcher.stop();

    await fs.appendFile(
      transcriptFile,
      JSON.stringify({
        step_index: 2,
        source: "MODEL",
        type: "PLANNER_RESPONSE",
        status: "DONE",
        created_at: "2026-12-08T15:36:09Z",
        content: "After stop",
      }) + "\n",
      "utf8",
    );
    await new Promise((resolve) => setTimeout(resolve, 100));
    expect(received).toHaveLength(1);
  });

  it("lists artifacts safely excluding .system_generated, dotfiles, and scratch while extracting overview", async () => {
    const brainDir = await fs.mkdtemp(path.join(os.tmpdir(), "agy-art-"));
    tempDirs.push(brainDir);

    const convId = "conv-art";
    const convDir = path.join(brainDir, convId);
    await fs.mkdir(path.join(convDir, ".system_generated", "logs"), {
      recursive: true,
    });
    await fs.mkdir(path.join(convDir, ".user_uploaded"), { recursive: true });
    await fs.mkdir(path.join(convDir, "scratch"), { recursive: true });
    await fs.mkdir(path.join(convDir, "images"), { recursive: true });

    await fs.writeFile(
      path.join(convDir, ".system_generated", "logs", "transcript.jsonl"),
      "{}\n",
      "utf8",
    );
    await fs.writeFile(
      path.join(convDir, ".user_uploaded", "secret.png"),
      "x",
      "utf8",
    );
    await fs.writeFile(path.join(convDir, ".hidden"), "secret", "utf8");
    await fs.writeFile(path.join(convDir, "scratch", "temp.md"), "tmp", "utf8");
    await fs.writeFile(path.join(convDir, "plan.md"), "# Plan\n", "utf8");
    await fs.writeFile(
      path.join(convDir, "images", "preview.png"),
      Buffer.from([0x89, 0x50, 0x4e, 0x47]),
    );
    await fs.writeFile(path.join(convDir, "data.bin"), Buffer.from([1, 2, 3]));

    const steps: TranscriptStep[] = [
      {
        stepIndex: 1,
        role: "assistant",
        type: "PLANNER_RESPONSE",
        status: "DONE",
        createdAt: "2026-12-08T15:36:05Z",
        model: null,
        content: null,
        thinking: null,
        toolCalls: [
          {
            id: null,
            name: "write_file",
            summary: null,
            argsJson: JSON.stringify({ Path: "\"bridge/src/a.ts\"" }),
            outputPreview: null,
            status: "done",
          },
          {
            id: null,
            name: "edit_file",
            summary: null,
            argsJson: JSON.stringify({ Path: "bridge/src/a.ts" }),
            outputPreview: null,
            status: "done",
          },
          {
            id: null,
            name: "edit_file",
            summary: null,
            argsJson: JSON.stringify({ Path: "bridge/src/b.ts" }),
            outputPreview: null,
            status: "done",
          },
          {
            id: "sub-1",
            name: "invoke_subagent",
            summary: null,
            argsJson: JSON.stringify({
              TypeName: "research",
              Role: "Codebase Researcher",
            }),
            outputPreview: null,
            status: "running",
          },
        ],
      },
    ];

    const overview = await listConversationOverview(brainDir, convId, steps);
    expect(overview.conversationId).toBe(convId);
    expect(overview.artifacts.map((a) => [a.path, a.mimeType])).toEqual([
      ["data.bin", "application/octet-stream"],
      ["images/preview.png", "image/png"],
      ["plan.md", "text/markdown"],
    ]);
    expect(overview.modifiedFiles).toEqual([
      "bridge/src/a.ts",
      "bridge/src/b.ts",
    ]);
    expect(overview.subagents).toEqual([
      expect.objectContaining({
        id: "sub-1",
        role: "Codebase Researcher",
        typeName: "research",
        status: "running",
        source: "tool_call",
      }),
    ]);

    const readPlan = await readArtifactFile(brainDir, convId, "plan.md");
    expect(readPlan.mimeType).toBe("text/markdown");
    expect(readPlan.content.toString("utf8")).toBe("# Plan\n");

    const readPng = await readArtifactFile(brainDir, convId, "images/preview.png");
    expect(readPng.mimeType).toBe("image/png");
    expect(readPng.sizeBytes).toBe(4);
  });

  it("rejects path traversal and hidden/scratch artifact access", async () => {
    const brainDir = await fs.mkdtemp(path.join(os.tmpdir(), "agy-sec-"));
    tempDirs.push(brainDir);

    const convId = "conv-sec";
    await fs.mkdir(path.join(brainDir, convId, ".system_generated", "logs"), {
      recursive: true,
    });
    await fs.mkdir(path.join(brainDir, convId, "scratch"), { recursive: true });
    await fs.writeFile(
      path.join(brainDir, convId, ".system_generated", "logs", "transcript.jsonl"),
      "{}\n",
      "utf8",
    );
    await fs.writeFile(
      path.join(brainDir, convId, "scratch", "notes.md"),
      "hidden",
      "utf8",
    );

    await expect(listConversationOverview(brainDir, "../other")).rejects.toThrow();
    await expect(listConversationOverview(brainDir, "a/b")).rejects.toThrow();
    await expect(readTranscript(brainDir, "a\\b")).rejects.toThrow();

    for (const invalidId of [".", " ", "../other", "a b", "", " conv-sec "]) {
      await expect(readTranscript(brainDir, invalidId)).rejects.toThrow(
        /Invalid conversationId/,
      );
      await expect(listConversationOverview(brainDir, invalidId)).rejects.toThrow(
        /Invalid conversationId/,
      );
      await expect(
        readArtifactFile(brainDir, invalidId, "plan.md"),
      ).rejects.toThrow(/Invalid conversationId/);
    }

    await expect(readArtifactFile(brainDir, convId, "../secret.txt")).rejects.toThrow();
    await expect(readArtifactFile(brainDir, convId, "images/../../secret.txt")).rejects.toThrow();
    await expect(readArtifactFile(brainDir, convId, ".system_generated/logs/transcript.jsonl")).rejects.toThrow();
    await expect(readArtifactFile(brainDir, convId, "scratch/notes.md")).rejects.toThrow();
    await expect(readArtifactFile(brainDir, convId, "/etc/passwd")).rejects.toThrow();
    await expect(readArtifactFile(brainDir, convId, "C:\\Windows\\win.ini")).rejects.toThrow();
  });

  it("folds sequential tool-result steps into parent toolCalls and excludes .metadata.json artifacts", async () => {
    const folded = foldToolResultSteps([
      {
        stepIndex: 10,
        role: "assistant",
        type: "PLANNER_RESPONSE",
        status: "DONE",
        createdAt: "2026-12-11T02:52:35Z",
        model: "gemini-4-neon-xhigh",
        content: null,
        thinking: null,
        toolCalls: [
          { id: null, name: "read_file", summary: "Read File", argsJson: "{}", outputPreview: null, status: "done" },
          { id: null, name: "run_command", summary: "Run tests", argsJson: "{}", outputPreview: null, status: "done" },
        ],
      },
      {
        stepIndex: 11,
        role: "tool",
        type: "GENERIC",
        status: "DONE",
        createdAt: "2026-12-11T02:52:36Z",
        model: null,
        content: "Created At: 2026-12-11T02:52:36+07:00\nCompleted At: 2026-12-11T02:52:36+07:00\nShowing lines 1-4 of 4",
        thinking: null,
        toolCalls: [],
      },
      {
        stepIndex: 12,
        role: "tool",
        type: "GENERIC",
        status: "DONE",
        createdAt: "2026-12-11T02:52:37Z",
        model: null,
        content: "Created At: 2026-12-11T02:52:36+07:00\nCompleted At: 2026-12-11T02:52:37+07:00\nCommand exited with code 1.\nBoom",
        thinking: null,
        toolCalls: [],
      },
      {
        stepIndex: 13,
        role: "tool",
        type: "GENERIC",
        status: "DONE",
        createdAt: "2026-12-11T02:52:38Z",
        model: null,
        content: "Created At: 2026-12-11T02:52:38+07:00\nCompleted At: 2026-12-11T02:52:38+07:00\nOK",
        thinking: null,
        toolCalls: [],
      },
    ]);

    expect(folded).toHaveLength(1);
    expect(folded[0]?.toolCalls[0]?.outputPreview).toBe("Showing lines 1-4 of 4");
    expect(folded[0]?.toolCalls[0]?.status).toBe("done");
    expect(folded[0]?.toolCalls[1]?.outputPreview).toBe("Command exited with code 1.\nBoom");
    expect(folded[0]?.toolCalls[1]?.status).toBe("error");

    const brainDir = await fs.mkdtemp(path.join(os.tmpdir(), "agy-meta-"));
    tempDirs.push(brainDir);
    const convId = "conv-meta";
    await fs.mkdir(path.join(brainDir, convId), { recursive: true });
    await fs.writeFile(path.join(brainDir, convId, "audit_report.md"), "# Report\n", "utf8");
    await fs.writeFile(
      path.join(brainDir, convId, "audit_report.md.metadata.json"),
      JSON.stringify({ summary: "Report" }),
      "utf8",
    );

    const overview = await listConversationOverview(brainDir, convId);
    expect(overview.artifacts.map((a) => a.name)).toEqual(["audit_report.md"]);
  });

  it("hydrates truncated assistant/user content from transcript_full.jsonl without expanding huge tool outputs", async () => {
    const brainDir = await fs.mkdtemp(path.join(os.tmpdir(), "agy-hydrate-"));
    tempDirs.push(brainDir);

    const convId = "conv-hydrate";
    const logsDir = path.join(brainDir, convId, ".system_generated", "logs");
    await fs.mkdir(logsDir, { recursive: true });

    const fullAssistantReply = [
      "### 1. Proposed Workspace Structure",
      "",
      "```text",
      "Akagi/",
      "├── AGENTS.md",
      "└── memory/",
      "```",
      "",
      "---",
      "",
      "### 4. Memory Lifecycle",
      "1. **Always-On Wake-Up**",
    ].join("\n");

    const truncatedAssistantReply = [
      "### 1. Proposed Workspace Structure",
      "",
      "```text",
      "Akagi/",
      "<truncated 5460 bytes>",
      "---",
      "### 4. Memory Lifecycle",
    ].join("\n");

    const compactLines = [
      JSON.stringify({
        step_index: 0,
        source: "USER_EXPLICIT",
        type: "USER_INPUT",
        status: "DONE",
        created_at: "2026-12-12T17:44:00Z",
        content: "<USER_REQUEST>\nScaffold Akagi\n</USER_REQUEST>",
      }),
      JSON.stringify({
        step_index: 1,
        source: "MODEL",
        type: "GENERIC",
        status: "DONE",
        created_at: "2026-12-12T17:44:10Z",
        content: "Created At: 2026-12-12T17:44:10Z\n<truncated 99000 bytes>\ntail",
        truncated_fields: ["content"],
      }),
      JSON.stringify({
        step_index: 2,
        source: "MODEL",
        type: "PLANNER_RESPONSE",
        status: "DONE",
        created_at: "2026-12-12T17:44:33Z",
        content: truncatedAssistantReply,
        thinking: "short <truncated 1200 bytes>",
        truncated_fields: ["content", "thinking"],
      }),
    ].join("\n") + "\n";

    const fullLines = [
      JSON.stringify({
        step_index: 0,
        source: "USER_EXPLICIT",
        type: "USER_INPUT",
        status: "DONE",
        created_at: "2026-12-12T17:44:00Z",
        content: "<USER_REQUEST>\nScaffold Akagi\n</USER_REQUEST>",
      }),
      JSON.stringify({
        step_index: 1,
        source: "MODEL",
        type: "GENERIC",
        status: "DONE",
        created_at: "2026-12-12T17:44:10Z",
        content: "Created At: 2026-12-12T17:44:10Z\n" + "X".repeat(50_000),
      }),
      JSON.stringify({
        step_index: 2,
        source: "MODEL",
        type: "PLANNER_RESPONSE",
        status: "DONE",
        created_at: "2026-12-12T17:44:33Z",
        content: fullAssistantReply,
        thinking: "Complete untruncated reasoning chain.",
      }),
    ].join("\n") + "\n";

    await fs.writeFile(path.join(logsDir, "transcript.jsonl"), compactLines, "utf8");
    await fs.writeFile(path.join(logsDir, "transcript_full.jsonl"), fullLines, "utf8");

    // 1. TranscriptStore hydrates assistant content + thinking, keeps tool compact
    const store = new TranscriptStore();
    const snapshot = await store.readSnapshot(brainDir, convId);
    const assistantStep = snapshot.steps.find((s) => s.stepIndex === 2);
    const toolStep = snapshot.steps.find((s) => s.stepIndex === 1);
    expect(assistantStep?.content).toBe(fullAssistantReply);
    expect(assistantStep?.thinking).toBe("Complete untruncated reasoning chain.");
    expect(toolStep?.content).toContain("<truncated 99000 bytes>");

    // 2. readTranscript() also hydrates truncated assistant replies
    const direct = await readTranscript(brainDir, convId);
    expect(direct.find((s) => s.stepIndex === 2)?.content).toBe(fullAssistantReply);

    // 3. TranscriptWatcher hydrates newly appended truncated replies even if full file flushes shortly after
    const received: TranscriptStep[] = [];
    const watcher = new TranscriptWatcher({
      brainDir,
      conversationId: convId,
      afterStepIndex: 2,
      initialByteOffset: snapshot.byteOffset,
      initialFileIno: snapshot.fileIno,
      initialStepSignatures: snapshot.stepSignatures,
      pollIntervalMs: 40,
      onStep: (step) => received.push(step),
    });
    watchers.push(watcher);
    watcher.start();

    await fs.appendFile(
      path.join(logsDir, "transcript.jsonl"),
      JSON.stringify({
        step_index: 3,
        source: "MODEL",
        type: "PLANNER_RESPONSE",
        status: "DONE",
        created_at: "2026-12-12T17:45:00Z",
        content: "```text\npart\n<truncated 500 bytes>",
        truncated_fields: ["content"],
      }) + "\n",
      "utf8",
    );

    await new Promise((resolve) => setTimeout(resolve, 60));

    await fs.appendFile(
      path.join(logsDir, "transcript_full.jsonl"),
      JSON.stringify({
        step_index: 3,
        source: "MODEL",
        type: "PLANNER_RESPONSE",
        status: "DONE",
        created_at: "2026-12-12T17:45:00Z",
        content: "```text\npart\ncomplete\n```\n\n### Done",
      }) + "\n",
      "utf8",
    );

    await waitFor(() => received.some((s) => s.stepIndex === 3 && s.content?.includes("### Done")));
    const finalEmitted = received.filter((s) => s.stepIndex === 3).at(-1);
    expect(finalEmitted?.content).toBe("```text\npart\ncomplete\n```\n\n### Done");
  });
});
