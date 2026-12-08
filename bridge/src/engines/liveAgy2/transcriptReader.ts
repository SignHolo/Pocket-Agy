import fsSync from "node:fs";
import fs from "node:fs/promises";
import path from "node:path";
import { StringDecoder } from "node:string_decoder";

export type TranscriptRole = "user" | "assistant" | "tool" | "system";
export type ToolCallStatus = "running" | "done" | "error";

export interface ToolCallItem {
  readonly id: string | null;
  readonly name: string;
  readonly summary: string | null;
  readonly argsJson: string | null;
  readonly outputPreview: string | null;
  readonly status: ToolCallStatus;
}

export interface TranscriptStep {
  readonly stepIndex: number;
  readonly role: TranscriptRole;
  readonly type: string;
  readonly status: string;
  readonly createdAt: string;
  readonly model: string | null;
  readonly content: string | null;
  readonly thinking: string | null;
  readonly toolCalls: readonly ToolCallItem[];
}

interface RawToolCall {
  id?: unknown;
  name?: unknown;
  summary?: unknown;
  args?: unknown;
  argsJson?: unknown;
  outputPreview?: unknown;
  output_preview?: unknown;
  status?: unknown;
}

interface RawTranscriptLine {
  step_index?: unknown;
  stepIndex?: unknown;
  source?: unknown;
  type?: unknown;
  status?: unknown;
  created_at?: unknown;
  createdAt?: unknown;
  model?: unknown;
  content?: unknown;
  thinking?: unknown;
  tool_calls?: unknown;
  toolCalls?: unknown;
  role?: unknown;
}

export function assertSafeConversationId(
  conversationId: string,
  brainDir?: string,
): void {
  if (
    !conversationId ||
    conversationId === "." ||
    conversationId === ".." ||
    /\s/.test(conversationId) ||
    conversationId.includes("/") ||
    conversationId.includes("\\") ||
    conversationId.includes("..") ||
    conversationId.includes("\0") ||
    conversationId.includes(":") ||
    path.basename(conversationId) !== conversationId ||
    !/^[A-Za-z0-9._-]+$/.test(conversationId)
  ) {
    throw new Error(`Invalid conversationId: ${conversationId}`);
  }

  if (brainDir !== undefined) {
    const resolvedBrainDir = path.resolve(brainDir);
    const resolvedConvDir = path.resolve(resolvedBrainDir, conversationId);
    const rel = path.relative(resolvedBrainDir, resolvedConvDir);
    if (
      !rel ||
      rel === "." ||
      rel.startsWith("..") ||
      path.isAbsolute(rel) ||
      resolvedConvDir === resolvedBrainDir ||
      rel !== conversationId
    ) {
      throw new Error(`Invalid conversationId: ${conversationId}`);
    }
  }
}

function unwrapMaybeJsonString(value: unknown): string | null {
  if (typeof value !== "string") {
    return null;
  }
  const trimmed = value.trim();
  if (trimmed.startsWith('"') && trimmed.endsWith('"') && trimmed.length >= 2) {
    try {
      const parsed: unknown = JSON.parse(trimmed);
      if (typeof parsed === "string") {
        return parsed;
      }
    } catch {
      // Keep original string if not valid JSON string literal
    }
  }
  return value;
}

/**
 * Extracts the trimmed user request from Antigravity `<USER_REQUEST>...</USER_REQUEST>` wrappers.
 */
export function extractCleanUserText(content: string): string {
  const match = /<USER_REQUEST>\s*([\s\S]*?)\s*<\/USER_REQUEST>/i.exec(content);
  if (match && match[1] !== undefined) {
    return match[1].trim();
  }
  const openTagIdx = content.indexOf("<USER_REQUEST>");
  if (openTagIdx !== -1) {
    return content.slice(openTagIdx + "<USER_REQUEST>".length).trim();
  }
  return content.trim();
}

