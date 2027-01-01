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

export interface StepAttachment {
  readonly id: string;
  readonly fileName: string;
  readonly mimeType: string;
  readonly sizeBytes?: number | null | undefined;
  readonly mediaId: string;
}

export interface StepQuoteInput {
  readonly preview?: string | undefined;
  readonly text: string;
}

export interface StepQuote {
  readonly index: number;
  readonly preview: string;
  readonly fullText: string;
}

export interface ContextUsage {
  readonly usedTokens: number;
  readonly maxTokens: number;
  readonly fraction: number;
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
  readonly attachments?: readonly StepAttachment[] | undefined;
  readonly quotes?: readonly StepQuote[] | undefined;
  readonly canRollback?: boolean | undefined;
  readonly contextUsage?: ContextUsage | null | undefined;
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

interface RawTranscriptMedia {
  mime_type?: unknown;
  mimeType?: unknown;
  uri?: unknown;
  path?: unknown;
  file_name?: unknown;
  fileName?: unknown;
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
  media?: unknown;
  input_tokens?: unknown;
  cache_read_tokens?: unknown;
  output_tokens?: unknown;
  role?: unknown;
  truncated_fields?: unknown;
  truncatedFields?: unknown;
}

interface ParsedTranscriptLineResult {
  readonly step: TranscriptStep;
  readonly needsFullContent: boolean;
  readonly needsFullThinking: boolean;
}

interface FullTranscriptCursor {
  byteOffset: number;
  fileIno: number | null;
  size: number;
  partialLine: string;
  decoder: StringDecoder;
}

interface HydratedTextFields {
  readonly content: string | null;
  readonly thinking: string | null;
  readonly quotes?: readonly StepQuote[] | undefined;
}

interface PendingHydrationTarget {
  needsContent: boolean;
  needsThinking: boolean;
}

const READ_CHUNK_BYTES = 64 * 1024;
const MAX_CACHE_ENTRIES = 32;
const MAX_FOLDED_OUTPUT_PREVIEW_CHARS = 4000;
const TRUNCATED_FIELD_MARKER_RE = /<truncated\s+\d+\s+bytes>/i;
const RAW_STEP_INDEX_RE = /"(?:step_index|stepIndex)"\s*:\s*(\d+)/;

/**
 * Strips Antigravity's leading `Created At:` / `Completed At:` timestamp header from tool result content.
 */
export function stripToolResultTimestampHeader(content: string): string {
  return content
    .replace(/^(?:Created At:[^\r\n]*(?:\r?\n|$)|Completed At:[^\r\n]*(?:\r?\n|$))+/i, "")
    .trim();
}

function looksLikeToolErrorOutput(text: string): boolean {
  const trimmed = text.trim();
  if (!trimmed) {
    return false;
  }
  if (/^Encountered error\b/i.test(trimmed) || /^Error:/i.test(trimmed)) {
    return true;
  }
  const exitMatch = /Command exited with code\s+(-?\d+)/i.exec(trimmed);
  if (exitMatch && exitMatch[1] !== "0") {
    return true;
  }
  return false;
}

function isInternalHarnessSystemNotice(step: TranscriptStep): boolean {
  if (step.role === "user" || step.role === "assistant" || step.toolCalls.length > 0) {
    return false;
  }
  const content = (step.content ?? "").trimStart();
  return (
    content.startsWith("The following is a <SYSTEM_MESSAGE>") ||
    content.startsWith("<SYSTEM_MESSAGE>")
  );
}

/**
 * Attaches sequential `role: "tool"` result steps (`type: "GENERIC"` / `TOOL_RESULT`)
 * directly onto the preceding step's matching `toolCalls[k].outputPreview`, so clients
 * never render raw `Created At: ... Completed At: ...` system notices between tool calls.
 */
export function foldToolResultSteps(
  sortedSteps: readonly TranscriptStep[],
): TranscriptStep[] {
  if (sortedSteps.length === 0) {
    return [];
  }

  const out: TranscriptStep[] = [];
  let pendingToolParentIdx = -1;
  let pendingToolCursor = 0;

  for (const step of sortedSteps) {
    if (isInternalHarnessSystemNotice(step)) {
      continue;
    }

    const isOrphanToolResult =
      step.role === "tool" &&
      step.toolCalls.length === 0 &&
      step.thinking === null;

    if (isOrphanToolResult) {
      const rawContent = step.content ?? "";
      const hasTimestampHeader = /^(?:Created At:|Completed At:)/i.test(
        rawContent.trimStart(),
      );
      const cleaned = stripToolResultTimestampHeader(rawContent);

      if (pendingToolParentIdx >= 0) {
        const parent = out[pendingToolParentIdx];
        if (parent && pendingToolCursor < parent.toolCalls.length) {
          const updatedToolCalls = [...parent.toolCalls];
          const target = updatedToolCalls[pendingToolCursor]!;
          const preview =
            cleaned.length > MAX_FOLDED_OUTPUT_PREVIEW_CHARS
              ? `${cleaned.slice(0, MAX_FOLDED_OUTPUT_PREVIEW_CHARS)}\n…(truncated)`
              : cleaned;
          updatedToolCalls[pendingToolCursor] = {
            ...target,
            outputPreview:
              target.outputPreview ?? (preview.length > 0 ? preview : null),
            status:
              target.status === "error" || looksLikeToolErrorOutput(cleaned)
                ? "error"
                : target.status,
          };
          out[pendingToolParentIdx] = {
            ...parent,
            toolCalls: updatedToolCalls,
          };
          pendingToolCursor += 1;
          continue;
        }
      }

      // Drop pure boilerplate timestamp/OK tool receipts even when orphaned (e.g. after cursor pagination)
      if (hasTimestampHeader && (cleaned.length === 0 || cleaned === "OK")) {
        continue;
      }

      if (cleaned.length === 0) {
        continue;
      }

      out.push({
        ...step,
        content: cleaned,
      });
      continue;
    }

    out.push(step);
    if (step.toolCalls.length > 0) {
      pendingToolParentIdx = out.length - 1;
      pendingToolCursor = 0;
    } else if (step.role === "user" || step.role === "assistant") {
      pendingToolParentIdx = -1;
      pendingToolCursor = 0;
    }
  }

  return out;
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

export function computeStepSignature(step: TranscriptStep): string {
  const toolSig = step.toolCalls
    .map(
      (tc) =>
        `${tc.id ?? ""}:${tc.name}:${tc.status}:${tc.summary ?? ""}:${tc.outputPreview?.length ?? 0}`,
    )
    .join("|");
  const attSig = step.attachments?.length ?? 0;
  const quoteSig = step.quotes?.length ?? 0;
  return `${step.status}:${step.content?.length ?? -1}:${step.thinking?.length ?? -1}:${step.content?.slice(-24) ?? ""}:${attSig}:${quoteSig}:${toolSig}`;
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

const DEFAULT_CONTEXT_WINDOW_TOKENS = 1_048_576;

export function buildQuotePreview(fullText: string, maxChars: number = 46): string {
  const singleLine = fullText.replace(/\s+/g, " ").trim();
  if (singleLine.length <= maxChars) {
    return singleLine;
  }
  return `${singleLine.slice(0, Math.max(1, maxChars - 1)).trimEnd()}…`;
}

/**
 * Extracts Antigravity 2.0 `@[Quote]` text blocks from `<ADDITIONAL_METADATA>...</ADDITIONAL_METADATA>`
 * in exact positional order matching `@[Quote]` placeholders inside `<USER_REQUEST>`.
 */
export function extractUserQuotesFromMetadata(rawContent: string): StepQuote[] {
  const metaMatch = /<ADDITIONAL_METADATA>([\s\S]*?)(?:<\/ADDITIONAL_METADATA>|$)/i.exec(
    rawContent,
  );
  if (!metaMatch || !metaMatch[1]) {
    return [];
  }
  const metaBody = metaMatch[1];
  const headerRe = /^@\[Quote\]\s+is\s+a\s+\[[^\]]+\]:\s*$/gm;
  const starts: Array<{ index: number; bodyStart: number }> = [];
  let match: RegExpExecArray | null;
  while ((match = headerRe.exec(metaBody)) !== null) {
    starts.push({
      index: match.index,
      bodyStart: match.index + match[0].length,
    });
  }
  if (starts.length === 0) {
    return [];
  }

  const quotes: StepQuote[] = [];
  for (let i = 0; i < starts.length; i += 1) {
    const start = starts[i]!;
    const nextHeaderStart =
      i + 1 < starts.length ? starts[i + 1]!.index : metaBody.length;
    let slice = metaBody.slice(start.bodyStart, nextHeaderStart);
    // Stop cleanly before any trailing non-quote metadata section (e.g. uploaded images notice or another @[Item])
    const stopMatch =
      /\r?\n(?:The user has uploaded\s+\d+\s+image|@\[[^\]]+\]\s+is\s+a\s+\[)/i.exec(
        slice,
      );
    if (stopMatch && stopMatch.index !== undefined) {
      slice = slice.slice(0, stopMatch.index);
    }
    const fullText = slice.trim();
    if (fullText.length > 0) {
      quotes.push({
        index: quotes.length,
        preview: buildQuotePreview(fullText),
        fullText,
      });
    }
  }
  return quotes;
}

export function normalizeQuoteInputs(
  inputs: readonly StepQuoteInput[] | undefined,
): StepQuote[] {
  if (!inputs || inputs.length === 0) {
    return [];
  }
  const out: StepQuote[] = [];
  for (const item of inputs) {
    const fullText = item.text.trim();
    if (!fullText) continue;
    const preview = item.preview?.trim()
      ? buildQuotePreview(item.preview.trim())
      : buildQuotePreview(fullText);
    out.push({
      index: out.length,
      preview,
      fullText,
    });
  }
  return out;
}

/**
 * Formats mobile-authored quoted replies into clean context for the agent while keeping
 * user display text tidy (`@[Quote]` inline tokens + structured `StepQuote[]`).
 */
export function buildAgentContentWithQuotes(
  content: string,
  quotes: readonly StepQuote[],
): string {
  if (quotes.length === 0) {
    return content;
  }
  const cleanUser = content.replace(/@\[Quote\]\s*/g, "").trim();
  const quoteBlock = quotes
    .map((q, idx) =>
      quotes.length > 1
        ? `> [Quote ${idx + 1}]: ${q.fullText.replace(/\r?\n/g, "\n> ")}`
        : `> ${q.fullText.replace(/\r?\n/g, "\n> ")}`,
    )
    .join("\n\n");
  return `${quoteBlock}\n\n${cleanUser}`;
}

function parseUserMediaAttachments(
  rawMedia: unknown,
  stepIndex: number,
): StepAttachment[] {
  if (!Array.isArray(rawMedia)) {
    return [];
  }
  const out: StepAttachment[] = [];
  for (let i = 0; i < rawMedia.length; i += 1) {
    const entry = rawMedia[i];
    if (!entry || typeof entry !== "object") {
      continue;
    }
    const item = entry as RawTranscriptMedia;
    const rawUri =
      typeof item.uri === "string"
        ? item.uri
        : typeof item.path === "string"
          ? item.path
          : "";
    if (!rawUri.trim()) {
      continue;
    }
    const normalized = rawUri.replace(/\\/g, "/");
    // Only expose safe files residing inside `.user_uploaded/` of this conversation
    const markerIdx = normalized.lastIndexOf("/.user_uploaded/");
    if (markerIdx < 0) {
      continue;
    }
    const fileName = normalized.slice(markerIdx + "/.user_uploaded/".length).trim();
    if (
      !fileName ||
      fileName.includes("/") ||
      fileName.includes("\\") ||
      fileName.includes("..") ||
      fileName.includes("\0")
    ) {
      continue;
    }
    const mimeType =
      (typeof item.mime_type === "string" && item.mime_type.trim()) ||
      (typeof item.mimeType === "string" && item.mimeType.trim()) ||
      inferMediaMimeFromExt(fileName);
    out.push({
      id: `media-${stepIndex}-${i}`,
      fileName,
      mimeType,
      mediaId: fileName,
    });
  }
  return out;
}

function inferMediaMimeFromExt(fileName: string): string {
  const ext = path.extname(fileName).toLowerCase();
  switch (ext) {
    case ".png":
      return "image/png";
    case ".jpg":
    case ".jpeg":
      return "image/jpeg";
    case ".webp":
      return "image/webp";
    case ".gif":
      return "image/gif";
    case ".bmp":
      return "image/bmp";
    case ".pdf":
      return "application/pdf";
    default:
      return "application/octet-stream";
  }
}

export interface ConversationMediaStream {
  readonly fileName: string;
  readonly mimeType: string;
  readonly sizeBytes: number;
  readonly etag: string;
  readonly createReadStream: () => fsSync.ReadStream;
}

/**
 * Safely opens a user-uploaded attachment inside `<brainDir>/<conversationId>/.user_uploaded/<mediaId>`.
 */
export async function openLiveConversationMedia(
  brainDir: string,
  conversationId: string,
  mediaId: string,
): Promise<ConversationMediaStream> {
  assertSafeConversationId(conversationId, brainDir);
  if (
    !mediaId ||
    mediaId.includes("/") ||
    mediaId.includes("\\") ||
    mediaId.includes("..") ||
    mediaId.includes("\0") ||
    path.basename(mediaId) !== mediaId
  ) {
    throw new Error(`Invalid mediaId: ${mediaId}`);
  }
  const uploadedDir = path.resolve(brainDir, conversationId, ".user_uploaded");
  const targetPath = path.resolve(uploadedDir, mediaId);
  const rel = path.relative(uploadedDir, targetPath);
  if (!rel || rel.startsWith("..") || path.isAbsolute(rel)) {
    throw new Error(`Forbidden media path: ${mediaId}`);
  }
  const stat = await fs.stat(targetPath);
  if (!stat.isFile()) {
    throw new Error(`Media entry is not a file: ${mediaId}`);
  }
  const etag = `W/"media-${stat.size}-${Math.floor(stat.mtimeMs)}"`;
  return {
    fileName: mediaId,
    mimeType: inferMediaMimeFromExt(mediaId),
    sizeBytes: stat.size,
    etag,
    createReadStream: () => fsSync.createReadStream(targetPath),
  };
}

export function extractLatestContextUsage(
  steps: readonly TranscriptStep[],
): ContextUsage | null {
  for (let i = steps.length - 1; i >= 0; i -= 1) {
    const usage = steps[i]?.contextUsage;
    if (usage && usage.usedTokens > 0) {
      return usage;
    }
  }
  return null;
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

function createFullTranscriptCursor(): FullTranscriptCursor {
  return {
    byteOffset: 0,
    fileIno: null,
    size: 0,
    partialLine: "",
    decoder: new StringDecoder("utf8"),
  };
}

function parseTranscriptLineWithMeta(
  line: string,
): ParsedTranscriptLineResult | null {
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
  const attachments =
    role === "user" ? parseUserMediaAttachments(raw.media, stepIndexValue) : [];
  const quotes =
    role === "user" && rawContent !== null
      ? extractUserQuotesFromMetadata(rawContent)
      : [];

  let contextUsage: ContextUsage | null = null;
  const inTok = typeof raw.input_tokens === "number" && Number.isFinite(raw.input_tokens) ? raw.input_tokens : 0;
  const cacheTok =
    typeof raw.cache_read_tokens === "number" && Number.isFinite(raw.cache_read_tokens)
      ? raw.cache_read_tokens
      : 0;
  const totalCtxTokens = Math.round(inTok + cacheTok);
  if (totalCtxTokens > 0) {
    contextUsage = {
      usedTokens: totalCtxTokens,
      maxTokens: DEFAULT_CONTEXT_WINDOW_TOKENS,
      fraction: Math.min(1, totalCtxTokens / DEFAULT_CONTEXT_WINDOW_TOKENS),
    };
  }

  const step: TranscriptStep = {
    stepIndex: stepIndexValue,
    role,
    type,
    status,
    createdAt,
    model,
    content,
    thinking,
    toolCalls,
    ...(attachments.length > 0 ? { attachments } : {}),
    ...(quotes.length > 0 ? { quotes } : {}),
    ...(contextUsage ? { contextUsage } : {}),
  };

  // Only hydrate conversational user/assistant messages from `transcript_full.jsonl`
  // so huge raw tool stdout blobs are never pulled into memory or sent to mobile.
  let needsFullContent = false;
  let needsFullThinking = false;
  if (role === "assistant" || role === "user") {
    const rawTruncated = raw.truncated_fields ?? raw.truncatedFields;
    const truncatedSet = new Set<string>();
    if (Array.isArray(rawTruncated)) {
      for (const field of rawTruncated) {
        if (typeof field === "string") {
          truncatedSet.add(field.toLowerCase());
        }
      }
    }
    const missingQuoteMetadata =
      role === "user" &&
      content !== null &&
      content.includes("@[Quote]") &&
      quotes.length === 0;
    needsFullContent =
      truncatedSet.has("content") ||
      missingQuoteMetadata ||
      (content !== null && TRUNCATED_FIELD_MARKER_RE.test(content));
    needsFullThinking =
      truncatedSet.has("thinking") ||
      (thinking !== null && TRUNCATED_FIELD_MARKER_RE.test(thinking));
  }

  return {
    step,
    needsFullContent,
    needsFullThinking,
  };
}

/**
 * Parses a single JSONL line from Antigravity 2.0 `transcript.jsonl`.
 * Returns `null` on blank or malformed lines.
 */
export function parseTranscriptLine(line: string): TranscriptStep | null {
  return parseTranscriptLineWithMeta(line)?.step ?? null;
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

export function getFullTranscriptPath(
  brainDir: string,
  conversationId: string,
): string {
  assertSafeConversationId(conversationId, brainDir);
  return path.join(
    path.resolve(brainDir),
    conversationId,
    ".system_generated",
    "logs",
    "transcript_full.jsonl",
  );
}

function applyHydratedFields(
  step: TranscriptStep,
  target: PendingHydrationTarget,
  hydrated: HydratedTextFields,
): TranscriptStep {
  const nextContent =
    target.needsContent && hydrated.content !== null
      ? hydrated.content
      : step.content;
  const nextThinking =
    target.needsThinking && hydrated.thinking !== null
      ? hydrated.thinking
      : step.thinking;
  const nextQuotes =
    hydrated.quotes && hydrated.quotes.length > 0
      ? hydrated.quotes
      : step.quotes;
  if (
    nextContent === step.content &&
    nextThinking === step.thinking &&
    nextQuotes === step.quotes
  ) {
    return step;
  }
  return {
    ...step,
    content: nextContent,
    thinking: nextThinking,
    ...(nextQuotes && nextQuotes.length > 0 ? { quotes: nextQuotes } : {}),
  };
}

/**
 * Streams a byte range of `transcript_full.jsonl` in bounded 64KB chunks, pre-filtering
 * lines by `step_index` BEFORE JSON parsing so huge tool-output lines are skipped with
 * near-zero allocations.
 */
async function scanFullTranscriptRange(
  filePath: string,
  startOffset: number,
  endOffset: number,
  targetIndices: ReadonlySet<number>,
  results: Map<number, HydratedTextFields>,
  cursorState?: FullTranscriptCursor,
): Promise<void> {
  if (targetIndices.size === 0 || endOffset <= startOffset) {
    return;
  }

  const handle = await fs.open(filePath, "r");
  const chunkBuffer = Buffer.allocUnsafe(
    Math.min(READ_CHUNK_BYTES, Math.max(1, endOffset - startOffset)),
  );
  let offset = startOffset;
  let partialLine = cursorState ? cursorState.partialLine : "";
  const decoder = cursorState ? cursorState.decoder : new StringDecoder("utf8");

  const inspectLine = (line: string): boolean => {
    const match = RAW_STEP_INDEX_RE.exec(line);
    if (!match || match[1] === undefined) {
      return false;
    }
    const idx = Number.parseInt(match[1], 10);
    if (!targetIndices.has(idx)) {
      return true;
    }
    const parsed = parseTranscriptLine(line);
    if (!parsed) {
      return false;
    }
    results.set(parsed.stepIndex, {
      content: parsed.content,
      thinking: parsed.thinking,
      quotes: parsed.quotes,
    });
    return true;
  };

  try {
    while (offset < endOffset) {
      const toRead = Math.min(chunkBuffer.length, endOffset - offset);
      const { bytesRead } = await handle.read(chunkBuffer, 0, toRead, offset);
      if (bytesRead === 0) {
        break;
      }
      offset += bytesRead;
      const decoded = decoder.write(chunkBuffer.subarray(0, bytesRead));
      const combined = partialLine + decoded;
      const lines = combined.split(/\r?\n/);
      const trailing = lines.pop() ?? "";

      for (const line of lines) {
        if (line.trim().length > 0) {
          inspectLine(line);
        }
      }

      if (offset >= endOffset && trailing.trim().length > 0) {
        const match = RAW_STEP_INDEX_RE.exec(trailing);
        if (match && match[1] !== undefined) {
          const idx = Number.parseInt(match[1], 10);
          if (targetIndices.has(idx)) {
            const parsed = parseTranscriptLine(trailing);
            if (parsed) {
              results.set(parsed.stepIndex, {
                content: parsed.content,
                thinking: parsed.thinking,
              });
              partialLine = "";
            } else {
              partialLine = trailing;
            }
          } else if (trailing.trimEnd().endsWith("}")) {
            partialLine = "";
          } else {
            partialLine = trailing;
          }
        } else {
          partialLine = trailing;
        }
      } else {
        partialLine = trailing;
      }
    }
  } finally {
    await handle.close();
  }

  if (cursorState) {
    cursorState.byteOffset = offset;
    cursorState.partialLine = partialLine;
  }
}

/**
 * Hydrates full untruncated `content` / `thinking` for the requested step indices
 * from `transcript_full.jsonl` using incremental byte offsets with safe fallback
 * if an earlier scan raced ahead of `transcript.jsonl`.
 */
async function readFullTranscriptFieldsForIndices(
  fullFilePath: string,
  targetIndices: ReadonlySet<number>,
  cursor?: FullTranscriptCursor,
): Promise<Map<number, HydratedTextFields>> {
  const results = new Map<number, HydratedTextFields>();
  if (targetIndices.size === 0) {
    return results;
  }

  let stats: fsSync.Stats;
  try {
    stats = await fs.stat(fullFilePath);
  } catch (err) {
    if ((err as NodeJS.ErrnoException).code === "ENOENT") {
      return results;
    }
    throw err;
  }

  if (!cursor) {
    await scanFullTranscriptRange(
      fullFilePath,
      0,
      stats.size,
      targetIndices,
      results,
    );
    return results;
  }

  const inoChanged = cursor.fileIno !== null && stats.ino !== cursor.fileIno;
  if (inoChanged || stats.size < cursor.byteOffset) {
    cursor.byteOffset = 0;
    cursor.partialLine = "";
    cursor.decoder = new StringDecoder("utf8");
  }
  cursor.fileIno = stats.ino;
  cursor.size = stats.size;

  const startingOffset = cursor.byteOffset;
  if (stats.size > startingOffset) {
    await scanFullTranscriptRange(
      fullFilePath,
      startingOffset,
      stats.size,
      targetIndices,
      results,
      cursor,
    );
  }

  // If `transcript_full.jsonl` had already been scanned past an index before `transcript.jsonl`
  // surfaced its truncated line, do a single bounded fallback scan of the earlier prefix.
  if (startingOffset > 0) {
    const missing = new Set<number>();
    for (const idx of targetIndices) {
      if (!results.has(idx)) {
        missing.add(idx);
      }
    }
    if (missing.size > 0) {
      await scanFullTranscriptRange(
        fullFilePath,
        0,
        startingOffset,
        missing,
        results,
      );
    }
  }

  return results;
}

interface CachedTranscriptEntry {
  readonly filePath: string;
  readonly fullFilePath: string;
  byteOffset: number;
  fileIno: number | null;
  mtimeMs: number;
  size: number;
  partialLine: string;
  decoder: StringDecoder;
  fullCursor: FullTranscriptCursor;
  pendingHydrationByIndex: Map<number, PendingHydrationTarget>;
  stepsByIndex: Map<number, TranscriptStep>;
  stepSignatures: Map<number, string>;
  sortedStepsCache: TranscriptStep[] | null;
}

/**
 * Shared incremental byte-offset cache for `transcript.jsonl` files across REST, Artifacts,
 * and StreamHub. Hydrates truncated user/assistant messages from `transcript_full.jsonl`
 * on demand without pulling large tool-output blobs into memory.
 */
export class TranscriptStore {
  private readonly entries = new Map<string, CachedTranscriptEntry>();

  public async readSnapshot(
    brainDir: string,
    conversationId: string,
    options: ReadTranscriptPageOptions = {},
  ): Promise<TranscriptSnapshot> {
    const filePath = getTranscriptPath(brainDir, conversationId);
    const fullFilePath = getFullTranscriptPath(brainDir, conversationId);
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
    const rewrittenSameSize =
      entry !== undefined &&
      stats.size === entry.size &&
      stats.size > 0 &&
      Math.trunc(stats.mtimeMs) !== Math.trunc(entry.mtimeMs);

    if (!entry || inoChanged || truncated || rewrittenSameSize) {
      entry = {
        filePath,
        fullFilePath,
        byteOffset: 0,
        fileIno: stats.ino,
        mtimeMs: stats.mtimeMs,
        size: 0,
        partialLine: "",
        decoder: new StringDecoder("utf8"),
        fullCursor: createFullTranscriptCursor(),
        pendingHydrationByIndex: new Map(),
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

    if (entry.pendingHydrationByIndex.size > 0) {
      await this.hydratePendingSteps(entry);
    }

    if (!entry.sortedStepsCache) {
      const rawSorted = Array.from(entry.stepsByIndex.values()).sort(
        (a, b) => a.stepIndex - b.stepIndex,
      );
      entry.sortedStepsCache = foldToolResultSteps(rawSorted);
      entry.stepSignatures.clear();
      for (const folded of entry.sortedStepsCache) {
        entry.stepSignatures.set(folded.stepIndex, computeStepSignature(folded));
      }
    }

    const filtered = sliceTranscriptSteps(entry.sortedStepsCache, options);
    const etag = `W/"v3-${stats.size}-${Math.trunc(stats.mtimeMs)}-${entry.fullCursor.size}-${options.afterStepIndex ?? -1}-${options.beforeStepIndex ?? "end"}-${options.limit ?? "all"}"`;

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

  private recordParsedLine(
    entry: CachedTranscriptEntry,
    parsed: ParsedTranscriptLineResult,
  ): void {
    const { step, needsFullContent, needsFullThinking } = parsed;
    entry.stepsByIndex.set(step.stepIndex, step);
    entry.stepSignatures.set(step.stepIndex, computeStepSignature(step));
    if (needsFullContent || needsFullThinking) {
      entry.pendingHydrationByIndex.set(step.stepIndex, {
        needsContent: needsFullContent,
        needsThinking: needsFullThinking,
      });
    } else {
      entry.pendingHydrationByIndex.delete(step.stepIndex);
    }
  }

  private async hydratePendingSteps(entry: CachedTranscriptEntry): Promise<void> {
    const targets = new Set(entry.pendingHydrationByIndex.keys());
    if (targets.size === 0) {
      return;
    }
    const hydratedMap = await readFullTranscriptFieldsForIndices(
      entry.fullFilePath,
      targets,
      entry.fullCursor,
    );
    if (hydratedMap.size === 0) {
      return;
    }

    let mutated = false;
    for (const [stepIndex, hydrated] of hydratedMap) {
      const existing = entry.stepsByIndex.get(stepIndex);
      const target = entry.pendingHydrationByIndex.get(stepIndex);
      if (!existing || !target) {
        entry.pendingHydrationByIndex.delete(stepIndex);
        continue;
      }
      const updated = applyHydratedFields(existing, target, hydrated);
      entry.stepsByIndex.set(stepIndex, updated);
      entry.stepSignatures.set(stepIndex, computeStepSignature(updated));

      const stillNeedsContent =
        target.needsContent &&
        (updated.content === null || TRUNCATED_FIELD_MARKER_RE.test(updated.content));
      const stillNeedsThinking =
        target.needsThinking &&
        (updated.thinking === null || TRUNCATED_FIELD_MARKER_RE.test(updated.thinking));
      if (!stillNeedsContent && !stillNeedsThinking) {
        entry.pendingHydrationByIndex.delete(stepIndex);
      } else {
        target.needsContent = stillNeedsContent;
        target.needsThinking = stillNeedsThinking;
      }
      mutated = true;
    }

    if (mutated) {
      entry.sortedStepsCache = null;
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
          const parsed = parseTranscriptLineWithMeta(line);
          if (parsed) {
            this.recordParsedLine(entry, parsed);
            mutated = true;
          }
        }

        if (entry.byteOffset >= targetSize && trailing.trim().length > 0) {
          const trailingParsed = parseTranscriptLineWithMeta(trailing);
          if (trailingParsed !== null) {
            this.recordParsedLine(entry, trailingParsed);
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
  const pendingHydration = new Map<number, PendingHydrationTarget>();
  for (const line of rawText.split(/\r?\n/)) {
    const parsed = parseTranscriptLineWithMeta(line);
    if (parsed && parsed.step.stepIndex > afterStepIndex) {
      byIndex.set(parsed.step.stepIndex, parsed.step);
      if (parsed.needsFullContent || parsed.needsFullThinking) {
        pendingHydration.set(parsed.step.stepIndex, {
          needsContent: parsed.needsFullContent,
          needsThinking: parsed.needsFullThinking,
        });
      } else {
        pendingHydration.delete(parsed.step.stepIndex);
      }
    }
  }

  if (pendingHydration.size > 0) {
    const fullFilePath = getFullTranscriptPath(brainDir, conversationId);
    const hydratedMap = await readFullTranscriptFieldsForIndices(
      fullFilePath,
      new Set(pendingHydration.keys()),
    );
    for (const [stepIndex, hydrated] of hydratedMap) {
      const existing = byIndex.get(stepIndex);
      const target = pendingHydration.get(stepIndex);
      if (existing && target) {
        byIndex.set(stepIndex, applyHydratedFields(existing, target, hydrated));
      }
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
  private readonly fullFilePath: string;
  private readonly logsDir: string;
  private pollIntervalMs: number;
  private readonly onStep: (step: TranscriptStep) => void;
  private readonly onError: ((error: unknown) => void) | undefined;

  private readonly minStepIndex: number;
  private byteOffset: number;
  private fileIno: number | null;
  private readonly emittedSignatures: Map<number, string>;
  private readonly fullCursor: FullTranscriptCursor = createFullTranscriptCursor();
  private readonly pendingHydrationSteps = new Map<
    number,
    { step: TranscriptStep; target: PendingHydrationTarget }
  >();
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
    this.fullFilePath = getFullTranscriptPath(
      options.brainDir,
      options.conversationId,
    );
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
            filename === "transcript.jsonl" ||
            filename === "transcript_full.jsonl"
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

      if (stats.size === this.byteOffset && this.pendingHydrationSteps.size === 0) {
        return;
      }

      const batch: ParsedTranscriptLineResult[] = [];
      if (stats.size > this.byteOffset) {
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
              const parsed = parseTranscriptLineWithMeta(line);
              if (parsed) {
                batch.push(parsed);
              }
            }

            if (this.byteOffset >= stats.size && trailing.trim().length > 0) {
              const trailingParsed = parseTranscriptLineWithMeta(trailing);
              if (trailingParsed !== null) {
                this.partialLine = "";
                if (!this.stopped) {
                  batch.push(trailingParsed);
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
      }

      const hydrationTargets = new Set<number>(this.pendingHydrationSteps.keys());
      for (const parsed of batch) {
        if (parsed.needsFullContent || parsed.needsFullThinking) {
          hydrationTargets.add(parsed.step.stepIndex);
        } else {
          this.pendingHydrationSteps.delete(parsed.step.stepIndex);
        }
      }

      const hydratedMap =
        hydrationTargets.size > 0 && !this.stopped
          ? await readFullTranscriptFieldsForIndices(
              this.fullFilePath,
              hydrationTargets,
              this.fullCursor,
            )
          : new Map<number, HydratedTextFields>();

      // First emit any previously pending steps that just completed hydration from transcript_full.jsonl
      const batchIndices = new Set(batch.map((item) => item.step.stepIndex));
      for (const [stepIndex, pending] of Array.from(this.pendingHydrationSteps.entries())) {
        if (this.stopped) {
          break;
        }
        if (batchIndices.has(stepIndex)) {
          continue;
        }
        const hydrated = hydratedMap.get(stepIndex);
        if (!hydrated) {
          continue;
        }
        const updated = applyHydratedFields(pending.step, pending.target, hydrated);
        const stillNeedsContent =
          pending.target.needsContent &&
          (updated.content === null || TRUNCATED_FIELD_MARKER_RE.test(updated.content));
        const stillNeedsThinking =
          pending.target.needsThinking &&
          (updated.thinking === null || TRUNCATED_FIELD_MARKER_RE.test(updated.thinking));
        if (!stillNeedsContent && !stillNeedsThinking) {
          this.pendingHydrationSteps.delete(stepIndex);
        } else {
          pending.step = updated;
          pending.target.needsContent = stillNeedsContent;
          pending.target.needsThinking = stillNeedsThinking;
        }
        this.maybeEmitStep(updated);
      }

      // Then emit newly read steps (already hydrated whenever transcript_full.jsonl has flushed)
      for (const parsed of batch) {
        if (this.stopped) {
          break;
        }
        let step = parsed.step;
        if (parsed.needsFullContent || parsed.needsFullThinking) {
          const target: PendingHydrationTarget = {
            needsContent: parsed.needsFullContent,
            needsThinking: parsed.needsFullThinking,
          };
          const hydrated = hydratedMap.get(step.stepIndex);
          if (hydrated) {
            step = applyHydratedFields(step, target, hydrated);
          }
          const stillNeedsContent =
            target.needsContent &&
            (step.content === null || TRUNCATED_FIELD_MARKER_RE.test(step.content));
          const stillNeedsThinking =
            target.needsThinking &&
            (step.thinking === null || TRUNCATED_FIELD_MARKER_RE.test(step.thinking));
          if (stillNeedsContent || stillNeedsThinking) {
            this.pendingHydrationSteps.set(step.stepIndex, {
              step,
              target: {
                needsContent: stillNeedsContent,
                needsThinking: stillNeedsThinking,
              },
            });
          } else {
            this.pendingHydrationSteps.delete(step.stepIndex);
          }
        }
        this.maybeEmitStep(step);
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
