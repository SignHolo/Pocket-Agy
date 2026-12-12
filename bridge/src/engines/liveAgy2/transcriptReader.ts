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

export interface ReadTranscriptPageOptions {
  readonly afterStepIndex?: number | undefined;
  readonly beforeStepIndex?: number | undefined;
  readonly limit?: number | undefined;
}

export interface TranscriptSnapshot {
  readonly steps: TranscriptStep[];
  readonly hasMore: boolean;
  readonly byteOffset: number;
  readonly fileIno: number | null;
  readonly size: number;
  readonly mtimeMs: number;
  readonly etag: string;
  readonly stepSignatures: Map<number, string>;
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

const READ_CHUNK_BYTES = 64 * 1024;
const MAX_CACHE_ENTRIES = 32;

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

export function computeStepSignature(step: TranscriptStep): string {
  const toolSig = step.toolCalls
    .map(
      (tc) =>
        `${tc.id ?? ""}:${tc.name}:${tc.status}:${tc.summary ?? ""}:${tc.outputPreview?.length ?? 0}`,
    )
    .join("|");
  return `${step.status}:${step.content?.length ?? -1}:${step.thinking?.length ?? -1}:${step.content?.slice(-24) ?? ""}:${toolSig}`;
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

interface CachedTranscriptEntry {
  readonly filePath: string;
  byteOffset: number;
  fileIno: number | null;
  mtimeMs: number;
  size: number;
  partialLine: string;
  decoder: StringDecoder;
  stepsByIndex: Map<number, TranscriptStep>;
  stepSignatures: Map<number, string>;
  sortedStepsCache: TranscriptStep[] | null;
}

/**
 * Shared incremental byte-offset cache for `transcript.jsonl` files across REST, Artifacts,
 * and StreamHub. Eliminates redundant 2x-4x full-file reads and JSON parses per open.
 */
export class TranscriptStore {
  private readonly entries = new Map<string, CachedTranscriptEntry>();

  public async readSnapshot(
    brainDir: string,
    conversationId: string,
    options: ReadTranscriptPageOptions = {},
  ): Promise<TranscriptSnapshot> {
    const filePath = getTranscriptPath(brainDir, conversationId);
    const cacheKey = filePath;

    let stats: fsSync.Stats;
    try {
      stats = await fs.stat(filePath);
    } catch (err) {
      if ((err as NodeJS.ErrnoException).code === "ENOENT") {
        this.entries.delete(cacheKey);
        return {
          steps: [],
          hasMore: false,
          byteOffset: 0,
          fileIno: null,
          size: 0,
          mtimeMs: 0,
          etag: 'W/"empty"',
          stepSignatures: new Map(),
        };
      }
      throw err;
    }

    let entry = this.entries.get(cacheKey);
    const inoChanged =
      entry !== undefined && entry.fileIno !== null && stats.ino !== entry.fileIno;
    const truncated = entry !== undefined && stats.size < entry.byteOffset;

    if (!entry || inoChanged || truncated) {
      entry = {
        filePath,
        byteOffset: 0,
        fileIno: stats.ino,
        mtimeMs: stats.mtimeMs,
        size: 0,
        partialLine: "",
        decoder: new StringDecoder("utf8"),
        stepsByIndex: new Map(),
        stepSignatures: new Map(),
        sortedStepsCache: null,
      };
      this.touchEntry(cacheKey, entry);
    } else {
      // Refresh LRU position
      this.touchEntry(cacheKey, entry);
    }

    if (stats.size > entry.byteOffset) {
      await this.readDeltaIntoEntry(entry, stats.size);
    }
    entry.size = stats.size;
    entry.mtimeMs = stats.mtimeMs;
    entry.fileIno = stats.ino;

    if (!entry.sortedStepsCache) {
      entry.sortedStepsCache = Array.from(entry.stepsByIndex.values()).sort(
        (a, b) => a.stepIndex - b.stepIndex,
      );
    }

    const filtered = sliceTranscriptSteps(entry.sortedStepsCache, options);
    const etag = `W/"${stats.size}-${Math.trunc(stats.mtimeMs)}-${options.afterStepIndex ?? -1}-${options.beforeStepIndex ?? "end"}-${options.limit ?? "all"}"`;

    return {
      steps: filtered.steps,
      hasMore: filtered.hasMore,
      byteOffset: entry.byteOffset,
      fileIno: entry.fileIno,
      size: stats.size,
      mtimeMs: stats.mtimeMs,
      etag,
      stepSignatures: new Map(entry.stepSignatures),
    };
  }

  public invalidate(brainDir: string, conversationId: string): void {
    try {
      const filePath = getTranscriptPath(brainDir, conversationId);
      this.entries.delete(filePath);
    } catch {
      // Ignore invalid id
    }
  }

  private touchEntry(key: string, entry: CachedTranscriptEntry): void {
    this.entries.delete(key);
    this.entries.set(key, entry);
    while (this.entries.size > MAX_CACHE_ENTRIES) {
      const oldestKey = this.entries.keys().next().value;
      if (oldestKey === undefined) {
        break;
      }
      this.entries.delete(oldestKey);
    }
  }

  private async readDeltaIntoEntry(
    entry: CachedTranscriptEntry,
    targetSize: number,
  ): Promise<void> {
    const handle = await fs.open(entry.filePath, "r");
    const chunkBuffer = Buffer.allocUnsafe(
      Math.min(READ_CHUNK_BYTES, Math.max(1, targetSize - entry.byteOffset)),
    );
    let mutated = false;

    try {
      while (entry.byteOffset < targetSize) {
        const toRead = Math.min(chunkBuffer.length, targetSize - entry.byteOffset);
        const { bytesRead } = await handle.read(
          chunkBuffer,
          0,
          toRead,
          entry.byteOffset,
        );
        if (bytesRead === 0) {
          break;
        }
        entry.byteOffset += bytesRead;
        const decoded = entry.decoder.write(chunkBuffer.subarray(0, bytesRead));
        const combined = entry.partialLine + decoded;
        const lines = combined.split(/\r?\n/);
        const trailing = lines.pop() ?? "";

        for (const line of lines) {
          const parsed = parseTranscriptLine(line);
          if (parsed) {
            entry.stepsByIndex.set(parsed.stepIndex, parsed);
            entry.stepSignatures.set(parsed.stepIndex, computeStepSignature(parsed));
            mutated = true;
          }
        }

        if (entry.byteOffset >= targetSize && trailing.trim().length > 0) {
          const trailingStep = parseTranscriptLine(trailing);
          if (trailingStep !== null) {
            entry.stepsByIndex.set(trailingStep.stepIndex, trailingStep);
            entry.stepSignatures.set(
              trailingStep.stepIndex,
              computeStepSignature(trailingStep),
            );
            entry.partialLine = "";
            mutated = true;
          } else {
            entry.partialLine = trailing;
          }
        } else {
          entry.partialLine = trailing;
        }
      }
    } finally {
      await handle.close();
    }

    if (mutated) {
      entry.sortedStepsCache = null;
    }
  }
}

export function sliceTranscriptSteps(
  sortedSteps: readonly TranscriptStep[],
  options: ReadTranscriptPageOptions = {},
): { steps: TranscriptStep[]; hasMore: boolean } {
  const afterStepIndex = options.afterStepIndex ?? -1;
  const beforeStepIndex = options.beforeStepIndex;
  const limit = options.limit;

  let filtered = sortedSteps.filter((step) => {
    if (afterStepIndex >= 0 && step.stepIndex <= afterStepIndex) {
      return false;
    }
    if (beforeStepIndex !== undefined && step.stepIndex >= beforeStepIndex) {
      return false;
    }
    return true;
  });

  let hasMore = false;
  if (limit !== undefined && limit > 0 && filtered.length > limit) {
    hasMore = true;
    // When paginating backward (beforeStepIndex) or reading tail without afterStepIndex,
    // return the newest `limit` steps in ascending order. When reading forward after a cursor,
    // return the earliest `limit` steps after the cursor.
    if (afterStepIndex >= 0 && beforeStepIndex === undefined) {
      filtered = filtered.slice(0, limit);
    } else {
      filtered = filtered.slice(filtered.length - limit);
    }
  }

  return { steps: [...filtered], hasMore };
}

/**
 * Reads and filters deduplicated transcript steps from
 * `<brainDir>/<conversationId>/.system_generated/logs/transcript.jsonl`.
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

  const byIndex = new Map<number, TranscriptStep>();
  for (const line of rawText.split(/\r?\n/)) {
    const parsed = parseTranscriptLine(line);
    if (parsed && parsed.stepIndex > afterStepIndex) {
      byIndex.set(parsed.stepIndex, parsed);
    }
  }

  return Array.from(byIndex.values()).sort((a, b) => a.stepIndex - b.stepIndex);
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
  readonly initialByteOffset?: number;
  readonly initialFileIno?: number | null;
  readonly initialStepSignatures?: ReadonlyMap<number, string>;
  readonly pollIntervalMs?: number;
  readonly onStep: (step: TranscriptStep) => void;
  readonly onError?: (error: unknown) => void;
}

/**
 * Tails `transcript.jsonl` incrementally using bounded 64KB chunked reads,
 * `fs.watch`, inode/truncation recovery, and content-signature change detection
 * (emitting both new steps AND updated in-place step transitions like RUNNING -> DONE).
 */
export class TranscriptWatcher {
  private readonly filePath: string;
  private readonly logsDir: string;
  private pollIntervalMs: number;
  private readonly onStep: (step: TranscriptStep) => void;
  private readonly onError: ((error: unknown) => void) | undefined;

  private readonly minStepIndex: number;
  private byteOffset: number;
  private fileIno: number | null;
  private readonly emittedSignatures: Map<number, string>;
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
    this.minStepIndex = options.afterStepIndex ?? -1;
    this.byteOffset = options.initialByteOffset ?? 0;
    this.fileIno = options.initialFileIno ?? null;
    this.emittedSignatures = new Map(options.initialStepSignatures ?? []);
    this.onStep = options.onStep;
    this.onError = options.onError;
  }

  public start(): void {
    if (this.started) {
      return;
    }
    this.started = true;
    this.stopped = false;

    void this.ensureWatcherAsync();
    this.resetPollTimer();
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

  public nudge(): void {
    if (!this.stopped) {
      void this.readNewBytes();
    }
  }

  public setPollInterval(intervalMs: number): void {
    const clamped = Math.max(40, intervalMs);
    if (clamped === this.pollIntervalMs) {
      return;
    }
    this.pollIntervalMs = clamped;
    if (this.started && !this.stopped) {
      this.resetPollTimer();
    }
  }

  private resetPollTimer(): void {
    if (this.pollTimer !== null) {
      clearInterval(this.pollTimer);
    }
    this.pollTimer = setInterval(() => {
      void this.readNewBytes();
    }, this.pollIntervalMs);
    this.pollTimer.unref();
  }

  private async ensureWatcherAsync(): Promise<void> {
    if (this.stopped || this.watcher !== null) {
      return;
    }
    try {
      await fs.access(this.logsDir);
    } catch {
      return;
    }
    if (this.stopped || this.watcher !== null) {
      return;
    }
    try {
      this.watcher = fsSync.watch(
        this.logsDir,
        { persistent: false },
        (eventType, filename) => {
          if (
            filename === null ||
            filename === undefined ||
            filename === "transcript.jsonl"
          ) {
            if (eventType === "rename") {
              // Force inode check on atomic replacement
              void this.readNewBytes();
            } else {
              void this.readNewBytes();
            }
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

  private maybeEmitStep(step: TranscriptStep): void {
    const sig = computeStepSignature(step);
    const prevSig = this.emittedSignatures.get(step.stepIndex);
    if (prevSig !== undefined) {
      // Emit update if status/content/tools changed for an already-known stepIndex
      if (prevSig !== sig) {
        this.emittedSignatures.set(step.stepIndex, sig);
        this.onStep(step);
      }
      return;
    }
    // New stepIndex not seen before
    this.emittedSignatures.set(step.stepIndex, sig);
    if (step.stepIndex > this.minStepIndex) {
      this.onStep(step);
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
      if (this.watcher === null) {
        await this.ensureWatcherAsync();
      }

      let stats: fsSync.Stats;
      try {
        stats = await fs.stat(this.filePath);
      } catch (err) {
        if ((err as NodeJS.ErrnoException).code === "ENOENT") {
          return;
        }
        throw err;
      }

      const inoChanged = this.fileIno !== null && stats.ino !== this.fileIno;
      if (inoChanged || stats.size < this.byteOffset) {
        this.byteOffset = 0;
        this.partialLine = "";
        this.decoder = new StringDecoder("utf8");
        this.fileIno = stats.ino;
      } else if (this.fileIno === null) {
        this.fileIno = stats.ino;
      }

      if (stats.size === this.byteOffset) {
        return;
      }

      const handle = await fs.open(this.filePath, "r");
      const chunkBuffer = Buffer.allocUnsafe(
        Math.min(READ_CHUNK_BYTES, Math.max(1, stats.size - this.byteOffset)),
      );

      try {
        while (this.byteOffset < stats.size && !this.stopped) {
          const toRead = Math.min(chunkBuffer.length, stats.size - this.byteOffset);
          const { bytesRead } = await handle.read(
            chunkBuffer,
            0,
            toRead,
            this.byteOffset,
          );
          if (bytesRead === 0) {
            break;
          }
          this.byteOffset += bytesRead;

          const chunk = this.decoder.write(chunkBuffer.subarray(0, bytesRead));
          const combined = this.partialLine + chunk;
          const lines = combined.split(/\r?\n/);
          const trailing = lines.pop() ?? "";

          for (const line of lines) {
            if (this.stopped) {
              break;
            }
            const step = parseTranscriptLine(line);
            if (step) {
              this.maybeEmitStep(step);
            }
          }

          if (this.byteOffset >= stats.size && trailing.trim().length > 0) {
            const trailingStep = parseTranscriptLine(trailing);
            if (trailingStep !== null) {
              this.partialLine = "";
              if (!this.stopped) {
                this.maybeEmitStep(trailingStep);
              }
            } else {
              this.partialLine = trailing;
            }
          } else {
            this.partialLine = trailing;
          }
        }
      } finally {
        await handle.close();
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