function mapRole(
  source: string,
  type: string,
  explicitRole: unknown,
): TranscriptRole {
  if (
    explicitRole === "user" ||
    explicitRole === "assistant" ||
    explicitRole === "tool" ||
    explicitRole === "system"
  ) {
    return explicitRole;
  }

  const upperSource = source.toUpperCase();
  const upperType = type.toUpperCase();

  if (
    upperSource === "USER_EXPLICIT" ||
    upperSource === "USER" ||
    upperType === "USER_INPUT"
  ) {
    return "user";
  }

  if (upperType === "PLANNER_RESPONSE" || upperType === "ASSISTANT_MESSAGE") {
    return "assistant";
  }

  if (
    upperSource === "TOOL" ||
    upperType === "TOOL_RESULT" ||
    upperType === "TOOL_OUTPUT" ||
    upperType.includes("TOOL") ||
    (upperType === "GENERIC" && (upperSource === "MODEL" || upperSource === ""))
  ) {
    return "tool";
  }

  return "system";
}

function normalizeToolStatus(
  rawCallStatus: unknown,
  stepStatus: string,
): ToolCallStatus {
  const candidate = (
    typeof rawCallStatus === "string" ? rawCallStatus : stepStatus
  ).toUpperCase();

  if (
    candidate === "RUNNING" ||
    candidate === "PENDING" ||
    candidate === "IN_PROGRESS"
  ) {
    return "running";
  }
  if (candidate === "ERROR" || candidate === "FAILED") {
    return "error";
  }
  return "done";
}

function parseToolCalls(
  rawToolCalls: unknown,
  stepStatus: string,
): ToolCallItem[] {
  if (!Array.isArray(rawToolCalls)) {
    return [];
  }

  const items: ToolCallItem[] = [];
  for (const entry of rawToolCalls) {
    if (!entry || typeof entry !== "object") {
      continue;
    }
    const raw = entry as RawToolCall;
    if (typeof raw.name !== "string" || raw.name.length === 0) {
      continue;
    }

    let argsJson: string | null = null;
    if (typeof raw.argsJson === "string") {
      argsJson = raw.argsJson;
    } else if (raw.args !== undefined && raw.args !== null) {
      argsJson =
        typeof raw.args === "string" ? raw.args : JSON.stringify(raw.args);
    }

    let summary: string | null = unwrapMaybeJsonString(raw.summary);
    if (
      summary === null &&
      raw.args &&
      typeof raw.args === "object" &&
      "toolSummary" in raw.args
    ) {
      summary = unwrapMaybeJsonString(
        (raw.args as Record<string, unknown>).toolSummary,
      );
    }

    const outputPreview =
      typeof raw.outputPreview === "string"
        ? raw.outputPreview
        : typeof raw.output_preview === "string"
          ? raw.output_preview
          : null;

    items.push({
      id: typeof raw.id === "string" ? raw.id : null,
      name: raw.name,
      summary,
      argsJson,
      outputPreview,
      status: normalizeToolStatus(raw.status, stepStatus),
    });
  }

  return items;
}

/**
 * Parses a single JSONL line from Antigravity 2.0 `transcript.jsonl`.
 * Returns `null` on blank or malformed lines.
 */
export function parseTranscriptLine(line: string): TranscriptStep | null {
  const trimmed = line.trim();
  if (!trimmed) {
    return null;
  }

  let raw: RawTranscriptLine;
  try {
    const parsed: unknown = JSON.parse(trimmed);
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
      return null;
    }
    raw = parsed as RawTranscriptLine;
  } catch {
    return null;
  }

  const stepIndexValue =
    typeof raw.step_index === "number"
      ? raw.step_index
      : typeof raw.stepIndex === "number"
        ? raw.stepIndex
        : null;
  if (stepIndexValue === null || !Number.isInteger(stepIndexValue)) {
    return null;
  }

  const source = typeof raw.source === "string" ? raw.source : "";
  const type = typeof raw.type === "string" ? raw.type : "GENERIC";
  const status = typeof raw.status === "string" ? raw.status : "DONE";
  const createdAt =
    typeof raw.created_at === "string"
      ? raw.created_at
      : typeof raw.createdAt === "string"
        ? raw.createdAt
        : new Date(0).toISOString();

  const role = mapRole(source, type, raw.role);
  const rawContent = typeof raw.content === "string" ? raw.content : null;
  const content =
    rawContent === null
      ? null
      : role === "user"
        ? extractCleanUserText(rawContent)
        : rawContent;

  const model = typeof raw.model === "string" ? raw.model : null;
  const thinking = typeof raw.thinking === "string" ? raw.thinking : null;
  const toolCalls = parseToolCalls(raw.tool_calls ?? raw.toolCalls, status);

  return {
    stepIndex: stepIndexValue,
    role,
    type,
    status,
    createdAt,
    model,
    content,
    thinking,
    toolCalls,
  };
}

