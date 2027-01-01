import crypto from "node:crypto";
import fsSync from "node:fs";
import fs from "node:fs/promises";
import path from "node:path";
import { loadProjects, type ProjectItem } from "../../services/projectRegistry.js";
import {
  buildAgentContentWithQuotes,
  extractLatestContextUsage,
  foldToolResultSteps,
  openLiveConversationMedia,
  readTranscript,
  type ContextUsage,
  type ConversationMediaStream,
  type StepAttachment,
  type StepQuote,
} from "../liveAgy2/transcriptReader.js";
import type {
  ActivityPhase,
  BackgroundTaskItem,
  BackgroundTaskKind,
  ConversationSummary,
  EngineAdapter,
  EngineCapabilities,
  PermissionMode,
  RunState,
  ToolCallItem,
  TranscriptStep,
} from "../types.js";
import { AcpClient, type AcpTransportFactory } from "./acpClient.js";

export const ACP_CAPABILITIES: EngineCapabilities = {
  tokenStreaming: true,
  canApproveTools: true,
  canAnswerQuestions: true,
  canCancelTurn: true,
  canSteerTurn: true,
};

export type PermissionDecision = "allow_once" | "allow_always" | "deny";

export interface AcpAttachmentInput {
  readonly localPath: string;
  readonly mimeType: string;
  readonly fileName: string;
}

export interface AcpCreateConversationInput {
  readonly projectId?: string | undefined;
  readonly title?: string | undefined;
  readonly model?: string | undefined;
  readonly effort?: string | undefined;
  readonly permissionMode?: PermissionMode | undefined;
  readonly prompt?: string | undefined;
  readonly attachments?: readonly AcpAttachmentInput[] | undefined;
  readonly quotes?: readonly StepQuote[] | undefined;
}

export interface AcpSendMessageInput {
  readonly conversationId: string;
  readonly content: string;
  readonly model?: string | undefined;
  readonly effort?: string | undefined;
  readonly attachments?: readonly AcpAttachmentInput[] | undefined;
  readonly quotes?: readonly StepQuote[] | undefined;
}

export interface AcpRollbackResult {
  readonly conversationId: string;
  readonly rolledBackToStepIndex: number;
  readonly restoredText: string | null;
  readonly steps: readonly TranscriptStep[];
}

export class AcpRollbackUnavailableError extends Error {
  public constructor(message: string) {
    super(message);
    this.name = "AcpRollbackUnavailableError";
  }
}

export interface AcpUpdateConversationInput {
  readonly title?: string | undefined;
  readonly pinned?: boolean | undefined;
  readonly starred?: boolean | undefined;
  readonly archived?: boolean | undefined;
}

export interface AcpElicitationQuestion {
  readonly id: string;
  readonly question: string;
  readonly options: readonly string[];
  readonly isMultiSelect: boolean;
}

export type AcpBridgeEvent =
  | {
      readonly type: "transcript.step";
      readonly conversationId: string;
      readonly step: TranscriptStep;
    }
  | {
      readonly type: "transcript.reset";
      readonly conversationId: string;
      readonly steps: readonly TranscriptStep[];
      readonly latestStepIndex: number;
    }
  | {
      readonly type: "conversation.state";
      readonly conversationId: string;
      readonly runState: RunState;
      readonly activityPhase: ActivityPhase;
      readonly activeBackgroundTaskCount: number;
      readonly permissionMode: PermissionMode;
      readonly contextUsage: ContextUsage | null;
      readonly title: string | null;
      readonly awaitingDesktopInput: boolean;
      readonly updatedAt: string;
    }
  | {
      readonly type: "acp.delta";
      readonly conversationId: string;
      readonly channel: "text" | "thinking";
      readonly delta: string;
    }
  | {
      readonly type: "acp.tool_call";
      readonly conversationId: string;
      readonly toolCallId: string;
      readonly name: string;
      readonly status: "running" | "done" | "error";
      readonly summary: string | null;
      readonly diffPreview: string | null;
    }
  | {
      readonly type: "acp.permission_request";
      readonly conversationId: string;
      readonly requestId: string;
      readonly toolName: string;
      readonly summary: string;
      readonly commandOrPath: string | null;
    }
  | {
      readonly type: "acp.elicitation_request";
      readonly conversationId: string;
      readonly requestId: string;
      readonly questions: readonly AcpElicitationQuestion[];
    };

export class AcpNotFoundError extends Error {
  public constructor(message: string) {
    super(message);
    this.name = "AcpNotFoundError";
  }
}

export interface AcpTurnSnapshot {
  readonly text: string;
  readonly thinking: string;
  readonly toolCalls: readonly ToolCallItem[];
}

export interface AcpSessionRecoveryState {
  readonly activeTurn: AcpTurnSnapshot | null;
  readonly pendingPermissions: readonly {
    readonly requestId: string;
    readonly toolName: string;
    readonly summary: string;
    readonly commandOrPath: string | null;
  }[];
  readonly pendingElicitations: readonly {
    readonly requestId: string;
    readonly questions: readonly AcpElicitationQuestion[];
  }[];
}

export interface AcpConversationsDelta {
  readonly upserted: readonly ConversationSummary[];
  readonly deletedIds: readonly string[];
}

const MAX_INLINE_IMAGE_BYTES = 6 * 1024 * 1024;
const SESSION_NEW_TIMEOUT_MS = 30_000;
const SESSION_FORK_TIMEOUT_MS = 6_000;
const SEND_MESSAGE_FORK_WAIT_MS = 1_200;
const MAX_ROLLBACK_CHECKPOINTS = 8;
const DEFAULT_BACKGROUND_SETTLE_MS = 1_500;
const PERSIST_DEBOUNCE_MS = 2_000;
const DISCOVERY_HYDRATE_CONCURRENCY = 4;

interface PendingPermission {
  readonly requestId: string;
  readonly conversationId: string;
  readonly rpcId: string | number;
  readonly toolName: string;
  readonly toolKind: string;
  readonly summary: string;
  readonly commandOrPath: string | null;
  readonly optionIds: {
    readonly allowOnce?: string | undefined;
    readonly allowAlways?: string | undefined;
    readonly rejectOnce?: string | undefined;
  };
}

interface PendingElicitation {
  readonly requestId: string;
  readonly conversationId: string;
  readonly rpcId: string | number;
  readonly questions: readonly AcpElicitationQuestion[];
}

interface ActiveTurnAccumulator {
  readonly turnId: number;
  text: string;
  thinking: string;
  readonly toolCalls: Map<string, ToolCallItem>;
}

interface RollbackCheckpoint {
  readonly stepIndex: number;
  readonly checkpointSessionId: string | null;
}

interface AcpSessionRecord {
  summary: ConversationSummary;
  acpSessionId: string;
  customTitle?: boolean | undefined;
  readonly steps: TranscriptStep[];
  activeTurn: ActiveTurnAccumulator | null;
  openPromptTurnId: number | null;
  activityPhase: ActivityPhase;
  readonly activeBackgroundTasks: Map<string, BackgroundTaskItem>;
  backgroundSettleTimer: NodeJS.Timeout | null;
  permissionMode: PermissionMode;
  readonly approvedToolKinds: Set<string>;
  contextUsage: ContextUsage | null;
  rollbackCheckpoints: RollbackCheckpoint[];
  pendingNextCheckpointSessionId?: string | null | undefined;
  pendingNextCheckpointPromise?: Promise<string | null> | null | undefined;
  cliBrainSyncedStepCount?: number | undefined;
  nextTurnId: number;
  lastModel: string | null;
  lastEffort: string | null;
  cwd: string;
  additionalDirectories: string[];
  loadedInClient: boolean;
}

interface PersistedAcpSession {
  readonly summary: ConversationSummary;
  readonly acpSessionId?: string | undefined;
  readonly customTitle?: boolean | undefined;
  readonly steps: readonly TranscriptStep[];
  readonly stepsExternalized?: boolean | undefined;
  readonly permissionMode?: PermissionMode | undefined;
  readonly approvedToolKinds?: readonly string[] | undefined;
  readonly contextUsage?: ContextUsage | null | undefined;
  readonly rollbackCheckpoints?: readonly RollbackCheckpoint[] | undefined;
  readonly lastModel?: string | null | undefined;
  readonly lastEffort?: string | null | undefined;
  readonly cwd?: string | undefined;
  readonly additionalDirectories?: readonly string[] | undefined;
}

export interface AcpTurnErrorEvent {
  readonly conversationId: string;
  readonly message: string;
  readonly isQuotaError: boolean;
}

export interface AcpEngineOptions {
  readonly projectsDir?: string | undefined;
  readonly defaultCwd?: string | undefined;
  readonly extraAllowedCwds?: readonly string[] | undefined;
  readonly transportFactory?: AcpTransportFactory | undefined;
  readonly client?: AcpClient | undefined;
  readonly idleTimeoutMs?: number | undefined;
  readonly storageFilePath?: string | undefined;
  readonly mediaDir?: string | undefined;
  readonly cliBrainDir?: string | undefined;
  readonly backgroundSettleMs?: number | undefined;
  readonly transcriptStore?: import("../liveAgy2/transcriptReader.js").TranscriptStore | undefined;
}

const QUOTA_ERROR_RE =
  /RESOURCE_EXHAUSTED|quota|rate[\s_-]*limit|429|cooldown|5h\s+limit|usage\s+limit|limit\s+reached/i;

export function isQuotaErrorMessage(message: string): boolean {
  return QUOTA_ERROR_RE.test(message);
}

function asString(value: unknown): string | null {
  return typeof value === "string" && value.length > 0 ? value : null;
}

function asRecord(value: unknown): Record<string, unknown> | null {
  return value && typeof value === "object" && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : null;
}

function extractTextBlock(value: unknown): string | null {
  if (typeof value === "string") {
    return value;
  }
  const obj = asRecord(value);
  if (!obj) {
    return null;
  }
  if (typeof obj.text === "string") {
    return obj.text;
  }
  const content = asRecord(obj.content);
  if (content && typeof content.text === "string") {
    return content.text;
  }
  return null;
}

function normalizeToolStatus(raw: unknown): "running" | "done" | "error" {
  if (typeof raw !== "string") {
    return "running";
  }
  const lower = raw.toLowerCase();
  if (lower === "completed" || lower === "done" || lower === "succeeded") {
    return "done";
  }
  if (lower === "failed" || lower === "error" || lower === "denied") {
    return "error";
  }
  return "running";
}

function formatToolKindLabel(kind: string | null): string | null {
  if (!kind) {
    return null;
  }
  switch (kind.toLowerCase()) {
    case "execute":
      return "Run Command";
    case "edit":
      return "Edit File";
    case "write":
      return "Write File";
    case "delete":
      return "Delete File";
    case "read":
      return "Read File";
    case "search":
      return "Search";
    case "fetch":
      return "Network Request";
    default:
      return kind.length <= 48 ? kind : null;
  }
}

function formatPermissionFields(params: Record<string, unknown>): {
  toolName: string;
  summary: string;
  commandOrPath: string | null;
} {
  const toolCall = asRecord(params.toolCall) ?? {};
  const rawKind = asString(toolCall.kind);
  const rawTitle = asString(toolCall.title)?.trim() ?? null;
  const rawParamTool = asString(params.toolName)?.trim() ?? null;
  const rawParamSummary = asString(params.summary)?.trim() ?? null;
  const extractedTarget = extractCommandOrPath(params)?.trim() ?? null;

  const isLongOrMultiline = (text: string | null): boolean =>
    text !== null && (text.length > 64 || text.includes("\n"));

  const commandOrPath =
    extractedTarget ?? (isLongOrMultiline(rawTitle) ? rawTitle : null);

  const kindLabel = formatToolKindLabel(rawKind);
  const shortTitle =
    rawTitle &&
    !isLongOrMultiline(rawTitle) &&
    rawTitle !== commandOrPath
      ? rawTitle
      : null;

  const toolName =
    shortTitle ??
    (rawParamTool && !isLongOrMultiline(rawParamTool) ? rawParamTool : null) ??
    kindLabel ??
    "Tool Permission";

  const candidateSummary = rawParamSummary ?? shortTitle;
  let summary: string;
  if (
    candidateSummary &&
    !isLongOrMultiline(candidateSummary) &&
    candidateSummary !== commandOrPath &&
    candidateSummary !== toolName
  ) {
    summary = candidateSummary;
  } else if (rawKind?.toLowerCase() === "execute") {
    summary = "Allow running this command?";
  } else if (rawKind?.toLowerCase() === "edit" || rawKind?.toLowerCase() === "write") {
    summary = "Allow modifying this file?";
  } else if (rawKind?.toLowerCase() === "delete") {
    summary = "Allow deleting this target?";
  } else {
    summary = `Allow ${toolName}?`;
  }

  return { toolName, summary, commandOrPath };
}

function extractCommandOrPath(params: Record<string, unknown>): string | null {
  const toolCall = asRecord(params.toolCall) ?? params;
  const rawInput = asRecord(toolCall.rawInput) ?? asRecord(toolCall.input) ?? asRecord(toolCall.args);
  if (rawInput) {
    const candidate =
      asString(rawInput.CommandLine) ??
      asString(rawInput.command) ??
      asString(rawInput.Path) ??
      asString(rawInput.path) ??
      asString(rawInput.filePath);
    if (candidate) {
      return candidate;
    }
  }
  const locations = Array.isArray(toolCall.locations) ? toolCall.locations : [];
  const firstLoc = asRecord(locations[0]);
  return firstLoc ? asString(firstLoc.path) : null;
}

function parseElicitationQuestions(params: Record<string, unknown>): AcpElicitationQuestion[] {
  const rawQuestions = Array.isArray(params.questions) ? params.questions : [];
  if (rawQuestions.length > 0) {
    return rawQuestions.map((item, idx) => {
      const obj = asRecord(item) ?? {};
      const opts = Array.isArray(obj.options)
        ? obj.options.map((o) => (typeof o === "string" ? o : String(o)))
        : [];
      return {
        id: asString(obj.id) ?? `q${idx + 1}`,
        question: asString(obj.question) ?? asString(obj.prompt) ?? "Please respond:",
        options: opts,
        isMultiSelect: Boolean(obj.isMultiSelect ?? obj.is_multi_select ?? false),
      };
    });
  }

  const message = asString(params.message) ?? asString(params.prompt) ?? "Agent needs your input:";
  const schema = asRecord(params.requestedSchema);
  const properties = schema ? asRecord(schema.properties) : null;
  if (properties) {
    return Object.entries(properties).map(([key, propValue]) => {
      const prop = asRecord(propValue) ?? {};
      const enumOpts = Array.isArray(prop.enum)
        ? prop.enum.map((o) => String(o))
        : [];
      return {
        id: key,
        question: asString(prop.description) ?? asString(prop.title) ?? message,
        options: enumOpts,
        isMultiSelect: prop.type === "array",
      };
    });
  }

  return [
    {
      id: "answer",
      question: message,
      options: [],
      isMultiSelect: false,
    },
  ];
}

function normalizePermissionToolKind(
  params: Record<string, unknown>,
  fallbackToolName: string,
): string {
  const toolCall = asRecord(params.toolCall) ?? {};
  const rawKind = asString(toolCall.kind)?.trim().toLowerCase();
  if (rawKind) {
    return rawKind;
  }
  const cleanName = fallbackToolName.trim().toLowerCase();
  if (cleanName.includes("command") || cleanName.includes("shell") || cleanName.includes("exec")) {
    return "execute";
  }
  if (cleanName.includes("edit") || cleanName.includes("write") || cleanName.includes("file")) {
    return "edit";
  }
  if (cleanName.includes("delete") || cleanName.includes("remove")) {
    return "delete";
  }
  return cleanName.slice(0, 48) || "tool";
}

function isBackgroundToolCall(
  name: string,
  rawInput: Record<string, unknown> | null,
): boolean {
  const lower = name.trim().toLowerCase();
  if (
    lower === "schedule" ||
    lower === "run schedule" ||
    lower.endsWith("/schedule") ||
    lower.includes("schedule")
  ) {
    return true;
  }
  if (rawInput && Boolean(rawInput.IsDaemon ?? rawInput.isDaemon)) {
    return true;
  }
  return false;
}

function parsePositiveInt(value: unknown): number | null {
  if (typeof value === "number" && Number.isFinite(value) && value > 0) {
    return Math.round(value);
  }
  if (typeof value === "string") {
    const parsed = Number(value.trim());
    if (Number.isFinite(parsed) && parsed > 0) {
      return Math.round(parsed);
    }
  }
  return null;
}

function buildBackgroundTaskFromUpdate(
  toolCallId: string,
  name: string,
  status: "running" | "done" | "error",
  rawInput: Record<string, unknown> | null,
  summary: string | null,
  existing: BackgroundTaskItem | undefined,
): BackgroundTaskItem {
  const durationSeconds =
    parsePositiveInt(rawInput?.DurationSeconds ?? rawInput?.durationSeconds) ??
    existing?.durationSeconds ??
    null;
  const cronExpression =
    asString(rawInput?.CronExpression) ??
    asString(rawInput?.cronExpression) ??
    existing?.cronExpression ??
    null;
  const isDaemon = Boolean(rawInput?.IsDaemon ?? rawInput?.isDaemon);
  const promptPreview =
    asString(rawInput?.Prompt) ??
    asString(rawInput?.prompt) ??
    existing?.summary ??
    summary ??
    null;
  const kind: BackgroundTaskKind = isDaemon
    ? "daemon"
    : cronExpression
      ? "cron"
      : name.toLowerCase().includes("schedule")
        ? "schedule"
        : "command";
  const title = cronExpression
    ? `Cron (${cronExpression})`
    : isDaemon
      ? "Background Daemon"
      : kind === "schedule"
        ? "Scheduled Timer"
        : name;
  const startedAt = existing?.startedAt ?? new Date().toISOString();
  const firesAt =
    existing?.firesAt ??
    (durationSeconds !== null
      ? new Date(Date.parse(startedAt) + durationSeconds * 1000).toISOString()
      : null);

  return {
    id: toolCallId,
    kind,
    title,
    status,
    summary: promptPreview,
    durationSeconds,
    cronExpression,
    startedAt,
    firesAt,
  };
}