export function getTranscriptPath(
  brainDir: string,
  conversationId: string,
): string {
  assertSafeConversationId(conversationId, brainDir);
  return path.join(
    path.resolve(brainDir),
    conversationId,
    ".system_generated",
    "logs",
    "transcript.jsonl",
  );
}

/**
 * Reads and filters transcript steps from `<brainDir>/<conversationId>/.system_generated/logs/transcript.jsonl`.
 */
export async function readTranscript(
  brainDir: string,
  conversationId: string,
  afterStepIndex = -1,
): Promise<TranscriptStep[]> {
  const filePath = getTranscriptPath(brainDir, conversationId);
  let rawText: string;
  try {
    rawText = await fs.readFile(filePath, "utf8");
  } catch (err) {
    if ((err as NodeJS.ErrnoException).code === "ENOENT") {
      return [];
    }
    throw err;
  }

  const steps: TranscriptStep[] = [];
  for (const line of rawText.split(/\r?\n/)) {
    const parsed = parseTranscriptLine(line);
    if (parsed && parsed.stepIndex > afterStepIndex) {
      steps.push(parsed);
    }
  }

  steps.sort((a, b) => a.stepIndex - b.stepIndex);
  return steps;
}

/**
 * Returns true if the latest step indicates Antigravity Desktop is awaiting user input
 * (either via a pending `ask_question` tool call or a waiting step status).
 */
export function detectAwaitingDesktopInput(
  steps: readonly TranscriptStep[],
): boolean {
  const first = steps[0];
  if (!first) {
    return false;
  }

  let latest = first;
  for (let i = 1; i < steps.length; i += 1) {
    const candidate = steps[i];
    if (candidate && candidate.stepIndex >= latest.stepIndex) {
      latest = candidate;
    }
  }

  const upperStatus = latest.status.toUpperCase();
  if (
    upperStatus.includes("WAITING") ||
    upperStatus === "AWAITING_INPUT" ||
    upperStatus === "AWAITING_USER" ||
    upperStatus === "PENDING_INPUT"
  ) {
    return true;
  }

  return latest.toolCalls.some(
    (tc) => tc.name === "ask_question" && tc.status === "running",
  );
}

export interface TranscriptWatcherOptions {
  readonly brainDir: string;
  readonly conversationId: string;
  readonly afterStepIndex?: number;
  readonly pollIntervalMs?: number;
  readonly onStep: (step: TranscriptStep) => void;
  readonly onError?: (error: unknown) => void;
}

/**
 * Tails `transcript.jsonl` incrementally using byte-offset reads, `fs.watch`,
 * and a configurable polling interval fallback.
 */
export class TranscriptWatcher {
  private readonly filePath: string;
  private readonly logsDir: string;
  private readonly pollIntervalMs: number;
  private readonly onStep: (step: TranscriptStep) => void;
  private readonly onError: ((error: unknown) => void) | undefined;

  private lastEmittedStepIndex: number;
  private byteOffset = 0;
  private partialLine = "";
  private decoder = new StringDecoder("utf8");
  private watcher: fsSync.FSWatcher | null = null;
  private pollTimer: NodeJS.Timeout | null = null;
  private started = false;
  private stopped = false;
  private reading = false;
  private pendingRead = false;