function inferAcpMediaMime(fileName: string): string {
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

const SESSION_LIST_TIMEOUT_MS = 90_000;
const SESSION_LIST_MAX_PAGES = 5;
const AUTOMATION_PROMPT_PREFIX_RE =
  /^#\s*(?:Crowd-Control\b|Post-Fork Dispatch\b|Direct Crow Dispatch\b|Raven\b)|^SCOUT_STATUS:/i;

function decodePathSafely(rawPath: string): string {
  if (!rawPath.includes("%")) {
    return rawPath;
  }
  try {
    return decodeURIComponent(rawPath);
  } catch {
    return rawPath;
  }
}

function normalizeCwdForResume(rawPath: string): string {
  let cleaned = decodePathSafely(rawPath).trim().replace(/\\/g, "/");
  if (/^\/[A-Za-z]:\//.test(cleaned)) {
    cleaned = cleaned.slice(1);
  }
  if (cleaned.length > 3 && cleaned.endsWith("/")) {
    cleaned = cleaned.replace(/\/+$/, "");
  }
  return cleaned;
}

function normalizeComparablePath(rawPath: string): string {
  const normalized = normalizeCwdForResume(rawPath);
  if (/^[A-Za-z]:\//.test(normalized) || process.platform === "win32") {
    return normalized.toLowerCase();
  }
  return normalized;
}

function isScratchOrBrainCwd(comparableCwd: string): boolean {
  const lower = comparableCwd.toLowerCase();
  return (
    lower.includes("/.gemini/antigravity/brain/") ||
    lower.endsWith("/.gemini/antigravity/brain") ||
    lower.includes("/.gemini/antigravity-cli/brain/") ||
    lower.endsWith("/.gemini/antigravity-cli/brain")
  );
}

function isPocketAgySidecarCwd(
  comparableCwd: string,
  comparableDefaultCwd: string,
): boolean {
  const lower = comparableCwd.toLowerCase();
  if (
    lower.includes("/.gemini/config/sidecars/pocket-agy") ||
    lower.endsWith("/pocket-agy-bridge")
  ) {
    return true;
  }
  return comparableDefaultCwd.length > 0 && comparableCwd === comparableDefaultCwd;
}

function resolveProjectIdForCwd(
  comparableCwd: string,
  projects: readonly ProjectItem[],
): string | null {
  let bestProjectId: string | null = null;
  let bestLength = -1;
  for (const project of projects) {
    for (const folder of project.folders) {
      const comparableFolder = normalizeComparablePath(folder);
      if (!comparableFolder) {
        continue;
      }
      const isMatch =
        comparableCwd === comparableFolder ||
        comparableCwd.startsWith(`${comparableFolder}/`);
      if (isMatch && comparableFolder.length > bestLength) {
        bestLength = comparableFolder.length;
        bestProjectId = project.id;
      }
    }
  }
  return bestProjectId;
}

function isInternalOrAutomationAcpSession(
  comparableCwd: string,
  title: string | null,
  firstUserText: string | null,
): boolean {
  if (isScratchOrBrainCwd(comparableCwd)) {
    return true;
  }
  if (title && AUTOMATION_PROMPT_PREFIX_RE.test(title.trim())) {
    return true;
  }
  if (firstUserText && AUTOMATION_PROMPT_PREFIX_RE.test(firstUserText.trim())) {
    return true;
  }
  return false;
}

/**
 * Secondary opt-in Interactive ACP engine backed by official `agy acp` (ACP v1 JSON-RPC over stdio).
 */
export class AcpEngine implements EngineAdapter {
  public readonly kind = "acp" as const;
  public readonly capabilities = ACP_CAPABILITIES;

  private readonly projectsDir: string | undefined;
  private readonly defaultCwd: string;
  private readonly extraAllowedComparableCwds: readonly string[];
  private readonly client: AcpClient;
  private readonly idleTimeoutMs: number;
  private readonly storageFilePath: string | undefined;
  private readonly mediaDir: string | undefined;
  private readonly cliBrainDir: string | undefined;
  private readonly transcriptStore:
    | import("../liveAgy2/transcriptReader.js").TranscriptStore
    | undefined;
  private readonly backgroundSettleMs: number;
  private readonly sessions = new Map<string, AcpSessionRecord>();
  private readonly acpSessionIdToConvId = new Map<string, string>();
  private readonly deletedSessionIds = new Set<string>();
  private readonly pendingPermissions = new Map<string, PendingPermission>();
  private readonly pendingElicitations = new Map<string, PendingElicitation>();
  private readonly rehydratingSessions = new Set<string>();
  private readonly listeners = new Set<(event: AcpBridgeEvent) => void>();
  private readonly deltaListeners = new Set<(delta: AcpConversationsDelta) => void>();
  private readonly readyListeners = new Set<(conversationId: string) => void>();
  private readonly turnErrorListeners = new Set<(event: AcpTurnErrorEvent) => void>();
  private readonly observedAvailableModelIds = new Set<string>();
  private readonly observedConfigModelValues = new Set<string>();
  private readonly observedThoughtLevels = new Set<string>();
  private idleTimer: NodeJS.Timeout | null = null;
  private persistDebounceTimer: NodeJS.Timeout | null = null;
  private persistDirty = false;
  private persistChain: Promise<void> = Promise.resolve();
  private discoveryInFlight: Promise<number> | null = null;
  private loaded = false;

  public constructor(options: AcpEngineOptions = {}) {
    this.projectsDir = options.projectsDir;
    this.defaultCwd = options.defaultCwd ?? process.cwd();
    this.extraAllowedComparableCwds = (options.extraAllowedCwds ?? [])
      .map((p) => normalizeComparablePath(p))
      .filter((p) => p.length > 0);
    this.client = options.client ?? new AcpClient(options.transportFactory);
    this.idleTimeoutMs = Math.max(0, options.idleTimeoutMs ?? 0);
    this.storageFilePath = options.storageFilePath;
    this.mediaDir =
      options.mediaDir ??
      (options.storageFilePath
        ? path.join(path.dirname(options.storageFilePath), "acp-media")
        : undefined);
    this.cliBrainDir = options.cliBrainDir;
    this.transcriptStore = options.transcriptStore;
    this.backgroundSettleMs = Math.max(
      50,
      options.backgroundSettleMs ?? DEFAULT_BACKGROUND_SETTLE_MS,
    );

    this.client.setNotificationHandler((method, params) => {
      this.handleNotification(method, params);
    });
    this.client.setServerRequestHandler((id, method, params) => {
      this.handleServerRequest(id, method, params);
    });
    this.client.setCloseHandler((err) => {
      this.handleTransportClosed(err);
    });
  }

  public async load(): Promise<void> {
    if (this.loaded || !this.storageFilePath) {
      this.loaded = true;
      return;
    }
    this.loaded = true;
    try {
      const raw = await fs.readFile(this.storageFilePath, "utf8");
      const parsed = JSON.parse(raw) as {
        sessions?: PersistedAcpSession[];
        deletedIds?: unknown;
      };
      if (Array.isArray(parsed.deletedIds)) {
        for (const id of parsed.deletedIds) {
          if (typeof id === "string" && id.trim().length > 0) {
            this.deletedSessionIds.add(id.trim());
          }
        }
      }
      if (!Array.isArray(parsed.sessions)) {
        return;
      }
      for (const item of parsed.sessions) {
        if (!item?.summary?.id || this.sessions.has(item.summary.id)) {
          continue;
        }
        const permissionMode: PermissionMode =
          item.permissionMode === "auto" || item.permissionMode === "turbo"
            ? item.permissionMode
            : "request_review";
        const acpSessionId = item.acpSessionId || item.summary.id;
        const summary: ConversationSummary = {
          ...item.summary,
          engine: "acp",
          runState: "RUN_STATE_IDLE",
          activityPhase: "idle",
          activeBackgroundTaskCount: 0,
          permissionMode,
          contextUsage: item.contextUsage ?? null,
          capabilities: ACP_CAPABILITIES,
        };
        let hydratedSteps: TranscriptStep[] = Array.isArray(item.steps)
          ? [...item.steps]
          : [];
        let cliBrainSyncedStepCount: number | undefined;
        if (
          item.stepsExternalized === true &&
          hydratedSteps.length === 0 &&
          this.cliBrainDir
        ) {
          hydratedSteps = await this.readCliBrainSteps(acpSessionId);
          cliBrainSyncedStepCount = hydratedSteps.length;
        }
        const record: AcpSessionRecord = {
          summary,
          acpSessionId,
          customTitle: item.customTitle === true,
          steps: hydratedSteps,
          cliBrainSyncedStepCount,
          activeTurn: null,
          openPromptTurnId: null,
          activityPhase: "idle",
          activeBackgroundTasks: new Map(),
          backgroundSettleTimer: null,
          permissionMode,
          approvedToolKinds: new Set(
            Array.isArray(item.approvedToolKinds) ? item.approvedToolKinds : [],
          ),
          contextUsage: item.contextUsage ?? null,
          rollbackCheckpoints: Array.isArray(item.rollbackCheckpoints)
            ? [...item.rollbackCheckpoints]
            : [],
          nextTurnId: 1,
          lastModel: item.lastModel ?? null,
          lastEffort: item.lastEffort ?? null,
          cwd: item.cwd || this.defaultCwd,
          additionalDirectories: Array.isArray(item.additionalDirectories)
            ? [...item.additionalDirectories]
            : [],
          loadedInClient: false,
        };
        this.sessions.set(summary.id, record);
        this.acpSessionIdToConvId.set(acpSessionId, summary.id);
      }
    } catch {
      // No persisted sessions yet or invalid JSON; start empty
    }
  }

  /**
   * Discovers existing user Interactive ACP sessions from official `agy acp` `session/list`
   * and hydrates their folded transcripts and context usage from `~/.gemini/antigravity-cli/brain/<id>/`.
   * Skips scratch test sessions, Crowd-Control automation sessions, rollback checkpoints,
   * empty sessions, and explicitly deleted sessions.
   */
  public async discoverCliSessions(): Promise<number> {
    if (!this.cliBrainDir) {
      return 0;
    }
    if (this.discoveryInFlight) {
      return this.discoveryInFlight;
    }
    this.discoveryInFlight = this.runCliSessionDiscovery().finally(() => {
      this.discoveryInFlight = null;
      this.scheduleIdleReap();
    });
    return this.discoveryInFlight;
  }

  private async runCliSessionDiscovery(): Promise<number> {
    if (!this.cliBrainDir) {
      return 0;
    }

    const listedEntries: Record<string, unknown>[] = [];
    let cursor: string | undefined;
    for (let page = 0; page < SESSION_LIST_MAX_PAGES; page += 1) {
      const params: Record<string, unknown> = cursor ? { cursor } : {};
      const res = await this.client.request<Record<string, unknown>>(
        "session/list",
        params,
        SESSION_LIST_TIMEOUT_MS,
      );
      const pageSessions = Array.isArray(res?.sessions) ? res.sessions : [];
      for (const item of pageSessions) {
        const rec = asRecord(item);
        if (rec) {
          listedEntries.push(rec);
        }
      }
      const nextCursor = asString(res?.nextCursor) ?? asString(res?.next_cursor);
      if (!nextCursor || nextCursor === cursor) {
        break;
      }
      cursor = nextCursor;
    }

    if (listedEntries.length === 0) {
      return 0;
    }

    const knownCheckpointIds = new Set<string>();
    for (const record of this.sessions.values()) {
      for (const cp of record.rollbackCheckpoints) {
        if (cp.checkpointSessionId) {
          knownCheckpointIds.add(cp.checkpointSessionId);
        }
      }
    }

    const projects = this.projectsDir ? await loadProjects(this.projectsDir) : [];
    const comparableDefaultCwd = normalizeComparablePath(this.defaultCwd);
    const discoveredSummaries: ConversationSummary[] = [];

    const candidateEntries: Array<{
      readonly sessionId: string;
      readonly resumeCwd: string;
      readonly comparableCwd: string;
      readonly rawTitle: string | null;
      readonly projectId: string | null;
      readonly updatedAtRaw: string | null;
    }> = [];

    for (const entry of listedEntries) {
      const sessionId = asString(entry.sessionId) ?? asString(entry.session_id);
      if (
        !sessionId ||
        this.sessions.has(sessionId) ||
        this.acpSessionIdToConvId.has(sessionId) ||
        this.deletedSessionIds.has(sessionId) ||
        knownCheckpointIds.has(sessionId)
      ) {
        continue;
      }

      const rawCwd = asString(entry.cwd) ?? "";
      const resumeCwd = rawCwd ? normalizeCwdForResume(rawCwd) : this.defaultCwd;
      const comparableCwd = normalizeComparablePath(resumeCwd);
      const rawTitle = asString(entry.title)?.trim() ?? null;

      if (isInternalOrAutomationAcpSession(comparableCwd, rawTitle, null)) {
        continue;
      }

      const projectId = resolveProjectIdForCwd(comparableCwd, projects);
      const isPocketAgyUnassigned = isPocketAgySidecarCwd(
        comparableCwd,
        comparableDefaultCwd,
      );
      const isExtraAllowed = this.extraAllowedComparableCwds.some(
        (allowed) =>
          comparableCwd === allowed || comparableCwd.startsWith(`${allowed}/`),
      );
      if (projectId === null && !isPocketAgyUnassigned && !isExtraAllowed) {
        continue;
      }

      candidateEntries.push({
        sessionId,
        resumeCwd,
        comparableCwd,
        rawTitle,
        projectId,
        updatedAtRaw: asString(entry.updatedAt) ?? asString(entry.updated_at),
      });
    }

    let cursorIdx = 0;
    const workerCount = Math.min(
      DISCOVERY_HYDRATE_CONCURRENCY,
      candidateEntries.length,
    );
    await Promise.all(
      Array.from({ length: workerCount }, async () => {
        while (cursorIdx < candidateEntries.length) {
          const item = candidateEntries[cursorIdx]!;
          cursorIdx += 1;
          const steps = await this.readCliBrainSteps(item.sessionId);
          if (steps.length === 0) {
            continue;
          }

          const firstUserStep = steps.find((s) => s.role === "user");
          if (
            isInternalOrAutomationAcpSession(
              item.comparableCwd,
              item.rawTitle,
              firstUserStep?.content ?? null,
            )
          ) {
            continue;
          }

          const contextUsage = extractLatestContextUsage(steps);
          const now = new Date().toISOString();
          const createdAt = steps[0]?.createdAt || item.updatedAtRaw || now;
          const updatedAt =
            item.updatedAtRaw ?? steps[steps.length - 1]?.createdAt ?? now;
          const resolvedTitle =
            item.rawTitle ||
            firstUserStep?.content?.trim().slice(0, 60) ||
            "Interactive ACP Session";
          let lastModel: string | null = null;
          for (let i = steps.length - 1; i >= 0; i -= 1) {
            const m = steps[i]?.model;
            if (m) {
              lastModel = m;
              break;
            }
          }

          const summary: ConversationSummary = {
            id: item.sessionId,
            engine: "acp",
            projectId: item.projectId,
            title: resolvedTitle,
            summary: firstUserStep?.content?.trim().slice(0, 140) || null,
            runState: "RUN_STATE_IDLE",
            activityPhase: "idle",
            activeBackgroundTaskCount: 0,
            permissionMode: "request_review",
            contextUsage,
            pinned: false,
            starred: false,
            archived: false,
            createdAt,
            updatedAt,
            capabilities: ACP_CAPABILITIES,
          };

          const record: AcpSessionRecord = {
            summary,
            acpSessionId: item.sessionId,
            steps,
            cliBrainSyncedStepCount: steps.length,
            activeTurn: null,
            openPromptTurnId: null,
            activityPhase: "idle",
            activeBackgroundTasks: new Map(),
            backgroundSettleTimer: null,
            permissionMode: "request_review",
            approvedToolKinds: new Set(),
            contextUsage,
            rollbackCheckpoints: [],
            nextTurnId: 1,
            lastModel,
            lastEffort: null,
            cwd: item.resumeCwd,
            additionalDirectories: [],
            loadedInClient: false,
          };

          if (
            !this.sessions.has(item.sessionId) &&
            !this.acpSessionIdToConvId.has(item.sessionId)
          ) {
            this.sessions.set(item.sessionId, record);
            this.acpSessionIdToConvId.set(item.sessionId, item.sessionId);
            discoveredSummaries.push(summary);
          }
        }
      }),
    );

    if (discoveredSummaries.length > 0) {
      this.emitDelta({ upserted: discoveredSummaries, deletedIds: [] });
      this.schedulePersist();
    }

    return discoveredSummaries.length;
  }

  private async readCliBrainSteps(sessionId: string): Promise<TranscriptStep[]> {
    if (!this.cliBrainDir) {
      return [];
    }
    try {
      if (this.transcriptStore) {
        const snap = await this.transcriptStore.readSnapshot(
          this.cliBrainDir,
          sessionId,
        );
        return [...snap.steps];
      }
      const rawSteps = await readTranscript(this.cliBrainDir, sessionId);
      return foldToolResultSteps(rawSteps);
    } catch {
      return [];
    }
  }

  public resolveConversationId(idOrAcpSessionId: string): string | null {
    if (this.sessions.has(idOrAcpSessionId)) {
      return idOrAcpSessionId;
    }
    const mapped = this.acpSessionIdToConvId.get(idOrAcpSessionId);
    return mapped && this.sessions.has(mapped) ? mapped : null;
  }

  public getAcpSessionId(conversationId: string): string | null {
    const canonicalId = this.resolveConversationId(conversationId);
    return canonicalId ? this.sessions.get(canonicalId)?.acpSessionId ?? null : null;
  }

  public onSessionReady(listener: (conversationId: string) => void): () => void {
    this.readyListeners.add(listener);
    return () => {
      this.readyListeners.delete(listener);
    };
  }

  public onTurnError(listener: (event: AcpTurnErrorEvent) => void): () => void {
    this.turnErrorListeners.add(listener);
    return () => {
      this.turnErrorListeners.delete(listener);
    };
  }

  public isForegroundBusy(conversationId: string): boolean {
    const canonicalId = this.resolveConversationId(conversationId);
    const record = canonicalId ? this.sessions.get(canonicalId) : undefined;
    return record?.activityPhase === "foreground_busy";
  }

  public getLastModel(conversationId: string): string | null {
    const canonicalId = this.resolveConversationId(conversationId);
    return canonicalId ? this.sessions.get(canonicalId)?.lastModel ?? null : null;
  }

  public getPendingCounts(conversationId: string): {
    permissions: number;
    elicitations: number;
  } {
    const canonicalId = this.resolveConversationId(conversationId) ?? conversationId;
    let permissions = 0;
    for (const perm of this.pendingPermissions.values()) {
      if (perm.conversationId === canonicalId) permissions += 1;
    }
    let elicitations = 0;
    for (const elicit of this.pendingElicitations.values()) {
      if (elicit.conversationId === canonicalId) elicitations += 1;
    }
    return { permissions, elicitations };
  }

  public getTranscriptWithActiveTurn(conversationId: string): TranscriptStep[] {
    const canonicalId = this.resolveConversationId(conversationId) ?? conversationId;
    const base = this.getTranscript(canonicalId);
    const record = this.sessions.get(canonicalId);
    if (!record?.activeTurn) {
      return base;
    }
    const turn = record.activeTurn;
    if (
      turn.text.length === 0 &&
      turn.thinking.length === 0 &&
      turn.toolCalls.size === 0
    ) {
      return base;
    }
    return [
      ...base,
      {
        stepIndex: this.nextStepIndex(record),
        role: "assistant",
        type: "PLANNER_RESPONSE",
        status: "RUNNING",
        createdAt: new Date().toISOString(),
        model: record.lastModel,
        content: turn.text.length > 0 ? turn.text : null,
        thinking: turn.thinking.length > 0 ? turn.thinking : null,
        toolCalls: Array.from(turn.toolCalls.values()),
      },
    ];
  }

  /**
   * Ensures an Interactive ACP room session exists in memory before timer/hop/summon delivery.
   * Fast-paths via direct `cliBrainDir/<roomId>` fs.stat (<2ms) before ever falling back to
   * slow `discoverCliSessions()` (`session/list`).
   */
  public async ensureRoomSession(
    roomId: string,
    fallbackCwd: string,
    fallbackTitle?: string | undefined,
  ): Promise<"ready" | "not_found"> {
    if (this.resolveConversationId(roomId)) {
      return "ready";
    }
    if (this.deletedSessionIds.has(roomId)) {
      return "not_found";
    }

    // Fast path: probe cliBrainDir/<roomId> directly before triggering 90s session/list RPC
    if (this.cliBrainDir) {
      const brainPath = path.resolve(this.cliBrainDir, roomId);
      let brainDirExists = false;
      try {
        const stat = await fs.stat(brainPath);
        brainDirExists = stat.isDirectory();
      } catch {
        brainDirExists = false;
      }

      if (brainDirExists) {
        const steps = await this.readCliBrainSteps(roomId);
        const contextUsage = extractLatestContextUsage(steps);
        const projects = this.projectsDir ? await loadProjects(this.projectsDir) : [];
        const resumeCwd = normalizeCwdForResume(fallbackCwd || this.defaultCwd);
        const projectId = resolveProjectIdForCwd(
          normalizeComparablePath(resumeCwd),
          projects,
        );
        const firstUserStep = steps.find((s) => s.role === "user");
        let lastModel: string | null = null;
        for (let i = steps.length - 1; i >= 0; i -= 1) {
          if (steps[i]?.model) {
            lastModel = steps[i]!.model;
            break;
          }
        }
        const now = new Date().toISOString();
        const summary: ConversationSummary = {
          id: roomId,
          engine: "acp",
          projectId,
          title:
            fallbackTitle?.trim() ||
            firstUserStep?.content?.trim().slice(0, 60) ||
            "Interactive ACP Session",
          summary: firstUserStep?.content?.trim().slice(0, 140) || null,
          runState: "RUN_STATE_IDLE",
          activityPhase: "idle",
          activeBackgroundTaskCount: 0,
          permissionMode: "request_review",
          contextUsage,
          pinned: false,
          starred: false,
          archived: false,
          createdAt: steps[0]?.createdAt ?? now,
          updatedAt: steps[steps.length - 1]?.createdAt ?? now,
          capabilities: ACP_CAPABILITIES,
        };
        const record: AcpSessionRecord = {
          summary,
          acpSessionId: roomId,
          steps,
          cliBrainSyncedStepCount: steps.length,
          activeTurn: null,
          openPromptTurnId: null,
          activityPhase: "idle",
          activeBackgroundTasks: new Map(),
          backgroundSettleTimer: null,
          permissionMode: "request_review",
          approvedToolKinds: new Set(),
          contextUsage,
          rollbackCheckpoints: [],
          nextTurnId: 1,
          lastModel,
          lastEffort: null,
          cwd: resumeCwd,
          additionalDirectories: [],
          loadedInClient: false,
        };
        this.sessions.set(roomId, record);
        this.acpSessionIdToConvId.set(roomId, roomId);
        this.emitDelta({ upserted: [summary], deletedIds: [] });
        this.schedulePersist();
        return "ready";
      }
    }

    // Slow fallback: ask agy acp session/list only if brainDir lookup missed
    try {
      await this.discoverCliSessions();
    } catch {
      // Discovery can fail transiently if agy acp is offline
    }
    return this.resolveConversationId(roomId) ? "ready" : "not_found";
  }

  public getActiveBackgroundTasks(conversationId: string): BackgroundTaskItem[] {
    const canonicalId = this.resolveConversationId(conversationId);
    const record = canonicalId ? this.sessions.get(canonicalId) : undefined;
    if (!record) {
      return [];
    }
    return Array.from(record.activeBackgroundTasks.values());
  }

  public async setPermissionMode(
    conversationId: string,
    mode: PermissionMode,
  ): Promise<ConversationSummary> {
    const record = this.sessions.get(conversationId);
    if (!record) {
      throw new AcpNotFoundError(
        `ACP session '${conversationId}' was not found.`,
      );
    }
    record.permissionMode = mode;
    record.summary = {
      ...record.summary,
      permissionMode: mode,
      updatedAt: new Date().toISOString(),
    };
    if (record.loadedInClient && this.client.isConnected()) {
      await this.applyPermissionModeToClient(record.acpSessionId, mode);
    }
    if (mode === "turbo") {
      this.autoApproveMatchingPendingPermissions(conversationId, null);
    }
    this.emitState(record);
    this.emitDelta({ upserted: [record.summary], deletedIds: [] });
    this.schedulePersist();
    return record.summary;
  }

  public async openMedia(
    conversationId: string,
    mediaId: string,
  ): Promise<ConversationMediaStream> {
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

    if (this.mediaDir) {
      const convMediaDir = path.resolve(this.mediaDir, conversationId);
      const targetPath = path.resolve(convMediaDir, mediaId);
      const rel = path.relative(convMediaDir, targetPath);
      if (!rel || rel.startsWith("..") || path.isAbsolute(rel)) {
        throw new Error(`Forbidden media path: ${mediaId}`);
      }
      try {
        const stat = await fs.stat(targetPath);
        if (stat.isFile()) {
          const etag = `W/"acp-media-${stat.size}-${Math.floor(stat.mtimeMs)}"`;
          return {
            fileName: mediaId,
            mimeType: inferAcpMediaMime(mediaId),
            sizeBytes: stat.size,
            etag,
            createReadStream: () => fsSync.createReadStream(targetPath),
          };
        }
      } catch (err) {
        if ((err as NodeJS.ErrnoException).code !== "ENOENT") {
          throw err;
        }
      }
    }

    // Fall back to CLI brain `.user_uploaded/` directory for hydrated or CLI-backed ACP sessions
    if (this.cliBrainDir) {
      const record = this.sessions.get(conversationId);
      const candidateIds = new Set<string>();
      if (record?.acpSessionId) {
        candidateIds.add(record.acpSessionId);
      }
      candidateIds.add(conversationId);
      for (const sid of candidateIds) {
        try {
          return await openLiveConversationMedia(this.cliBrainDir, sid, mediaId);
        } catch (err) {
          if ((err as NodeJS.ErrnoException).code !== "ENOENT") {
            throw err;
          }
        }
      }
    }

    throw new AcpNotFoundError(
      `Media '${mediaId}' for ACP session '${conversationId}' was not found.`,
    );
  }

  public async rollbackToStep(
    conversationId: string,
    targetStepIndex: number,
  ): Promise<AcpRollbackResult> {
    const record = this.sessions.get(conversationId);
    if (!record) {
      throw new AcpNotFoundError(
        `ACP session '${conversationId}' was not found.`,
      );
    }
    const checkpointIdx = record.rollbackCheckpoints.findIndex(
      (cp) => cp.stepIndex === targetStepIndex,
    );
    if (checkpointIdx < 0) {
      throw new AcpRollbackUnavailableError(
        `No rollback checkpoint is available for step ${targetStepIndex}. Checkpoints are retained for the last ${MAX_ROLLBACK_CHECKPOINTS} turns.`,
      );
    }
    const targetCheckpoint = record.rollbackCheckpoints[checkpointIdx]!;
    const targetStep = record.steps.find((s) => s.stepIndex === targetStepIndex);
    const restoredText = targetStep?.content ?? null;

    this.clearBackgroundSettleTimer(record);
    this.clearIdleReap();

    // Cancel any active turn on the old branch before discarding it
    if (record.openPromptTurnId !== null && record.loadedInClient && this.client.isConnected()) {
      this.client.notify("session/cancel", { sessionId: record.acpSessionId });
    }
    this.clearPendingForConversation(conversationId);
    record.activeTurn = null;
    record.openPromptTurnId = null;
    record.activeBackgroundTasks.clear();
    record.activityPhase = "idle";

    const oldAcpSessionId = record.acpSessionId;
    const stalePreFork = record.pendingNextCheckpointSessionId ?? null;
    record.pendingNextCheckpointSessionId = null;
    record.pendingNextCheckpointPromise = null;
    const newerCheckpoints = record.rollbackCheckpoints
      .slice(checkpointIdx + 1)
      .map((cp) => cp.checkpointSessionId)
      .filter((id): id is string => Boolean(id));
    if (stalePreFork) {
      newerCheckpoints.push(stalePreFork);
    }

    let nextAcpSessionId: string;
    if (targetCheckpoint.checkpointSessionId !== null) {
      nextAcpSessionId = targetCheckpoint.checkpointSessionId;
      record.loadedInClient = this.client.isConnected();
    } else {
      // Rolling back to turn 0: spin up a fresh empty ACP session
      const newParams: Record<string, unknown> = {
        cwd: record.cwd || this.defaultCwd,
        mcpServers: [],
      };
      if (record.additionalDirectories.length > 0) {
        newParams.additionalDirectories = record.additionalDirectories;
      }
      const created = await this.client.request<Record<string, unknown>>(
        "session/new",
        newParams,
        SESSION_NEW_TIMEOUT_MS,
      );
      this.captureSessionCapabilities(created);
      nextAcpSessionId =
        asString(created?.sessionId) ??
        asString(created?.session_id) ??
        crypto.randomUUID();
      record.loadedInClient = true;
    }

    // Rebind active ACP session id while keeping stable Pocket Agy conversationId
    this.acpSessionIdToConvId.delete(oldAcpSessionId);
    record.acpSessionId = nextAcpSessionId;
    this.acpSessionIdToConvId.set(nextAcpSessionId, conversationId);

    // Ensure promoted checkpoint is loaded & configured
    await this.ensureSessionLoaded(record);
    await this.syncSessionConfigOptions(
      record.acpSessionId,
      null,
      record.lastModel ?? undefined,
      null,
      record.lastEffort ?? undefined,
    );
    await this.applyPermissionModeToClient(record.acpSessionId, record.permissionMode);

    // Truncate local transcript steps & discard used/newer checkpoints
    const keptSteps = record.steps.filter((s) => s.stepIndex < targetStepIndex);
    record.steps.length = 0;
    record.steps.push(...keptSteps);
    record.rollbackCheckpoints = record.rollbackCheckpoints.slice(0, checkpointIdx);

    const now = new Date().toISOString();
    record.summary = {
      ...record.summary,
      runState: "RUN_STATE_IDLE",
      activityPhase: "idle",
      activeBackgroundTaskCount: 0,
      updatedAt: now,
    };

    // Close discarded branch & superseded fork checkpoints asynchronously
    const sessionsToClose = [oldAcpSessionId, ...newerCheckpoints].filter(
      (id) => id !== nextAcpSessionId,
    );
    for (const staleSid of sessionsToClose) {
      if (this.client.isConnected()) {
        void this.client
          .request("session/close", { sessionId: staleSid }, 5_000)
          .catch(() => undefined);
      }
    }

    const decoratedSteps = this.getTranscript(conversationId);
    const latestStepIndex =
      decoratedSteps.length > 0
        ? decoratedSteps[decoratedSteps.length - 1]!.stepIndex
        : -1;

    this.emit({
      type: "transcript.reset",
      conversationId,
      steps: decoratedSteps,
      latestStepIndex,
    });
    this.emitState(record);
    this.emitDelta({ upserted: [record.summary], deletedIds: [] });
    this.schedulePersist();
    this.scheduleIdleReap();

    return {
      conversationId,
      rolledBackToStepIndex: targetStepIndex,
      restoredText,
      steps: decoratedSteps,
    };
  }

  public isClientConnected(): boolean {
    return this.client.isConnected();
  }

  public isReady(): boolean {
    return true;
  }

  public getObservedAvailableModelIds(): ReadonlySet<string> {
    return this.observedAvailableModelIds;
  }

  public onEvent(listener: (event: AcpBridgeEvent) => void): () => void {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  }

  public onConversationsDelta(
    listener: (delta: AcpConversationsDelta) => void,
  ): () => void {
    this.deltaListeners.add(listener);
    return () => {
      this.deltaListeners.delete(listener);
    };
  }

  public getRecoveryState(conversationId: string): AcpSessionRecoveryState {
    const canonicalId = this.resolveConversationId(conversationId) ?? conversationId;
    const record = this.sessions.get(canonicalId);
    const activeTurn =
      record?.activeTurn &&
      (record.activeTurn.text.length > 0 ||
        record.activeTurn.thinking.length > 0 ||
        record.activeTurn.toolCalls.size > 0)
        ? {
            text: record.activeTurn.text,
            thinking: record.activeTurn.thinking,
            toolCalls: Array.from(record.activeTurn.toolCalls.values()),
          }
        : null;

    const pendingPermissions = Array.from(this.pendingPermissions.values())
      .filter((p) => p.conversationId === canonicalId)
      .map((p) => ({
        requestId: p.requestId,
        toolName: p.toolName,
        summary: p.summary,
        commandOrPath: p.commandOrPath,
      }));

    const pendingElicitations = Array.from(this.pendingElicitations.values())
      .filter((e) => e.conversationId === canonicalId)
      .map((e) => ({
        requestId: e.requestId,
        questions: e.questions,
      }));

    return {
      activeTurn,
      pendingPermissions,
      pendingElicitations,
    };
  }

  public hasSession(conversationId: string): boolean {
    return this.resolveConversationId(conversationId) !== null;
  }

  public getConversation(conversationId: string): ConversationSummary | null {
    const canonicalId = this.resolveConversationId(conversationId);
    return canonicalId ? this.sessions.get(canonicalId)?.summary ?? null : null;
  }

  public getTranscript(
    conversationId: string,
    afterStepIndex: number = -1,
  ): TranscriptStep[] {
    const canonicalId = this.resolveConversationId(conversationId);
    const record = canonicalId ? this.sessions.get(canonicalId) : undefined;
    if (!record) {
      return [];
    }
    const checkpointStepIndices = new Set(
      record.rollbackCheckpoints.map((cp) => cp.stepIndex),
    );
    const list =
      afterStepIndex < 0
        ? record.steps
        : record.steps.filter((s) => s.stepIndex > afterStepIndex);
    return list.map((s) =>
      s.role === "user" && checkpointStepIndices.has(s.stepIndex)
        ? { ...s, canRollback: true }
        : s.canRollback
          ? { ...s, canRollback: false }
          : s,
    );
  }

  public async listConversations(options?: {
    projectId?: string | undefined;
    includeArchived?: boolean | undefined;
    pageSize?: number | undefined;
    pageToken?: string | undefined;
  }): Promise<{ conversations: ConversationSummary[]; nextPageToken: string | null }> {
    const includeArchived = options?.includeArchived ?? false;
    let items = Array.from(this.sessions.values()).map((s) => s.summary);

    if (!includeArchived) {
      items = items.filter((item) => !item.archived);
    }
    if (options?.projectId) {
      items = items.filter((item) => item.projectId === options.projectId);
    }

    items.sort((a, b) => b.updatedAt.localeCompare(a.updatedAt));
    if (options?.pageSize && options.pageSize > 0) {
      items = items.slice(0, options.pageSize);
    }

    return { conversations: items, nextPageToken: null };
  }

  public async createConversation(
    input: AcpCreateConversationInput,
  ): Promise<ConversationSummary> {
    const { cwd, additionalDirectories } = await this.resolveProjectFolders(
      input.projectId,
    );

    const newParams: Record<string, unknown> = {
      cwd,
      mcpServers: [],
    };
    if (additionalDirectories.length > 0) {
      newParams.additionalDirectories = additionalDirectories;
    }

    this.clearIdleReap();
    const result = await this.client.request<Record<string, unknown>>(
      "session/new",
      newParams,
      SESSION_NEW_TIMEOUT_MS,
    );
    this.captureSessionCapabilities(result);
    const sessionId =
      asString(result?.sessionId) ??
      asString(result?.session_id) ??
      crypto.randomUUID();

    await this.syncSessionConfigOptions(sessionId, null, input.model, null, input.effort);
    const permissionMode: PermissionMode = input.permissionMode ?? "request_review";
    if (permissionMode !== "request_review") {
      await this.applyPermissionModeToClient(sessionId, permissionMode);
    }

    const now = new Date().toISOString();
    const initialTitle =
      input.title?.trim() ||
      input.prompt?.trim().slice(0, 60) ||
      "Interactive ACP Session";

    const summary: ConversationSummary = {
      id: sessionId,
      engine: "acp",
      projectId: input.projectId ?? null,
      title: initialTitle,
      summary: input.prompt?.trim() || null,
      runState: "RUN_STATE_IDLE",
      activityPhase: "idle",
      activeBackgroundTaskCount: 0,
      permissionMode,
      contextUsage: null,
      pinned: false,
      starred: false,
      archived: false,
      createdAt: now,
      updatedAt: now,
      capabilities: ACP_CAPABILITIES,
    };

    this.sessions.set(sessionId, {
      summary,
      acpSessionId: sessionId,
      customTitle: Boolean(input.title?.trim()),
      steps: [],
      activeTurn: null,
      openPromptTurnId: null,
      activityPhase: "idle",
      activeBackgroundTasks: new Map(),
      backgroundSettleTimer: null,
      permissionMode,
      approvedToolKinds: new Set(),
      contextUsage: null,
      rollbackCheckpoints: [],
      nextTurnId: 1,
      lastModel: input.model ?? null,
      lastEffort: input.effort ?? null,
      cwd,
      additionalDirectories,
      loadedInClient: true,
    });
    this.acpSessionIdToConvId.set(sessionId, sessionId);
    this.emitDelta({ upserted: [summary], deletedIds: [] });
    this.schedulePersist();

    if (
      (input.prompt && input.prompt.trim().length > 0) ||
      (input.attachments && input.attachments.length > 0)
    ) {
      await this.sendMessage({
        conversationId: sessionId,
        content: input.prompt?.trim() || "Please inspect the attached file(s).",
        model: input.model,
        effort: input.effort,
        attachments: input.attachments,
        quotes: input.quotes,
      });
      return this.sessions.get(sessionId)?.summary ?? summary;
    }

    this.scheduleIdleReap();
    return summary;
  }

  public async sendMessage(input: AcpSendMessageInput): Promise<void> {
    const canonicalId = this.resolveConversationId(input.conversationId);
    const record = canonicalId ? this.sessions.get(canonicalId) : undefined;
    if (!canonicalId || !record) {
      throw new AcpNotFoundError(
        `ACP session '${input.conversationId}' was not found.`,
      );
    }

    this.clearIdleReap();
    this.clearBackgroundSettleTimer(record);
    await this.ensureSessionLoaded(record);

    await this.syncSessionConfigOptions(
      record.acpSessionId,
      record.lastModel,
      input.model,
      record.lastEffort,
      input.effort,
    );
    if (input.model) {
      record.lastModel = input.model;
    }
    if (input.effort) {
      record.lastEffort = input.effort;
    }

    // If steering an active turn or waking from background-only wait, flush any accumulated assistant work
    if (record.activeTurn) {
      const hasReplyContent = record.activeTurn.text.trim().length > 0;
      const flushStatus =
        record.activityPhase === "background_only" || hasReplyContent
          ? "DONE"
          : "CANCELLED";
      this.finalizeTurnIntoStep(record, record.activeTurn, input.model, flushStatus);
      record.activeTurn = null;
    }

    const userStepIndex = this.nextStepIndex(record);
    await this.attachRollbackCheckpointForSend(record, userStepIndex);

    const persistedAttachments = await this.persistStepAttachments(
      canonicalId,
      userStepIndex,
      input.attachments,
    );
    const stepQuotes = input.quotes && input.quotes.length > 0 ? [...input.quotes] : undefined;

    const now = new Date().toISOString();
    const userStep: TranscriptStep = {
      stepIndex: userStepIndex,
      role: "user",
      type: "USER_INPUT",
      status: "DONE",
      createdAt: now,
      model: input.model ?? null,
      content: input.content,
      thinking: null,
      toolCalls: [],
      ...(persistedAttachments.length > 0 ? { attachments: persistedAttachments } : {}),
      ...(stepQuotes ? { quotes: stepQuotes } : {}),
      canRollback: record.rollbackCheckpoints.some((cp) => cp.stepIndex === userStepIndex),
    };
    record.steps.push(userStep);
    const turnId = record.nextTurnId;
    record.nextTurnId += 1;
    record.openPromptTurnId = turnId;
    record.activityPhase = "foreground_busy";
    record.activeTurn = {
      turnId,
      text: "",
      thinking: "",
      toolCalls: new Map(),
    };
    record.summary = {
      ...record.summary,
      runState: "RUN_STATE_RUNNING",
      activityPhase: "foreground_busy",
      activeBackgroundTaskCount: record.activeBackgroundTasks.size,
      updatedAt: now,
    };

    this.emit({
      type: "transcript.step",
      conversationId: canonicalId,
      step: userStep,
    });
    this.emitState(record);
    this.schedulePersist();

    const promptTextForAgent = stepQuotes
      ? buildAgentContentWithQuotes(input.content, stepQuotes)
      : input.content;

    // Build prompt blocks & run prompt turn asynchronously so POST /messages returns 202 immediately
    void this.executePromptTurn(
      canonicalId,
      record.acpSessionId,
      turnId,
      promptTextForAgent,
      input.attachments,
      input.model,
    );
  }

  public async cancelTurn(conversationId: string): Promise<void> {
    const record = this.sessions.get(conversationId);
    if (!record) {
      throw new AcpNotFoundError(
        `ACP session '${conversationId}' was not found.`,
      );
    }

    this.clearBackgroundSettleTimer(record);
    record.summary = {
      ...record.summary,
      runState: "RUN_STATE_CANCELLING",
      updatedAt: new Date().toISOString(),
    };
    this.emitState(record);

    this.client.notify("session/cancel", { sessionId: record.acpSessionId });
  }

  public respondToPermission(
    conversationId: string,
    requestId: string,
    decision: PermissionDecision,
  ): void {
    const pending = this.pendingPermissions.get(requestId);
    if (!pending || pending.conversationId !== conversationId) {
      throw new AcpNotFoundError(
        `Pending permission '${requestId}' for session '${conversationId}' was not found.`,
      );
    }
    this.pendingPermissions.delete(requestId);

    if (decision === "deny") {
      if (pending.optionIds.rejectOnce) {
        this.client.respond(pending.rpcId, {
          outcome: {
            outcome: "selected",
            optionId: pending.optionIds.rejectOnce,
          },
        });
      } else {
        this.client.respond(pending.rpcId, {
          outcome: { outcome: "cancelled" },
        });
      }
      return;
    }

    const record = this.sessions.get(conversationId);
    if (decision === "allow_always" && record) {
      record.approvedToolKinds.add(pending.toolKind);
      this.schedulePersist();
    }

    const chosenOptionId =
      decision === "allow_always"
        ? pending.optionIds.allowAlways ?? pending.optionIds.allowOnce ?? "allow_always"
        : pending.optionIds.allowOnce ?? pending.optionIds.allowAlways ?? "allow_once";

    this.client.respond(pending.rpcId, {
      outcome: {
        outcome: "selected",
        optionId: chosenOptionId,
      },
    });

    if (decision === "allow_always") {
      this.autoApproveMatchingPendingPermissions(conversationId, pending.toolKind);
    }
  }

  public respondToElicitation(
    conversationId: string,
    requestId: string,
    answers: Record<string, unknown>,
  ): void {
    const pending = this.pendingElicitations.get(requestId);
    if (!pending || pending.conversationId !== conversationId) {
      throw new AcpNotFoundError(
        `Pending elicitation '${requestId}' for session '${conversationId}' was not found.`,
      );
    }
    this.pendingElicitations.delete(requestId);

    this.client.respond(pending.rpcId, {
      action: "accept",
      content: answers,
    });
  }

  public updateConversation(
    conversationId: string,
    patch: AcpUpdateConversationInput,
  ): ConversationSummary {
    const canonicalId = this.resolveConversationId(conversationId);
    const record = canonicalId ? this.sessions.get(canonicalId) : undefined;
    if (!record) {
      throw new AcpNotFoundError(
        `ACP session '${conversationId}' was not found.`,
      );
    }
    if (patch.title !== undefined) {
      record.customTitle = true;
    }
    record.summary = {
      ...record.summary,
      title: patch.title !== undefined ? patch.title : record.summary.title,
      pinned: patch.pinned !== undefined ? patch.pinned : record.summary.pinned,
      starred:
        patch.starred !== undefined ? patch.starred : record.summary.starred,
      archived:
        patch.archived !== undefined ? patch.archived : record.summary.archived,
      updatedAt: new Date().toISOString(),
    };
    this.emitState(record);
    this.emitDelta({ upserted: [record.summary], deletedIds: [] });
    this.schedulePersist();
    return record.summary;
  }

  public async deleteConversation(conversationId: string): Promise<void> {
    const existing = this.sessions.get(conversationId);
    if (!existing) {
      throw new AcpNotFoundError(
        `ACP session '${conversationId}' was not found.`,
      );
    }
    this.clearBackgroundSettleTimer(existing);
    this.sessions.delete(conversationId);
    this.acpSessionIdToConvId.delete(existing.acpSessionId);
    this.deletedSessionIds.add(conversationId);
    this.deletedSessionIds.add(existing.acpSessionId);
    for (const cp of existing.rollbackCheckpoints) {
      if (cp.checkpointSessionId) {
        this.deletedSessionIds.add(cp.checkpointSessionId);
      }
    }
    this.clearPendingForConversation(conversationId);
    this.emitDelta({ upserted: [], deletedIds: [conversationId] });
    this.schedulePersist();
    if (this.mediaDir) {
      void fs
        .rm(path.join(this.mediaDir, conversationId), { recursive: true, force: true })
        .catch(() => undefined);
    }
    if (existing.loadedInClient && this.client.isConnected()) {
      const toClose = new Set<string>([existing.acpSessionId]);
      for (const cp of existing.rollbackCheckpoints) {
        if (cp.checkpointSessionId) {
          toClose.add(cp.checkpointSessionId);
        }
      }
      for (const sid of toClose) {
        try {
          await this.client.request("session/close", { sessionId: sid }, 5_000);
        } catch {
          // Ignore close errors if session was already disposed
        }
      }
      this.scheduleIdleReap();
    }
  }

  public close(): void {
    this.clearIdleReap();
    if (this.persistDebounceTimer !== null) {
      clearTimeout(this.persistDebounceTimer);
      this.persistDebounceTimer = null;
    }
    if (this.persistDirty) {
      this.enqueuePersistWrite();
    }
    this.pendingPermissions.clear();
    this.pendingElicitations.clear();
    for (const record of this.sessions.values()) {
      this.clearBackgroundSettleTimer(record);
      record.loadedInClient = false;
      record.pendingNextCheckpointSessionId = null;
      record.pendingNextCheckpointPromise = null;
    }
    this.client.close();
  }

  public async flush(): Promise<void> {
    if (this.persistDebounceTimer !== null) {
      clearTimeout(this.persistDebounceTimer);
      this.persistDebounceTimer = null;
    }
    if (this.persistDirty) {
      this.enqueuePersistWrite();
    }
    await this.persistChain;
  }

  private async executePromptTurn(
    conversationId: string,
    acpSessionId: string,
    turnId: number,
    content: string,
    attachments: readonly AcpAttachmentInput[] | undefined,
    model: string | undefined,
  ): Promise<void> {
    try {
      const promptBlocks = await this.buildPromptBlocks(content, attachments);
      await this.client.request(
        "session/prompt",
        {
          sessionId: acpSessionId,
          prompt: promptBlocks,
        },
        0,
      );
    } catch (err) {
      const record = this.sessions.get(conversationId);
      const msg = err instanceof Error ? err.message : String(err);
      if (record && record.activeTurn && record.activeTurn.turnId === turnId) {
        if (!record.activeTurn.text) {
          record.activeTurn.text = `Error: ${msg}`;
        }
      }
      this.notifyTurnError({
        conversationId,
        message: msg,
        isQuotaError: isQuotaErrorMessage(msg),
      });
    } finally {
      const record = this.sessions.get(conversationId);
      if (record && record.openPromptTurnId === turnId) {
        this.clearBackgroundSettleTimer(record);
        record.openPromptTurnId = null;
        if (record.activeTurn && record.activeTurn.turnId === turnId) {
          const turn = record.activeTurn;
          record.activeTurn = null;
          this.finalizeTurnIntoStep(record, turn, model, "DONE");
        }
        // Prompt RPC finished completely — any remaining timers that closed with the prompt are done
        record.activeBackgroundTasks.clear();
        record.activityPhase = "idle";
        record.summary = {
          ...record.summary,
          runState: "RUN_STATE_IDLE",
          activityPhase: "idle",
          activeBackgroundTaskCount: 0,
          updatedAt: new Date().toISOString(),
        };
        this.emitState(record);
        this.emitDelta({ upserted: [record.summary], deletedIds: [] });
        this.schedulePersist();
        void this.preCaptureNextRollbackCheckpoint(record);
        this.notifySessionReady(conversationId);
      }
      this.scheduleIdleReap();
    }
  }

  private finalizeTurnIntoStep(
    record: AcpSessionRecord,
    turn: ActiveTurnAccumulator,
    model: string | undefined,
    status: string,
  ): void {
    if (
      turn.text.length === 0 &&
      turn.thinking.length === 0 &&
      turn.toolCalls.size === 0
    ) {
      return;
    }
    const now = new Date().toISOString();
    const assistantStep: TranscriptStep = {
      stepIndex: this.nextStepIndex(record),
      role: "assistant",
      type: "PLANNER_RESPONSE",
      status,
      createdAt: now,
      model: model ?? null,
      content: turn.text.length > 0 ? turn.text : null,
      thinking: turn.thinking.length > 0 ? turn.thinking : null,
      toolCalls: Array.from(turn.toolCalls.values()),
    };
    record.steps.push(assistantStep);
    this.emit({
      type: "transcript.step",
      conversationId: record.summary.id,
      step: assistantStep,
    });
  }

  private handleTransportClosed(error: Error): void {
    this.clearIdleReap();
    this.pendingPermissions.clear();
    this.pendingElicitations.clear();
    const now = new Date().toISOString();
    const updatedSummaries: ConversationSummary[] = [];
    for (const record of this.sessions.values()) {
      this.clearBackgroundSettleTimer(record);
      record.loadedInClient = false;
      record.pendingNextCheckpointSessionId = null;
      record.pendingNextCheckpointPromise = null;
      const wasActive =
        record.activeTurn !== null ||
        record.openPromptTurnId !== null ||
        record.activeBackgroundTasks.size > 0 ||
        record.summary.runState !== "RUN_STATE_IDLE";
      if (!wasActive) {
        continue;
      }
      if (record.activeTurn) {
        if (!record.activeTurn.text) {
          record.activeTurn.text = `Error: ${error.message}`;
        }
        this.finalizeTurnIntoStep(record, record.activeTurn, record.lastModel ?? undefined, "ERROR");
        record.activeTurn = null;
      }
      record.openPromptTurnId = null;
      record.activeBackgroundTasks.clear();
      record.activityPhase = "idle";
      record.summary = {
        ...record.summary,
        runState: "RUN_STATE_IDLE",
        activityPhase: "idle",
        activeBackgroundTaskCount: 0,
        updatedAt: now,
      };
      this.emitState(record);
      updatedSummaries.push(record.summary);
    }
    if (updatedSummaries.length > 0) {
      this.emitDelta({ upserted: updatedSummaries, deletedIds: [] });
      this.schedulePersist();
    }
  }

  private hasActiveWork(): boolean {
    if (this.pendingPermissions.size > 0 || this.pendingElicitations.size > 0) {
      return true;
    }
    for (const record of this.sessions.values()) {
      if (
        record.activeTurn !== null ||
        record.openPromptTurnId !== null ||
        record.activeBackgroundTasks.size > 0 ||
        record.summary.runState !== "RUN_STATE_IDLE"
      ) {
        return true;
      }
    }
    return false;
  }

  private clearIdleReap(): void {
    if (this.idleTimer !== null) {
      clearTimeout(this.idleTimer);
      this.idleTimer = null;
    }
  }

  private scheduleIdleReap(): void {
    this.clearIdleReap();
    if (this.idleTimeoutMs <= 0 || !this.client.isConnected() || this.hasActiveWork()) {
      return;
    }
    this.idleTimer = setTimeout(() => {
      this.idleTimer = null;
      if (this.hasActiveWork() || !this.client.isConnected()) {
        return;
      }
      for (const record of this.sessions.values()) {
        record.loadedInClient = false;
      }
      this.client.close();
    }, this.idleTimeoutMs);
    this.idleTimer.unref();
  }

  private async ensureSessionLoaded(record: AcpSessionRecord): Promise<void> {
    if (record.loadedInClient && this.client.isConnected()) {
      return;
    }
    const sessionId = record.acpSessionId;
    const params: Record<string, unknown> = {
      sessionId,
      cwd: record.cwd || this.defaultCwd,
      mcpServers: [],
    };
    if (record.additionalDirectories.length > 0) {
      params.additionalDirectories = record.additionalDirectories;
    }

    this.rehydratingSessions.add(sessionId);
    try {
      let result: Record<string, unknown> | undefined;
      try {
        result = await this.client.request<Record<string, unknown>>(
          "session/resume",
          params,
          SESSION_NEW_TIMEOUT_MS,
        );
      } catch {
        result = await this.client.request<Record<string, unknown>>(
          "session/load",
          params,
          SESSION_NEW_TIMEOUT_MS,
        );
      }
      this.captureSessionCapabilities(result);
      record.loadedInClient = true;
      // session/resume and session/load reset the session to the account default
      // model (Gemini), so the remembered model/effort must be re-applied or the
      // turn silently bills the wrong quota pool.
      await this.syncSessionConfigOptions(
        sessionId,
        null,
        record.lastModel ?? undefined,
        null,
        record.lastEffort ?? undefined,
      );
      await this.applyPermissionModeToClient(sessionId, record.permissionMode);
    } finally {
      this.rehydratingSessions.delete(sessionId);
    }
  }

  private schedulePersist(): void {
    if (!this.storageFilePath) {
      return;
    }
    this.persistDirty = true;
    if (this.persistDebounceTimer !== null) {
      return;
    }
    this.persistDebounceTimer = setTimeout(() => {
      this.persistDebounceTimer = null;
      if (this.persistDirty) {
        this.enqueuePersistWrite();
      }
    }, PERSIST_DEBOUNCE_MS);
    this.persistDebounceTimer.unref();
  }

  private enqueuePersistWrite(): void {
    if (!this.storageFilePath) {
      this.persistDirty = false;
      return;
    }
    this.persistDirty = false;
    const targetPath = this.storageFilePath;
    const snapshot: PersistedAcpSession[] = Array.from(this.sessions.values()).map(
      (record) => {
        const externalizeSteps =
          Boolean(this.cliBrainDir) &&
          record.cliBrainSyncedStepCount !== undefined &&
          record.steps.length === record.cliBrainSyncedStepCount &&
          record.steps.length > 0;
        return {
          summary: {
            ...record.summary,
            runState: "RUN_STATE_IDLE",
            activityPhase: "idle",
            activeBackgroundTaskCount: 0,
          },
          acpSessionId: record.acpSessionId,
          ...(record.customTitle ? { customTitle: true } : {}),
          steps: externalizeSteps ? [] : [...record.steps],
          ...(externalizeSteps ? { stepsExternalized: true } : {}),
          permissionMode: record.permissionMode,
          approvedToolKinds: Array.from(record.approvedToolKinds),
          contextUsage: record.contextUsage,
          rollbackCheckpoints: [...record.rollbackCheckpoints],
          lastModel: record.lastModel,
          lastEffort: record.lastEffort,
          cwd: record.cwd,
          additionalDirectories: [...record.additionalDirectories],
        };
      },
    );
    const payload = JSON.stringify({
      version: 2,
      sessions: snapshot,
      deletedIds: Array.from(this.deletedSessionIds),
    });
    this.persistChain = this.persistChain
      .then(async () => {
        await fs.mkdir(path.dirname(targetPath), { recursive: true });
        const tmpPath = `${targetPath}.${process.pid}.${crypto.randomBytes(4).toString("hex")}.tmp`;
        try {
          await fs.writeFile(tmpPath, payload, "utf8");
          await fs.rename(tmpPath, targetPath);
        } catch (err) {
          await fs.rm(tmpPath, { force: true }).catch(() => undefined);
          throw err;
        }
      })
      .catch(() => undefined);
  }

  private nextStepIndex(record: AcpSessionRecord): number {
    const last = record.steps[record.steps.length - 1];
    return last ? Math.max(record.steps.length, last.stepIndex + 1) : 0;
  }

  private resolveRecordByAcpSessionId(acpSessionId: string): AcpSessionRecord | undefined {
    const convId = this.acpSessionIdToConvId.get(acpSessionId) ?? acpSessionId;
    return this.sessions.get(convId);
  }

  private clearBackgroundSettleTimer(record: AcpSessionRecord): void {
    if (record.backgroundSettleTimer !== null) {
      clearTimeout(record.backgroundSettleTimer);
      record.backgroundSettleTimer = null;
    }
  }

  private hasPendingInteractiveForConversation(conversationId: string): boolean {
    for (const perm of this.pendingPermissions.values()) {
      if (perm.conversationId === conversationId) return true;
    }
    for (const elicit of this.pendingElicitations.values()) {
      if (elicit.conversationId === conversationId) return true;
    }
    return false;
  }

  private scheduleBackgroundSettleIfEligible(record: AcpSessionRecord): void {
    this.clearBackgroundSettleTimer(record);
    if (record.activeBackgroundTasks.size === 0 || !record.activeTurn) {
      return;
    }
    if (this.hasPendingInteractiveForConversation(record.summary.id)) {
      return;
    }
    // Only settle to background_only when ZERO foreground tools are still running
    // and the assistant has emitted reply text (not still pre-tool thinking)
    const hasRunningForegroundTool = Array.from(record.activeTurn.toolCalls.values()).some(
      (tc) =>
        tc.status === "running" && !record.activeBackgroundTasks.has(tc.id ?? ""),
    );
    if (hasRunningForegroundTool || record.activeTurn.text.trim().length === 0) {
      return;
    }

    const expectedTurnId = record.activeTurn.turnId;
    record.backgroundSettleTimer = setTimeout(() => {
      record.backgroundSettleTimer = null;
      if (
        !record.activeTurn ||
        record.activeTurn.turnId !== expectedTurnId ||
        record.activeBackgroundTasks.size === 0 ||
        this.hasPendingInteractiveForConversation(record.summary.id)
      ) {
        return;
      }
      const stillHasFg = Array.from(record.activeTurn.toolCalls.values()).some(
        (tc) =>
          tc.status === "running" && !record.activeBackgroundTasks.has(tc.id ?? ""),
      );
      if (stillHasFg) {
        return;
      }
      const turn = record.activeTurn;
      record.activeTurn = null;
      this.finalizeTurnIntoStep(record, turn, record.lastModel ?? undefined, "DONE");
      record.activityPhase = "background_only";
      record.summary = {
        ...record.summary,
        runState: "RUN_STATE_IDLE",
        activityPhase: "background_only",
        activeBackgroundTaskCount: record.activeBackgroundTasks.size,
        updatedAt: new Date().toISOString(),
      };
      this.emitState(record);
      this.emitDelta({ upserted: [record.summary], deletedIds: [] });
      this.schedulePersist();
      void this.preCaptureNextRollbackCheckpoint(record);
      this.notifySessionReady(record.summary.id);
    }, this.backgroundSettleMs);
    record.backgroundSettleTimer.unref();
  }

  private promoteRecordToForegroundBusy(record: AcpSessionRecord): void {
    this.clearBackgroundSettleTimer(record);
    if (
      record.activityPhase !== "foreground_busy" ||
      record.summary.runState !== "RUN_STATE_RUNNING"
    ) {
      record.activityPhase = "foreground_busy";
      record.summary = {
        ...record.summary,
        runState: "RUN_STATE_RUNNING",
        activityPhase: "foreground_busy",
        activeBackgroundTaskCount: record.activeBackgroundTasks.size,
        updatedAt: new Date().toISOString(),
      };
      this.emitState(record);
    }
  }

  private recordRollbackCheckpoint(
    record: AcpSessionRecord,
    stepIndex: number,
    forkedId: string,
  ): void {
    record.rollbackCheckpoints.push({
      stepIndex,
      checkpointSessionId: forkedId,
    });
    while (record.rollbackCheckpoints.length > MAX_ROLLBACK_CHECKPOINTS) {
      const evicted = record.rollbackCheckpoints.shift();
      if (evicted?.checkpointSessionId && this.client.isConnected()) {
        void this.client
          .request("session/close", { sessionId: evicted.checkpointSessionId }, 5_000)
          .catch(() => undefined);
      }
    }
  }

  private async requestSessionFork(
    record: AcpSessionRecord,
    timeoutMs: number,
  ): Promise<string | null> {
    if (
      !record.loadedInClient ||
      !this.client.isConnected() ||
      !this.client.supportsSessionFork()
    ) {
      return null;
    }
    try {
      const forkParams: Record<string, unknown> = {
        sessionId: record.acpSessionId,
        cwd: record.cwd || this.defaultCwd,
        mcpServers: [],
      };
      if (record.additionalDirectories.length > 0) {
        forkParams.additionalDirectories = record.additionalDirectories;
      }
      const res = await this.client.request<Record<string, unknown>>(
        "session/fork",
        forkParams,
        timeoutMs,
      );
      return asString(res?.sessionId) ?? asString(res?.session_id);
    } catch {
      return null;
    }
  }

  /**
   * Pre-captures a rollback checkpoint in idle background right after a turn settles
   * so the next `sendMessage()` consumes it with 0 ms fork latency.
   */
  private preCaptureNextRollbackCheckpoint(
    record: AcpSessionRecord,
  ): Promise<string | null> {
    if (record.pendingNextCheckpointSessionId) {
      return Promise.resolve(record.pendingNextCheckpointSessionId);
    }
    if (record.pendingNextCheckpointPromise) {
      return record.pendingNextCheckpointPromise;
    }
    if (
      !record.loadedInClient ||
      !this.client.isConnected() ||
      !this.client.supportsSessionFork()
    ) {
      return Promise.resolve(null);
    }
    const sourceSessionId = record.acpSessionId;
    const promise = this.requestSessionFork(record, SESSION_FORK_TIMEOUT_MS)
      .then((forkedId) => {
        if (forkedId && record.acpSessionId === sourceSessionId) {
          record.pendingNextCheckpointSessionId = forkedId;
        }
        return forkedId;
      })
      .finally(() => {
        if (record.pendingNextCheckpointPromise === promise) {
          record.pendingNextCheckpointPromise = null;
        }
      });
    record.pendingNextCheckpointPromise = promise;
    return promise;
  }

  private async attachRollbackCheckpointForSend(
    record: AcpSessionRecord,
    stepIndex: number,
  ): Promise<void> {
    if (stepIndex === 0) {
      record.rollbackCheckpoints = [{ stepIndex: 0, checkpointSessionId: null }];
      return;
    }

    // 0 ms fast path: consume already-captured post-turn background fork
    if (record.pendingNextCheckpointSessionId) {
      const forkedId = record.pendingNextCheckpointSessionId;
      record.pendingNextCheckpointSessionId = null;
      this.recordRollbackCheckpoint(record, stepIndex, forkedId);
      return;
    }

    if (
      !record.loadedInClient ||
      !this.client.isConnected() ||
      !this.client.supportsSessionFork()
    ) {
      return;
    }

    // Bounded short wait (max 1.2s) if a post-turn pre-fork is mid-flight or cold resumed
    const inflight =
      record.pendingNextCheckpointPromise ??
      this.requestSessionFork(record, SEND_MESSAGE_FORK_WAIT_MS);
    let timeoutHandle: NodeJS.Timeout | null = null;
    try {
      const forkedId = await Promise.race<string | null>([
        inflight,
        new Promise<null>((resolve) => {
          timeoutHandle = setTimeout(() => resolve(null), SEND_MESSAGE_FORK_WAIT_MS);
          timeoutHandle.unref();
        }),
      ]);
      if (forkedId) {
        if (record.pendingNextCheckpointSessionId === forkedId) {
          record.pendingNextCheckpointSessionId = null;
        }
        this.recordRollbackCheckpoint(record, stepIndex, forkedId);
      }
    } finally {
      if (timeoutHandle !== null) {
        clearTimeout(timeoutHandle);
      }
    }
  }

  private async persistStepAttachments(
    conversationId: string,
    stepIndex: number,
    attachments: readonly AcpAttachmentInput[] | undefined,
  ): Promise<StepAttachment[]> {
    if (!attachments || attachments.length === 0) {
      return [];
    }
    const persisted: StepAttachment[] = [];
    for (let i = 0; i < attachments.length; i += 1) {
      const item = attachments[i]!;
      const safeName = path
        .basename(item.fileName || `attachment-${i}`)
        .replace(/[^A-Za-z0-9._-]+/g, "_")
        .slice(0, 80);
      const mediaId = `s${stepIndex}_${i}_${crypto.randomBytes(4).toString("hex")}_${safeName}`;
      let sizeBytes: number | null = null;
      try {
        const stat = await fs.stat(item.localPath);
        sizeBytes = stat.size;
        if (this.mediaDir) {
          const destDir = path.resolve(this.mediaDir, conversationId);
          await fs.mkdir(destDir, { recursive: true });
          await fs.copyFile(item.localPath, path.resolve(destDir, mediaId));
        }
      } catch {
        // Keep attachment metadata even if file copy fails (e.g. unit test mock paths)
      }
      persisted.push({
        id: `att-${stepIndex}-${i}`,
        fileName: item.fileName,
        mimeType: item.mimeType,
        sizeBytes,
        mediaId,
      });
    }
    return persisted;
  }

  private async applyPermissionModeToClient(
    acpSessionId: string,
    mode: PermissionMode,
  ): Promise<void> {
    const acpModeValue = mode === "request_review" ? "default" : "auto";
    await this.trySetConfigOption(acpSessionId, "mode", acpModeValue);
  }

  private autoApproveMatchingPendingPermissions(
    conversationId: string,
    toolKind: string | null,
  ): void {
    for (const [reqId, pending] of Array.from(this.pendingPermissions.entries())) {
      if (pending.conversationId !== conversationId) continue;
      if (toolKind !== null && pending.toolKind !== toolKind) continue;
      this.pendingPermissions.delete(reqId);
      const optId =
        pending.optionIds.allowOnce ?? pending.optionIds.allowAlways ?? "allow_once";
      this.client.respond(pending.rpcId, {
        outcome: {
          outcome: "selected",
          optionId: optId,
        },
      });
    }
  }

  private notifySessionReady(conversationId: string): void {
    for (const listener of this.readyListeners) {
      try {
        listener(conversationId);
      } catch {
        // Isolate subscriber errors
      }
    }
  }

  private notifyTurnError(event: AcpTurnErrorEvent): void {
    for (const listener of this.turnErrorListeners) {
      try {
        listener(event);
      } catch {
        // Isolate subscriber errors
      }
    }
  }

  private clearPendingForConversation(conversationId: string): void {
    for (const [key, perm] of this.pendingPermissions) {
      if (perm.conversationId === conversationId) {
        this.pendingPermissions.delete(key);
      }
    }
    for (const [key, elicit] of this.pendingElicitations) {
      if (elicit.conversationId === conversationId) {
        this.pendingElicitations.delete(key);
      }
    }
  }

  private handleNotification(
    method: string,
    params: Record<string, unknown>,
  ): void {
    if (method !== "session/update") {
      return;
    }

    const acpSessionId =
      asString(params.sessionId) ?? asString(params.session_id);
    if (!acpSessionId || this.rehydratingSessions.has(acpSessionId)) {
      return;
    }
    const record = this.resolveRecordByAcpSessionId(acpSessionId);
    if (!record) {
      return;
    }
    const conversationId = record.summary.id;

    const update = asRecord(params.update) ?? params;
    const updateType =
      asString(update.sessionUpdate) ??
      asString(update.session_update) ??
      asString(update.type);

    if (!updateType) {
      return;
    }

    if (updateType === "usage_update") {
      const used = typeof update.used === "number" && Number.isFinite(update.used) ? update.used : null;
      const size = typeof update.size === "number" && Number.isFinite(update.size) ? update.size : null;
      if (used !== null && size !== null && size > 0) {
        const usage: ContextUsage = {
          usedTokens: Math.max(0, Math.round(used)),
          maxTokens: Math.round(size),
          fraction: Math.min(1, Math.max(0, used / size)),
        };
        record.contextUsage = usage;
        record.summary = {
          ...record.summary,
          contextUsage: usage,
        };
        this.emitState(record);
        this.scheduleBackgroundSettleIfEligible(record);
      }
      return;
    }

    if (updateType === "agent_message_chunk") {
      const delta = extractTextBlock(update.content ?? update);
      if (delta && delta.length > 0) {
        this.promoteRecordToForegroundBusy(record);
        if (!record.activeTurn) {
          record.activeTurn = {
            turnId: record.openPromptTurnId ?? record.nextTurnId++,
            text: "",
            thinking: "",
            toolCalls: new Map(),
          };
        }
        record.activeTurn.text += delta;
        this.emit({
          type: "acp.delta",
          conversationId,
          channel: "text",
          delta,
        });
        this.scheduleBackgroundSettleIfEligible(record);
      }
      return;
    }

    if (updateType === "agent_thought_chunk") {
      const delta = extractTextBlock(update.content ?? update);
      if (delta && delta.length > 0) {
        this.promoteRecordToForegroundBusy(record);
        if (!record.activeTurn) {
          record.activeTurn = {
            turnId: record.openPromptTurnId ?? record.nextTurnId++,
            text: "",
            thinking: "",
            toolCalls: new Map(),
          };
        }
        record.activeTurn.thinking += delta;
        this.emit({
          type: "acp.delta",
          conversationId,
          channel: "thinking",
          delta,
        });
      }
      return;
    }

    if (updateType === "tool_call" || updateType === "tool_call_update") {
      const toolCallId =
        asString(update.toolCallId) ??
        asString(update.tool_call_id) ??
        asString(update.id) ??
        crypto.randomUUID();
      const existing = record.activeTurn?.toolCalls.get(toolCallId);
      const existingBg = record.activeBackgroundTasks.get(toolCallId);
      const rawInput = asRecord(update.rawInput) ?? asRecord(update.input) ?? null;
      const meta = asRecord(update._meta) ?? asRecord(update.meta);
      const name =
        asString(update.name) ??
        asString(meta?.toolName) ??
        asString(meta?.tool_name) ??
        asString(update.title) ??
        asString(update.kind) ??
        existing?.name ??
        existingBg?.title ??
        "tool";
      const status = normalizeToolStatus(update.status ?? existing?.status);
      const summary =
        asString(update.title) ??
        extractCommandOrPath(update) ??
        existing?.summary ??
        null;
      const diffPreview =
        asString(update.diffPreview) ??
        extractTextBlock(update.content) ??
        null;

      const isBg = Boolean(existingBg) || isBackgroundToolCall(name, rawInput);
      if (isBg) {
        if (status === "running") {
          const bgItem = buildBackgroundTaskFromUpdate(
            toolCallId,
            name,
            "running",
            rawInput,
            summary,
            existingBg,
          );
          record.activeBackgroundTasks.set(toolCallId, bgItem);
        } else {
          record.activeBackgroundTasks.delete(toolCallId);
        }
        record.summary = {
          ...record.summary,
          activeBackgroundTaskCount: record.activeBackgroundTasks.size,
          updatedAt: new Date().toISOString(),
        };
        this.emitState(record);
      }

      if (!record.activeTurn) {
        if (status !== "running" && isBg) {
          // Background timer woke up and completed! Next chunks will stream the wakeup reply.
          this.promoteRecordToForegroundBusy(record);
        }
        record.activeTurn = {
          turnId: record.openPromptTurnId ?? record.nextTurnId++,
          text: "",
          thinking: "",
          toolCalls: new Map(),
        };
      }
      record.activeTurn.toolCalls.set(toolCallId, {
        id: toolCallId,
        name,
        summary,
        argsJson: rawInput ? JSON.stringify(rawInput) : existing?.argsJson ?? null,
        outputPreview: diffPreview ?? existing?.outputPreview ?? null,
        status,
      });

      this.emit({
        type: "acp.tool_call",
        conversationId,
        toolCallId,
        name,
        status,
        summary,
        diffPreview,
      });

      if (!isBg && status === "running") {
        this.clearBackgroundSettleTimer(record);
      } else {
        this.scheduleBackgroundSettleIfEligible(record);
      }
      return;
    }

    if (updateType === "session_info_update") {
      const title = asString(update.title)?.trim();
      if (title && !record.customTitle && title !== record.summary.title) {
        record.summary = {
          ...record.summary,
          title,
          updatedAt: new Date().toISOString(),
        };
        this.emitState(record);
        this.emitDelta({ upserted: [record.summary], deletedIds: [] });
        this.schedulePersist();
      }
    }
  }

  private handleServerRequest(
    rpcId: string | number,
    method: string,
    params: Record<string, unknown>,
  ): void {
    const acpSessionId =
      asString(params.sessionId) ?? asString(params.session_id);
    const record = acpSessionId
      ? this.resolveRecordByAcpSessionId(acpSessionId)
      : undefined;
    if (!acpSessionId || !record) {
      this.client.respondError(rpcId, -32001, "Unknown ACP session.");
      return;
    }
    const conversationId = record.summary.id;

    if (method === "session/request_permission") {
      const requestId = crypto.randomUUID();
      const { toolName, summary, commandOrPath } = formatPermissionFields(params);
      const toolKind = normalizePermissionToolKind(params, toolName);

      const options = Array.isArray(params.options) ? params.options : [];
      let allowOnce: string | undefined;
      let allowAlways: string | undefined;
      let rejectOnce: string | undefined;
      for (const opt of options) {
        const rec = asRecord(opt);
        if (!rec) continue;
        const optId = asString(rec.optionId) ?? asString(rec.id);
        const kind = asString(rec.kind)?.toLowerCase() ?? "";
        if (!optId) continue;
        if (kind.includes("allow_always")) allowAlways = optId;
        else if (kind.includes("allow")) allowOnce = allowOnce ?? optId;
        else if (kind.includes("reject")) rejectOnce = rejectOnce ?? optId;
      }

      // Turbo mode or persisted "Allow Always for Session" category auto-approves immediately
      if (
        record.permissionMode === "turbo" ||
        record.approvedToolKinds.has(toolKind)
      ) {
        const autoOptionId = allowOnce ?? allowAlways ?? "allow_once";
        this.client.respond(rpcId, {
          outcome: {
            outcome: "selected",
            optionId: autoOptionId,
          },
        });
        return;
      }

      this.clearBackgroundSettleTimer(record);
      this.pendingPermissions.set(requestId, {
        requestId,
        conversationId,
        rpcId,
        toolName,
        toolKind,
        summary,
        commandOrPath,
        optionIds: { allowOnce, allowAlways, rejectOnce },
      });

      this.emit({
        type: "acp.permission_request",
        conversationId,
        requestId,
        toolName,
        summary,
        commandOrPath,
      });
      return;
    }

    if (method === "session/elicit" || method === "elicitation/create") {
      this.clearBackgroundSettleTimer(record);
      const requestId = crypto.randomUUID();
      const questions = parseElicitationQuestions(params);
      this.pendingElicitations.set(requestId, {
        requestId,
        conversationId,
        rpcId,
        questions,
      });
      this.emit({
        type: "acp.elicitation_request",
        conversationId,
        requestId,
        questions,
      });
      return;
    }

    this.client.respondError(rpcId, -32601, `Unsupported client method: ${method}`);
  }

  private async resolveProjectFolders(projectId: string | undefined): Promise<{
    cwd: string;
    additionalDirectories: string[];
  }> {
    if (!projectId || !this.projectsDir) {
      return { cwd: this.defaultCwd, additionalDirectories: [] };
    }
    const projects: ProjectItem[] = await loadProjects(this.projectsDir);
    const match = projects.find((p) => p.id === projectId);
    const folders = match?.folders ?? [];
    if (folders.length === 0) {
      return { cwd: this.defaultCwd, additionalDirectories: [] };
    }
    return {
      cwd: folders[0] ?? this.defaultCwd,
      additionalDirectories: folders.slice(1),
    };
  }

  private async buildPromptBlocks(
    content: string,
    attachments: readonly AcpAttachmentInput[] | undefined,
  ): Promise<Record<string, unknown>[]> {
    const blocks: Record<string, unknown>[] = [];
    const fileNotes: string[] = [];

    for (const item of attachments ?? []) {
      if (item.mimeType.toLowerCase().startsWith("image/")) {
        try {
          const stat = await fs.stat(item.localPath);
          if (stat.size <= MAX_INLINE_IMAGE_BYTES) {
            const data = await fs.readFile(item.localPath);
            blocks.push({
              type: "image",
              data: data.toString("base64"),
              mimeType: item.mimeType,
            });
            continue;
          }
        } catch {
          // Fall back to path reference if file could not be read
        }
      }
      fileNotes.push(item.localPath);
    }

    const fullText =
      fileNotes.length > 0
        ? `${content}\n\nAttached files:\n${fileNotes.map((p) => `- ${p}`).join("\n")}`
        : content;
    blocks.unshift({ type: "text", text: fullText });
    return blocks;
  }

  private captureSessionCapabilities(result: Record<string, unknown> | undefined): void {
    if (!result) {
      return;
    }
    const modelsObj = asRecord(result.models);
    const availableModels = Array.isArray(modelsObj?.availableModels)
      ? modelsObj.availableModels
      : [];
    if (availableModels.length > 0) {
      this.observedAvailableModelIds.clear();
      for (const entry of availableModels) {
        const rec = asRecord(entry);
        const modelId = rec ? asString(rec.modelId) ?? asString(rec.id) : null;
        if (modelId) {
          this.observedAvailableModelIds.add(modelId);
        }
      }
    }

    const configOptions = Array.isArray(result.configOptions)
      ? result.configOptions
      : [];
    for (const opt of configOptions) {
      const rec = asRecord(opt);
      if (!rec) continue;
      const configId = asString(rec.id);
      const values = Array.isArray(rec.options) ? rec.options : [];
      if (configId === "model" && values.length > 0) {
        this.observedConfigModelValues.clear();
        for (const item of values) {
          const itemRec = asRecord(item);
          const val = itemRec ? asString(itemRec.value) : null;
          if (val) {
            this.observedConfigModelValues.add(val);
          }
        }
      } else if (configId === "thought_level" && values.length > 0) {
        this.observedThoughtLevels.clear();
        for (const item of values) {
          const itemRec = asRecord(item);
          const val = itemRec ? asString(itemRec.value) : null;
          if (val) {
            this.observedThoughtLevels.add(val);
          }
        }
      }
    }
  }

  private resolveAcpModelAndEffort(
    model: string | undefined,
    effort: string | undefined,
  ): { configModel: string | undefined; configEffort: string | undefined } {
    let configModel = model;
    let configEffort = effort;

    if (model) {
      const suffixMatch = /^(.*)-(low|medium|high|xhigh|max)$/i.exec(model);
      if (suffixMatch && suffixMatch[1] && suffixMatch[2]) {
        const stem = suffixMatch[1];
        const embeddedEffort = suffixMatch[2].toLowerCase();
        // When ACP exposes base family IDs in configOptions (e.g. `gemini-4-neon`),
        // split variant IDs cleanly into base model + thought_level.
        if (
          this.observedConfigModelValues.has(stem) &&
          !this.observedConfigModelValues.has(model)
        ) {
          configModel = stem;
          if (!configEffort) {
            configEffort = embeddedEffort;
          }
        }
      }
    }

    if (
      configEffort === "max" &&
      this.observedThoughtLevels.size > 0 &&
      !this.observedThoughtLevels.has("max") &&
      this.observedThoughtLevels.has("xhigh")
    ) {
      configEffort = "xhigh";
    }

    return { configModel, configEffort };
  }

  private async syncSessionConfigOptions(
    sessionId: string,
    prevModel: string | null,
    nextModel: string | undefined,
    prevEffort: string | null,
    nextEffort: string | undefined,
  ): Promise<void> {
    const resolved = this.resolveAcpModelAndEffort(nextModel, nextEffort);
    const prevResolved = this.resolveAcpModelAndEffort(
      prevModel ?? undefined,
      prevEffort ?? undefined,
    );
    // Sequential: changing the model can clamp/reset thought_level, so the model
    // must land before the effort is applied.
    if (resolved.configModel && resolved.configModel !== prevResolved.configModel) {
      await this.trySetConfigOption(sessionId, "model", resolved.configModel);
    }
    if (resolved.configEffort && resolved.configEffort !== prevResolved.configEffort) {
      await this.trySetConfigOption(sessionId, "thought_level", resolved.configEffort);
    }
  }

  private async trySetConfigOption(
    sessionId: string,
    configId: string,
    value: string,
  ): Promise<void> {
    try {
      await this.client.request(
        "session/set_config_option",
        { sessionId, configId, value },
        5_000,
      );
    } catch {
      // Ignore unsupported config options gracefully
    }
  }

  private emitState(record: AcpSessionRecord): void {
    this.emit({
      type: "conversation.state",
      conversationId: record.summary.id,
      runState: record.summary.runState,
      activityPhase: record.activityPhase,
      activeBackgroundTaskCount: record.activeBackgroundTasks.size,
      permissionMode: record.permissionMode,
      contextUsage: record.contextUsage,
      title: record.summary.title,
      awaitingDesktopInput: false,
      updatedAt: record.summary.updatedAt,
    });
  }

  private emitDelta(delta: AcpConversationsDelta): void {
    if (delta.upserted.length === 0 && delta.deletedIds.length === 0) {
      return;
    }
    for (const listener of this.deltaListeners) {
      try {
        listener(delta);
      } catch {
        // Isolate subscriber errors
      }
    }
  }

  private emit(event: AcpBridgeEvent): void {
    for (const listener of this.listeners) {
      try {
        listener(event);
      } catch {
        // Isolate subscriber errors
      }
    }
  }
}