  public constructor(options: TranscriptWatcherOptions) {
    this.filePath = getTranscriptPath(options.brainDir, options.conversationId);
    this.logsDir = path.dirname(this.filePath);
    this.pollIntervalMs = options.pollIntervalMs ?? 1000;
    this.lastEmittedStepIndex = options.afterStepIndex ?? -1;
    this.onStep = options.onStep;
    this.onError = options.onError;
  }

  public start(): void {
    if (this.started) {
      return;
    }
    this.started = true;
    this.stopped = false;

    this.ensureWatcher();
    this.pollTimer = setInterval(() => {
      void this.readNewBytes();
    }, this.pollIntervalMs);

    void this.readNewBytes();
  }

  public stop(): void {
    this.stopped = true;
    if (this.pollTimer !== null) {
      clearInterval(this.pollTimer);
      this.pollTimer = null;
    }
    if (this.watcher !== null) {
      this.watcher.close();
      this.watcher = null;
    }
  }

  private ensureWatcher(): void {
    if (this.stopped || this.watcher !== null) {
      return;
    }
    if (!fsSync.existsSync(this.logsDir)) {
      return;
    }
    try {
      this.watcher = fsSync.watch(
        this.logsDir,
        { persistent: false },
        (_eventType, filename) => {
          if (
            filename === null ||
            filename === undefined ||
            filename === "transcript.jsonl"
          ) {
            void this.readNewBytes();
          }
        },
      );
      this.watcher.on("error", () => {
        if (this.watcher !== null) {
          this.watcher.close();
          this.watcher = null;
        }
      });
    } catch {
      // Polling fallback handles transient directory states
    }
  }

  private async readNewBytes(): Promise<void> {
    if (this.stopped) {
      return;
    }
    if (this.reading) {
      this.pendingRead = true;
      return;
    }

    this.reading = true;
    try {
      this.ensureWatcher();

      let stats: fsSync.Stats;
      try {
        stats = await fs.stat(this.filePath);
      } catch (err) {
        if ((err as NodeJS.ErrnoException).code === "ENOENT") {
          return;
        }
        throw err;
      }

      if (stats.size < this.byteOffset) {
        this.byteOffset = 0;
        this.partialLine = "";
        this.decoder = new StringDecoder("utf8");
      }

      if (stats.size === this.byteOffset) {
        return;
      }

      const bytesToRead = stats.size - this.byteOffset;
      const buffer = Buffer.allocUnsafe(bytesToRead);
      const handle = await fs.open(this.filePath, "r");
      let totalRead = 0;
      try {
        while (totalRead < bytesToRead) {
          const { bytesRead } = await handle.read(
            buffer,
            totalRead,
            bytesToRead - totalRead,
            this.byteOffset + totalRead,
          );
          if (bytesRead === 0) {
            break;
          }
          totalRead += bytesRead;
        }
      } finally {
        await handle.close();
      }

      if (totalRead === 0) {
        return;
      }

      this.byteOffset += totalRead;
      const chunk = this.decoder.write(buffer.subarray(0, totalRead));
      const combined = this.partialLine + chunk;
      const lines = combined.split(/\r?\n/);

      // Hold the trailing segment unless it already forms a complete JSON line.
      const trailing = lines.pop() ?? "";
      if (trailing.trim().length > 0) {
        const trailingStep = parseTranscriptLine(trailing);
        if (trailingStep !== null) {
          this.partialLine = "";
          lines.push(trailing);
        } else {
          this.partialLine = trailing;
        }
      } else {
        this.partialLine = "";
      }

      for (const line of lines) {
        if (this.stopped) {
          break;
        }
        const step = parseTranscriptLine(line);
        if (step && step.stepIndex > this.lastEmittedStepIndex) {
          this.lastEmittedStepIndex = step.stepIndex;
          this.onStep(step);
        }
      }
    } catch (err) {
      if (!this.stopped) {
        this.onError?.(err);
      }
    } finally {
      this.reading = false;
      if (this.pendingRead && !this.stopped) {
        this.pendingRead = false;
        void this.readNewBytes();
      }
    }
  }
}
