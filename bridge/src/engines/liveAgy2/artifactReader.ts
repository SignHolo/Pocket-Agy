import fsSync, { type Dirent } from "node:fs";
import fs from "node:fs/promises";
import path from "node:path";
import type {
  ActivityPhase,
  ConversationSummary,
  PermissionMode,
  QueuedMessageItem,
} from "../types.js";
import {
  assertSafeConversationId,
  foldToolResultSteps,
  readTranscript,
  TranscriptStore,
  type ContextUsage,
  type TranscriptStep,
} from "./transcriptReader.js";

export interface ArtifactItem {
  readonly path: string;
  readonly name: string;
  readonly mimeType: string | null;
  readonly sizeBytes: number;
  readonly updatedAt: string;
}

export type SubagentSource = "live_child" | "tool_call" | "swarm" | "workflow";

export interface SubagentOverviewItem {
  readonly id: string;
  readonly role: string;
  readonly status: string;
  readonly typeName?: string | null | undefined;
  readonly conversationId?: string | null | undefined;
  readonly model?: string | null | undefined;
  readonly promptPreview?: string | null | undefined;
  readonly resultPreview?: string | null | undefined;
  readonly startedAt?: string | null | undefined;
  readonly updatedAt?: string | null | undefined;
  readonly source?: SubagentSource | undefined;
  readonly artifactCount?: number | undefined;
  readonly stepCount?: number | undefined;
}

export type AgentStepStatus =
  | "pending"
  | "in_progress"
  | "done"
  | "skipped"
  | "failed";

export interface AgentStepItem {
  readonly title: string;
  readonly status: AgentStepStatus;
}

export interface ToolActivitySummaryItem {
  readonly id: string | null;
  readonly name: string;
  readonly status: "running" | "done" | "error";
  readonly summary: string | null;
  readonly createdAt: string | null;
  readonly errorPreview: string | null;
}

export interface ToolActivityStats {
  readonly totalCalls: number;
  readonly runningCount: number;
  readonly errorCount: number;
  readonly recentTools: readonly ToolActivitySummaryItem[];
}

export interface OverviewGitFileItem {
  readonly path: string;
  readonly status: string;
  readonly additions: number;
  readonly deletions: number;
}

export interface OverviewGitSummary {
  readonly branch: string | null;
  readonly totalFiles: number;
  readonly additions: number;
  readonly deletions: number;
  readonly files: readonly OverviewGitFileItem[];
}

export interface SubagentDetailResponse {
  readonly parentConversationId: string;
  readonly conversationId: string;
  readonly role: string;
  readonly typeName: string | null;
  readonly status: string;
  readonly model: string | null;
  readonly summary: string | null;
  readonly startedAt: string | null;
  readonly updatedAt: string | null;
  readonly steps: readonly TranscriptStep[];
  readonly artifacts: readonly ArtifactItem[];
  readonly modifiedFiles: readonly string[];
}

export type BackgroundTaskKind =
  | "schedule"
  | "cron"
  | "daemon"
  | "command"
  | "subagent";

export interface BackgroundTaskItem {
  readonly id: string;
  readonly kind: BackgroundTaskKind;
  readonly title: string;
  readonly status: "running" | "done" | "error";
  readonly summary: string | null;
  readonly durationSeconds: number | null;
  readonly cronExpression: string | null;
  readonly startedAt: string | null;
  readonly firesAt: string | null;
}

export interface ConversationOverview {
  readonly conversationId: string;
  readonly artifacts: readonly ArtifactItem[];
  readonly modifiedFiles: readonly string[];
  readonly subagents: readonly SubagentOverviewItem[];
  readonly backgroundTasks: readonly BackgroundTaskItem[];
  readonly focus?: string | null | undefined;
  readonly steps?: readonly AgentStepItem[] | undefined;
  readonly toolStats?: ToolActivityStats | null | undefined;
  readonly gitSummary?: OverviewGitSummary | null | undefined;
  readonly queuedMessages?: readonly QueuedMessageItem[] | undefined;
  readonly pendingPermissionsCount?: number | undefined;
  readonly pendingElicitationsCount?: number | undefined;
  readonly contextUsage?: ContextUsage | null | undefined;
  readonly permissionMode?: PermissionMode | null | undefined;
  readonly activityPhase?: ActivityPhase | null | undefined;
  readonly persistentTimers?: readonly unknown[] | undefined;
}

export interface ListOverviewExtras {
  readonly liveChildConversations?: readonly ConversationSummary[] | undefined;
  readonly parentIsActive?: boolean | undefined;
  readonly gitSummary?: OverviewGitSummary | null | undefined;
  readonly queuedMessages?: readonly QueuedMessageItem[] | undefined;
  readonly pendingPermissionsCount?: number | undefined;
  readonly pendingElicitationsCount?: number | undefined;
  readonly contextUsage?: ContextUsage | null | undefined;
  readonly permissionMode?: PermissionMode | null | undefined;
  readonly activityPhase?: ActivityPhase | null | undefined;
  readonly persistentTimers?: readonly unknown[] | undefined;
  readonly transcriptStore?: TranscriptStore | undefined;
}

export interface ArtifactFileContent {
  readonly path: string;
  readonly name: string;
  readonly mimeType: string;
  readonly sizeBytes: number;
  readonly updatedAt: string;
  readonly content: Buffer;
}

export interface ArtifactStreamDescriptor {
  readonly path: string;
  readonly name: string;
  readonly mimeType: string;
  readonly sizeBytes: number;
  readonly updatedAt: string;
  readonly etag: string;
  readonly createReadStream: () => fsSync.ReadStream;
}

const MIME_BY_EXT: Record<string, string> = {
  ".md": "text/markdown",
  ".json": "application/json",
  ".png": "image/png",
  ".jpg": "image/jpeg",
  ".jpeg": "image/jpeg",
  ".webp": "image/webp",
  ".svg": "image/svg+xml",
  ".txt": "text/plain",
};

const UUID_RE = /[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/i;
const CONVO_ID_OUTPUT_RE =
  /(?:conversation[_ ]?id|session[_ ]?id|id)\s*["':= ]+([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})/i;
const VALID_AGENT_STEP_STATUSES = new Set<AgentStepStatus>([
  "pending",
  "in_progress",
  "done",
  "skipped",
  "failed",
]);
const MAX_RECENT_TOOLS = 25;

export function inferMimeType(filePath: string): string {
  const ext = path.extname(filePath).toLowerCase();
  return MIME_BY_EXT[ext] ?? "application/octet-stream";
}

function isExcludedEntryName(name: string): boolean {
  const lower = name.toLowerCase();
  return (
    name.startsWith(".") ||
    lower === "scratch" ||
    lower.endsWith(".metadata.json")
  );
}

function unwrapArgString(value: unknown): string | null {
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
      // Keep original string if not a JSON-encoded string literal
    }
  }
  return value;
}

function parseArgsObject(argsJson: string | null): Record<string, unknown> | null {
  if (!argsJson) {
    return null;
  }
  try {
    const parsed: unknown = JSON.parse(argsJson);
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
      return parsed as Record<string, unknown>;
    }
  } catch {
    return null;
  }
  return null;
}

function extractConversationIdFromOutput(outputPreview: string | null): string | null {
  if (!outputPreview) {
    return null;
  }
  try {
    const parsed: unknown = JSON.parse(outputPreview);
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
      const rec = parsed as Record<string, unknown>;
      const direct =
        unwrapArgString(rec.conversationId) ??
        unwrapArgString(rec.conversation_id) ??
        unwrapArgString(rec.subagentId);
      if (direct && UUID_RE.test(direct)) {
        return direct.match(UUID_RE)?.[0] ?? null;
      }
    }
  } catch {
    // Non-JSON output text
  }
  const keyed = CONVO_ID_OUTPUT_RE.exec(outputPreview);
  if (keyed?.[1]) {
    return keyed[1];
  }
  const anyUuid = UUID_RE.exec(outputPreview);
  return anyUuid?.[0] ?? null;
}

function normalizeToolKey(name: string): string {
  const lower = name.trim().toLowerCase();
  const slashIdx = lower.lastIndexOf("/");
  const base = slashIdx >= 0 ? lower.slice(slashIdx + 1) : lower;
  const colonIdx = base.lastIndexOf(":");
  if (colonIdx >= 0 && base.slice(0, colonIdx) === "default_api") {
    return base.slice(colonIdx + 1);
  }
  return base;
}

function isInvokeSubagentTool(
  name: string,
  args: Record<string, unknown> | null,
): boolean {
  const key = normalizeToolKey(name);
  if (
    key === "invoke_subagent" ||
    key === "invoke subagent" ||
    key === "launch subagent" ||
    key.startsWith("subagent:")
  ) {
    return true;
  }
  if (
    args &&
    (typeof args.TypeName === "string" || typeof args.typeName === "string") &&
    (typeof args.Role === "string" || typeof args.role === "string") &&
    (typeof args.Prompt === "string" || typeof args.prompt === "string")
  ) {
    return true;
  }
  return false;
}

function isManageSubagentsTool(name: string): boolean {
  const key = normalizeToolKey(name);
  return key === "manage_subagents" || key === "manage subagents";
}

function isSwarmTool(name: string): boolean {
  const key = normalizeToolKey(name);
  return key === "swarm";
}

function isWorkflowTool(name: string): boolean {
  const key = normalizeToolKey(name);
  return key === "run_workflow" || key === "run workflow";
}

function isCrowdControlDispatchTool(name: string): boolean {
  const key = normalizeToolKey(name);
  return (
    key === "crowd_control_scout" ||
    key === "crowd_control_raven" ||
    key === "crowd_control_fork_murder" ||
    key === "crowd_control_dispatch_cold"
  );
}

function isFileMutationTool(name: string): boolean {
  const key = normalizeToolKey(name);
  return (
    key === "write_file" ||
    key === "edit_file" ||
    key === "create_file" ||
    key === "replace_file_content" ||
    key === "multi_replace_file_content" ||
    key === "write file" ||
    key === "edit file"
  );
}

function isUpdateFocusTool(name: string): boolean {
  const key = normalizeToolKey(name);
  return key === "update_focus" || key === "update focus";
}

function isUpdateStepsTool(name: string): boolean {
  const key = normalizeToolKey(name);
  return key === "update_steps" || key === "update steps";
}

function isManageTaskTool(name: string): boolean {
  const key = normalizeToolKey(name);
  return key === "manage_task" || key === "manage task";
}

async function scanArtifactsRecursive(
  rootDir: string,
  currentDir: string,
  items: ArtifactItem[],
): Promise<void> {
  let entries: Dirent[];
  try {
    entries = await fs.readdir(currentDir, { withFileTypes: true });
  } catch (err) {
    if ((err as NodeJS.ErrnoException).code === "ENOENT") {
      return;
    }
    throw err;
  }

  const subdirs: string[] = [];
  const fileEntries: Array<{ readonly fullPath: string; readonly name: string }> = [];

  for (const entry of entries) {
    if (isExcludedEntryName(entry.name) || entry.isSymbolicLink()) {
      continue;
    }

    const fullPath = path.join(currentDir, entry.name);
    if (entry.isDirectory()) {
      subdirs.push(fullPath);
    } else if (entry.isFile()) {
      fileEntries.push({ fullPath, name: entry.name });
    }
  }

  await Promise.all([
    ...fileEntries.map(async ({ fullPath, name }) => {
      try {
        const stat = await fs.stat(fullPath);
        const rel = path.relative(rootDir, fullPath).split(path.sep).join("/");
        items.push({
          path: rel,
          name,
          mimeType: inferMimeType(name),
          sizeBytes: stat.size,
          updatedAt: stat.mtime.toISOString(),
        });
      } catch {
        // Skip transient or unreadable files without failing overview generation
      }
    }),
    ...subdirs.map((subDir) => scanArtifactsRecursive(rootDir, subDir, items)),
  ]);
}

function isBrainArtifactPath(filePath: string): boolean {
  const normalized = filePath.replace(/\\/g, "/").toLowerCase();
  return (
    normalized.includes("/.gemini/antigravity/brain/") ||
    normalized.startsWith(".gemini/antigravity/brain/") ||
    normalized.includes("/.gemini/antigravity-cli/brain/") ||
    normalized.startsWith(".gemini/antigravity-cli/brain/")
  );
}

function parsePositiveNumber(value: unknown): number | null {
  if (typeof value === "number" && Number.isFinite(value) && value > 0) {
    return Math.round(value);
  }
  if (typeof value === "string") {
    const num = Number(value.trim());
    if (Number.isFinite(num) && num > 0) {
      return Math.round(num);
    }
  }
  return null;
}

function isScheduleToolName(name: string): boolean {
  const key = normalizeToolKey(name);
  return (
    key === "schedule" ||
    key === "run schedule" ||
    key.includes("schedule")
  );
}

function computeFiresAt(startedAt: string | null, durationSeconds: number | null): string | null {
  if (!startedAt || !durationSeconds || durationSeconds <= 0) {
    return null;
  }
  const startMs = Date.parse(startedAt);
  if (!Number.isFinite(startMs)) {
    return null;
  }
  return new Date(startMs + durationSeconds * 1000).toISOString();
}

export function extractBackgroundTasksFromSteps(
  steps: readonly TranscriptStep[],
): BackgroundTaskItem[] {
  const tasksMap = new Map<string, BackgroundTaskItem>();
  let taskCounter = 0;

  for (const step of steps) {
    for (const toolCall of step.toolCalls) {
      const args = parseArgsObject(toolCall.argsJson);
      const key = normalizeToolKey(toolCall.name);

      if (isManageTaskTool(toolCall.name)) {
        const action = unwrapArgString(args?.Action ?? args?.action)?.toLowerCase();
        const targetId = unwrapArgString(args?.TaskId ?? args?.taskId);
        if (action === "kill" && targetId) {
          const existing = tasksMap.get(targetId);
          if (existing && existing.status === "running") {
            tasksMap.set(targetId, { ...existing, status: "done" });
          }
        }
        continue;
      }

      if (isScheduleToolName(toolCall.name)) {
        taskCounter += 1;
        const id = toolCall.id ?? `schedule-${step.stepIndex}-${taskCounter}`;
        const durationSeconds = parsePositiveNumber(
          args?.DurationSeconds ?? args?.durationSeconds,
        );
        const cronExpression = unwrapArgString(
          args?.CronExpression ?? args?.cronExpression,
        );
        const isDaemon = Boolean(args?.IsDaemon ?? args?.isDaemon);
        const promptPreview = unwrapArgString(args?.Prompt ?? args?.prompt);
        const kind: BackgroundTaskKind = isDaemon
          ? "daemon"
          : cronExpression
            ? "cron"
            : "schedule";
        const title = cronExpression
          ? `Cron (${cronExpression})`
          : isDaemon
            ? "Background Daemon"
            : "Scheduled Timer";
        const startedAt = step.createdAt || null;
        const firesAt = computeFiresAt(startedAt, durationSeconds);
        let status: "running" | "done" | "error" = toolCall.status;
        if (
          status === "running" &&
          firesAt &&
          !cronExpression &&
          !isDaemon &&
          Date.parse(firesAt) < Date.now() - 30_000
        ) {
          status = "done";
        }
        tasksMap.set(id, {
          id,
          kind,
          title,
          status,
          summary: promptPreview ?? toolCall.summary ?? null,
          durationSeconds,
          cronExpression,
          startedAt,
          firesAt,
        });
      } else if (
        (key === "run_command" || key === "run command") &&
        (Boolean(args?.IsDaemon ?? args?.isDaemon) ||
          (toolCall.outputPreview ?? "").includes("running as a background task") ||
          (toolCall.outputPreview ?? "").includes("background task"))
      ) {
        taskCounter += 1;
        const id = toolCall.id ?? `bgcmd-${step.stepIndex}-${taskCounter}`;
        const isDaemon = Boolean(args?.IsDaemon ?? args?.isDaemon);
        const summary =
          unwrapArgString(args?.toolSummary ?? args?.CommandLine ?? args?.command) ??
          toolCall.summary ??
          null;
        tasksMap.set(id, {
          id,
          kind: isDaemon ? "daemon" : "command",
          title: isDaemon ? "Background Daemon" : "Background Command",
          status: toolCall.status,
          summary,
          durationSeconds: null,
          cronExpression: null,
          startedAt: step.createdAt || null,
          firesAt: null,
        });
      }
    }
  }

  return Array.from(tasksMap.values());
}

interface MutableSubagentEntry {
  id: string;
  role: string;
  status: string;
  typeName: string | null;
  conversationId: string | null;
  model: string | null;
  promptPreview: string | null;
  resultPreview: string | null;
  startedAt: string | null;
  updatedAt: string | null;
  source: SubagentSource;
  artifactCount: number;
  stepCount: number;
  launchedStepIndex: number;
  explicitlyCancelled: boolean;
}

function truncatePreview(raw: string | null | undefined, maxChars = 180): string | null {
  if (!raw) {
    return null;
  }
  const cleaned = raw.replace(/\s+/g, " ").trim();
  if (!cleaned) {
    return null;
  }
  return cleaned.length > maxChars ? `${cleaned.slice(0, maxChars - 1)}…` : cleaned;
}

function extractOverviewFromSteps(
  steps: readonly TranscriptStep[],
  parentIsActive: boolean = false,
): {
  modifiedFiles: string[];
  subagents: MutableSubagentEntry[];
  backgroundTasks: BackgroundTaskItem[];
  focus: string | null;
  agentSteps: AgentStepItem[];
  toolStats: ToolActivityStats;
} {
  const modifiedSet = new Set<string>();
  const subagentsMap = new Map<string, MutableSubagentEntry>();
  const subagentKeyByConvoId = new Map<string, string>();
  const completedConvoIds = new Set<string>();
  let subagentCounter = 0;

  let latestFocus: string | null = null;
  let latestSteps: AgentStepItem[] = [];

  let totalToolCalls = 0;
  let runningToolCalls = 0;
  let errorToolCalls = 0;
  const allRecentTools: ToolActivitySummaryItem[] = [];

  // Track any later messages/steps that reference a launched subagent conversationId (indicating reply arrived)
  for (const step of steps) {
    if (step.content) {
      for (const [convoId] of subagentKeyByConvoId) {
        if (step.content.includes(convoId)) {
          completedConvoIds.add(convoId);
        }
      }
    }

    for (const toolCall of step.toolCalls) {
      const args = parseArgsObject(toolCall.argsJson);
      const key = normalizeToolKey(toolCall.name);

      if (isUpdateFocusTool(toolCall.name)) {
        const focusText = unwrapArgString(args?.focus ?? args?.Focus);
        if (focusText && focusText.trim().length > 0) {
          latestFocus = focusText.trim();
        }
        continue;
      }

      if (isUpdateStepsTool(toolCall.name)) {
        const rawSteps = args?.steps ?? args?.Steps;
        if (Array.isArray(rawSteps)) {
          const parsed: AgentStepItem[] = [];
          for (const item of rawSteps) {
            if (!item || typeof item !== "object") continue;
            const rec = item as Record<string, unknown>;
            const title = unwrapArgString(rec.title ?? rec.Title)?.trim();
            const rawStatus = unwrapArgString(rec.status ?? rec.Status)?.toLowerCase() as
              | AgentStepStatus
              | undefined;
            if (title) {
              parsed.push({
                title,
                status:
                  rawStatus && VALID_AGENT_STEP_STATUSES.has(rawStatus)
                    ? rawStatus
                    : "pending",
              });
            }
          }
          if (parsed.length > 0) {
            latestSteps = parsed;
          }
        }
        continue;
      }

      totalToolCalls += 1;
      if (toolCall.status === "running") runningToolCalls += 1;
      if (toolCall.status === "error") errorToolCalls += 1;
      allRecentTools.push({
        id: toolCall.id,
        name: toolCall.name,
        status: toolCall.status,
        summary: truncatePreview(
          toolCall.summary ??
            unwrapArgString(
              args?.toolSummary ??
                args?.Path ??
                args?.path ??
                args?.Role ??
                args?.CommandLine,
            ),
          120,
        ),
        createdAt: step.createdAt || null,
        errorPreview:
          toolCall.status === "error" ? truncatePreview(toolCall.outputPreview, 180) : null,
      });

      if (isFileMutationTool(toolCall.name)) {
        const rawPath = unwrapArgString(
          args?.Path ?? args?.path ?? args?.TargetFile ?? args?.filePath,
        );
        if (rawPath && rawPath.trim().length > 0 && !isBrainArtifactPath(rawPath)) {
          modifiedSet.add(rawPath.trim());
        }
      } else if (isInvokeSubagentTool(toolCall.name, args)) {
        subagentCounter += 1;
        const id = toolCall.id ?? `subagent-${step.stepIndex}-${subagentCounter}`;
        const typeName =
          unwrapArgString(args?.TypeName ?? args?.typeName) ?? null;
        const role =
          unwrapArgString(args?.Role ?? args?.role) ??
          typeName ??
          (toolCall.name.includes(":") ? toolCall.name.split(":").slice(1).join(":").trim() : null) ??
          "Subagent";
        const conversationId = extractConversationIdFromOutput(toolCall.outputPreview);
        const model = unwrapArgString(args?.Model ?? args?.model) ?? null;
        const promptPreview = truncatePreview(
          unwrapArgString(args?.Prompt ?? args?.prompt) ?? toolCall.summary,
          180,
        );

        const entry: MutableSubagentEntry = {
          id,
          role,
          status: toolCall.status,
          typeName,
          conversationId,
          model,
          promptPreview,
          resultPreview:
            toolCall.status === "error"
              ? truncatePreview(toolCall.outputPreview, 180)
              : null,
          startedAt: step.createdAt || null,
          updatedAt: step.createdAt || null,
          source: "tool_call",
          artifactCount: 0,
          stepCount: 0,
          launchedStepIndex: step.stepIndex,
          explicitlyCancelled: false,
        };
        subagentsMap.set(id, entry);
        if (conversationId) {
          subagentKeyByConvoId.set(conversationId, id);
        }
      } else if (isManageSubagentsTool(toolCall.name)) {
        const action = unwrapArgString(args?.Action ?? args?.action)?.toLowerCase();
        if (action === "kill_all") {
          for (const entry of subagentsMap.values()) {
            if (entry.source === "tool_call" && !entry.explicitlyCancelled) {
              entry.status = "cancelled";
              entry.explicitlyCancelled = true;
              entry.updatedAt = step.createdAt || entry.updatedAt;
            }
          }
        } else if (action === "kill") {
          const ids = args?.ConversationIds ?? args?.conversationIds;
          if (Array.isArray(ids)) {
            for (const rawId of ids) {
              const cid = unwrapArgString(rawId);
              if (!cid) continue;
              const keyMatch = subagentKeyByConvoId.get(cid);
              const entry = keyMatch ? subagentsMap.get(keyMatch) : subagentsMap.get(cid);
              if (entry) {
                entry.status = "cancelled";
                entry.explicitlyCancelled = true;
                entry.updatedAt = step.createdAt || entry.updatedAt;
              }
            }
          }
        }
      } else if (isSwarmTool(toolCall.name)) {
        const action = unwrapArgString(args?.action ?? args?.Action)?.toLowerCase();
        const baseName = unwrapArgString(args?.name ?? args?.Name);
        if (action === "add" && baseName) {
          const brief = truncatePreview(unwrapArgString(args?.brief ?? args?.Brief), 180);
          const model = unwrapArgString(args?.model ?? args?.Model) ?? null;
          const tasks = Array.isArray(args?.tasks) ? args.tasks : null;
          const count = tasks ? tasks.length : parsePositiveNumber(args?.n) ?? 1;
          const workerNames =
            count > 1
              ? Array.from({ length: count }, (_, idx) => `${baseName}-${idx + 1}`)
              : [baseName];
          for (const workerName of workerNames) {
            const wid = `swarm:${workerName}`;
            subagentsMap.set(wid, {
              id: wid,
              role: workerName,
              status: toolCall.status === "error" ? "error" : "running",
              typeName: "swarm",
              conversationId: null,
              model,
              promptPreview: brief,
              resultPreview: null,
              startedAt: step.createdAt || null,
              updatedAt: step.createdAt || null,
              source: "swarm",
              artifactCount: 0,
              stepCount: 0,
              launchedStepIndex: step.stepIndex,
              explicitlyCancelled: false,
            });
          }
        } else if (action === "kill" && baseName) {
          const entry = subagentsMap.get(`swarm:${baseName}`);
          if (entry) {
            entry.status = "cancelled";
            entry.explicitlyCancelled = true;
            entry.updatedAt = step.createdAt || entry.updatedAt;
          }
        }
      } else if (isWorkflowTool(toolCall.name)) {
        subagentCounter += 1;
        const id = toolCall.id ?? `workflow-${step.stepIndex}-${subagentCounter}`;
        const desc =
          unwrapArgString(args?.Description ?? args?.description) ??
          toolCall.summary ??
          "Workflow";
        subagentsMap.set(id, {
          id,
          role: truncatePreview(desc, 72) ?? "Workflow",
          status: toolCall.status,
          typeName: "workflow",
          conversationId: null,
          model: null,
          promptPreview: truncatePreview(desc, 180),
          resultPreview:
            toolCall.status !== "running"
              ? truncatePreview(toolCall.outputPreview, 180)
              : null,
          startedAt: step.createdAt || null,
          updatedAt: step.createdAt || null,
          source: "workflow",
          artifactCount: 0,
          stepCount: 0,
          launchedStepIndex: step.stepIndex,
          explicitlyCancelled: false,
        });
      } else if (isCrowdControlDispatchTool(toolCall.name)) {
        subagentCounter += 1;
        const id = toolCall.id ?? `cc-${step.stepIndex}-${subagentCounter}`;
        const roleLabel =
          key === "crowd_control_raven"
            ? "Crowd-Control Raven"
            : key === "crowd_control_scout"
              ? "Crowd-Control Scout"
              : key === "crowd_control_fork_murder"
                ? "Crowd-Control Murder"
                : "Crowd-Control Crows";
        subagentsMap.set(id, {
          id,
          role: roleLabel,
          status: toolCall.status,
          typeName: "crowd-control",
          conversationId: null,
          model: unwrapArgString(args?.model ?? args?.profile) ?? null,
          promptPreview: truncatePreview(
            unwrapArgString(args?.prompt ?? args?.goal ?? args?.question) ?? toolCall.summary,
            180,
          ),
          resultPreview:
            toolCall.status !== "running"
              ? truncatePreview(toolCall.outputPreview, 180)
              : null,
          startedAt: step.createdAt || null,
          updatedAt: step.createdAt || null,
          source: "swarm",
          artifactCount: 0,
          stepCount: 0,
          launchedStepIndex: step.stepIndex,
          explicitlyCancelled: false,
        });
      }
    }
  }

  // Reconcile transcript-only subagents whose launch call finished immediately while parent is still active
  for (const entry of subagentsMap.values()) {
    if (entry.explicitlyCancelled || entry.status === "error") {
      continue;
    }
    if (
      entry.source === "tool_call" &&
      entry.status === "done" &&
      parentIsActive &&
      entry.conversationId &&
      !completedConvoIds.has(entry.conversationId)
    ) {
      entry.status = "running";
    }
  }

  const recentTools = allRecentTools.slice(-MAX_RECENT_TOOLS).reverse();

  return {
    modifiedFiles: Array.from(modifiedSet),
    subagents: Array.from(subagentsMap.values()),
    backgroundTasks: extractBackgroundTasksFromSteps(steps),
    focus: latestFocus,
    agentSteps: latestSteps,
    toolStats: {
      totalCalls: totalToolCalls,
      runningCount: runningToolCalls,
      errorCount: errorToolCalls,
      recentTools,
    },
  };
}

async function inspectChildBrainSummary(
  brainDir: string,
  childConversationId: string,
  transcriptStore?: TranscriptStore | undefined,
): Promise<{
  artifactCount: number;
  stepCount: number;
  resultPreview: string | null;
  model: string | null;
} | null> {
  try {
    assertSafeConversationId(childConversationId, brainDir);
    const childDir = path.resolve(brainDir, childConversationId);
    const stat = await fs.stat(childDir);
    if (!stat.isDirectory()) {
      return null;
    }
    const [childArtifacts, folded] = await Promise.all([
      (async () => {
        const items: ArtifactItem[] = [];
        await scanArtifactsRecursive(childDir, childDir, items);
        return items;
      })(),
      transcriptStore
        ? transcriptStore
            .readSnapshot(brainDir, childConversationId)
            .then((snap) => snap.steps)
            .catch(() => [] as TranscriptStep[])
        : readTranscript(brainDir, childConversationId)
            .then((raw) => foldToolResultSteps(raw))
            .catch(() => [] as TranscriptStep[]),
    ]);
    let resultPreview: string | null = null;
    let model: string | null = null;
    for (let i = folded.length - 1; i >= 0; i -= 1) {
      const s = folded[i];
      if (!model && s?.model) {
        model = s.model;
      }
      if (!resultPreview && s?.role === "assistant" && s.content?.trim()) {
        resultPreview = truncatePreview(s.content, 200);
      }
      if (resultPreview && model) {
        break;
      }
    }
    return {
      artifactCount: childArtifacts.length,
      stepCount: folded.length,
      resultPreview,
      model,
    };
  } catch {
    return null;
  }
}

function toPublicSubagentItem(entry: MutableSubagentEntry): SubagentOverviewItem {
  return {
    id: entry.id,
    role: entry.role,
    status: entry.status,
    ...(entry.typeName !== null ? { typeName: entry.typeName } : {}),
    ...(entry.conversationId !== null ? { conversationId: entry.conversationId } : {}),
    ...(entry.model !== null ? { model: entry.model } : {}),
    ...(entry.promptPreview !== null ? { promptPreview: entry.promptPreview } : {}),
    ...(entry.resultPreview !== null ? { resultPreview: entry.resultPreview } : {}),
    ...(entry.startedAt !== null ? { startedAt: entry.startedAt } : {}),
    ...(entry.updatedAt !== null ? { updatedAt: entry.updatedAt } : {}),
    source: entry.source,
    ...(entry.artifactCount > 0 ? { artifactCount: entry.artifactCount } : {}),
    ...(entry.stepCount > 0 ? { stepCount: entry.stepCount } : {}),
  };
}

/**
 * Lists safe read-only artifacts under `<brainDir>/<conversationId>/`
 * (excluding dotfiles/dotdirs like `.system_generated` and `scratch/`),
 * and extracts complete agent work: modified files, reconciled subagents (including
 * live child conversations), background tasks/schedules, focus, checklist steps,
 * recent tool execution stats, and optional git/queue/timer telemetry.
 */
export async function listConversationOverview(
  brainDir: string,
  conversationId: string,
  steps?: readonly TranscriptStep[],
  extraBackgroundTasks?: readonly BackgroundTaskItem[],
  extras?: ListOverviewExtras,
): Promise<ConversationOverview> {
  assertSafeConversationId(conversationId);
  const convDir = path.resolve(brainDir, conversationId);
  const artifacts: ArtifactItem[] = [];

  await scanArtifactsRecursive(convDir, convDir, artifacts);
  artifacts.sort((a, b) => a.path.localeCompare(b.path));

  const extracted = steps
    ? extractOverviewFromSteps(steps, extras?.parentIsActive ?? false)
    : {
        modifiedFiles: [] as string[],
        subagents: [] as MutableSubagentEntry[],
        backgroundTasks: [] as BackgroundTaskItem[],
        focus: null as string | null,
        agentSteps: [] as AgentStepItem[],
        toolStats: {
          totalCalls: 0,
          runningCount: 0,
          errorCount: 0,
          recentTools: [],
        } as ToolActivityStats,
      };

  // Reconcile with authoritative Live Antigravity 2.0 child conversations when available
  const subagentsByConvoId = new Map<string, MutableSubagentEntry>();
  for (const sub of extracted.subagents) {
    if (sub.conversationId) {
      subagentsByConvoId.set(sub.conversationId, sub);
    }
  }

  for (const child of extras?.liveChildConversations ?? []) {
    const liveStatus =
      child.runState === "RUN_STATE_RUNNING" || child.runState === "RUN_STATE_CANCELLING"
        ? "running"
        : "done";
    const existing = subagentsByConvoId.get(child.id);
    if (existing) {
      if (!existing.explicitlyCancelled) {
        existing.status = liveStatus;
      }
      existing.updatedAt = child.updatedAt || existing.updatedAt;
      if (!existing.resultPreview && child.summary) {
        existing.resultPreview = truncatePreview(child.summary, 180);
      }
      if (existing.role === "Subagent" && child.title) {
        existing.role = child.title;
      }
    } else {
      const added: MutableSubagentEntry = {
        id: child.id,
        role: child.title || "Subagent",
        status: liveStatus,
        typeName: "subagent",
        conversationId: child.id,
        model: null,
        promptPreview: truncatePreview(child.summary, 180),
        resultPreview: null,
        startedAt: child.createdAt ?? child.updatedAt,
        updatedAt: child.updatedAt,
        source: "live_child",
        artifactCount: 0,
        stepCount: 0,
        launchedStepIndex: -1,
        explicitlyCancelled: false,
      };
      extracted.subagents.push(added);
      subagentsByConvoId.set(child.id, added);
    }
  }

  // Enrich subagents that have a child conversationId on disk (bounded to latest 10)
  const inspectTargets = extracted.subagents
    .filter((s) => Boolean(s.conversationId))
    .slice(-10);
  await Promise.all(
    inspectTargets.map(async (sub) => {
      const stats = await inspectChildBrainSummary(
        brainDir,
        sub.conversationId!,
        extras?.transcriptStore,
      );
      if (!stats) return;
      sub.artifactCount = stats.artifactCount;
      sub.stepCount = stats.stepCount;
      if (stats.resultPreview) {
        sub.resultPreview = stats.resultPreview;
      }
      if (!sub.model && stats.model) {
        sub.model = stats.model;
      }
    }),
  );

  // Sort subagents: running first, then newest first
  extracted.subagents.sort((a, b) => {
    const aRunning = a.status === "running" ? 1 : 0;
    const bRunning = b.status === "running" ? 1 : 0;
    if (aRunning !== bRunning) return bRunning - aRunning;
    return (b.updatedAt ?? b.startedAt ?? "").localeCompare(
      a.updatedAt ?? a.startedAt ?? "",
    );
  });

  // Merge live engine background tasks (taking precedence by id so active timers show live state)
  const mergedTasks = new Map<string, BackgroundTaskItem>();
  for (const task of extracted.backgroundTasks) {
    mergedTasks.set(task.id, task);
  }
  for (const liveTask of extraBackgroundTasks ?? []) {
    mergedTasks.set(liveTask.id, liveTask);
  }
  const orderedTasks = Array.from(mergedTasks.values()).sort((a, b) => {
    if (a.status === "running" && b.status !== "running") return -1;
    if (a.status !== "running" && b.status === "running") return 1;
    return (b.startedAt ?? "").localeCompare(a.startedAt ?? "");
  });

  return {
    conversationId,
    artifacts,
    modifiedFiles: extracted.modifiedFiles,
    subagents: extracted.subagents.map(toPublicSubagentItem),
    backgroundTasks: orderedTasks,
    focus: extracted.focus,
    steps: extracted.agentSteps,
    toolStats: extracted.toolStats,
    ...(extras?.gitSummary !== undefined ? { gitSummary: extras.gitSummary } : {}),
    ...(extras?.queuedMessages !== undefined
      ? { queuedMessages: extras.queuedMessages }
      : {}),
    ...(extras?.pendingPermissionsCount !== undefined
      ? { pendingPermissionsCount: extras.pendingPermissionsCount }
      : {}),
    ...(extras?.pendingElicitationsCount !== undefined
      ? { pendingElicitationsCount: extras.pendingElicitationsCount }
      : {}),
    ...(extras?.contextUsage !== undefined ? { contextUsage: extras.contextUsage } : {}),
    ...(extras?.permissionMode !== undefined
      ? { permissionMode: extras.permissionMode }
      : {}),
    ...(extras?.activityPhase !== undefined ? { activityPhase: extras.activityPhase } : {}),
    ...(extras?.persistentTimers !== undefined
      ? { persistentTimers: extras.persistentTimers }
      : {}),
  };
}

/**
 * Reads a child subagent's full work detail (folded transcript steps, artifacts,
 * and modified files) for drill-down inspection from the Session Inspector drawer.
 */
export async function readSubagentDetail(options: {
  readonly brainDir: string;
  readonly parentConversationId: string;
  readonly subagentConversationId: string;
  readonly fallbackRole?: string | undefined;
  readonly fallbackTypeName?: string | null | undefined;
  readonly fallbackStatus?: string | undefined;
  readonly fallbackModel?: string | null | undefined;
  readonly fallbackSummary?: string | null | undefined;
  readonly fallbackStartedAt?: string | null | undefined;
  readonly fallbackUpdatedAt?: string | null | undefined;
  readonly existingSteps?: readonly TranscriptStep[] | undefined;
  readonly transcriptStore?: TranscriptStore | undefined;
}): Promise<SubagentDetailResponse> {
  assertSafeConversationId(options.parentConversationId);
  assertSafeConversationId(options.subagentConversationId, options.brainDir);

  const childDir = path.resolve(options.brainDir, options.subagentConversationId);
  const artifacts: ArtifactItem[] = [];
  await scanArtifactsRecursive(childDir, childDir, artifacts);
  artifacts.sort((a, b) => a.path.localeCompare(b.path));

  const steps =
    options.existingSteps !== undefined
      ? [...options.existingSteps]
      : options.transcriptStore
        ? await options.transcriptStore
            .readSnapshot(options.brainDir, options.subagentConversationId)
            .then((snap) => snap.steps)
            .catch(() => [] as TranscriptStep[])
        : foldToolResultSteps(
            await readTranscript(
              options.brainDir,
              options.subagentConversationId,
            ).catch(() => [] as TranscriptStep[]),
          );

  const extracted = extractOverviewFromSteps(steps, false);

  let inferredModel: string | null = options.fallbackModel ?? null;
  for (let i = steps.length - 1; i >= 0; i -= 1) {
    if (!inferredModel && steps[i]?.model) {
      inferredModel = steps[i]!.model;
      break;
    }
  }

  return {
    parentConversationId: options.parentConversationId,
    conversationId: options.subagentConversationId,
    role: options.fallbackRole ?? "Subagent",
    typeName: options.fallbackTypeName ?? null,
    status: options.fallbackStatus ?? "done",
    model: inferredModel,
    summary: options.fallbackSummary ?? null,
    startedAt: options.fallbackStartedAt ?? steps[0]?.createdAt ?? null,
    updatedAt:
      options.fallbackUpdatedAt ?? steps[steps.length - 1]?.createdAt ?? null,
    steps,
    artifacts,
    modifiedFiles: extracted.modifiedFiles,
  };
}

async function resolveSafeArtifactPath(
  brainDir: string,
  conversationId: string,
  relativePath: string,
): Promise<{
  readonly realTargetPath: string;
  readonly normalizedRel: string;
  readonly name: string;
  readonly stat: fsSync.Stats;
}> {
  assertSafeConversationId(conversationId);

  if (
    !relativePath ||
    relativePath.includes("\0") ||
    path.isAbsolute(relativePath) ||
    /^[a-zA-Z]:/.test(relativePath) ||
    relativePath.startsWith("/") ||
    relativePath.startsWith("\\")
  ) {
    throw new Error(`Invalid artifact path: ${relativePath}`);
  }

  const segments = relativePath.split(/[\\/]+/);
  if (
    segments.length === 0 ||
    segments.some(
      (seg) =>
        seg.length === 0 ||
        seg === "." ||
        seg === ".." ||
        isExcludedEntryName(seg),
    )
  ) {
    throw new Error(`Forbidden artifact path: ${relativePath}`);
  }

  const convDir = path.resolve(brainDir, conversationId);
  const targetPath = path.resolve(convDir, ...segments);
  const relCheck = path.relative(convDir, targetPath);

  if (
    !relCheck ||
    relCheck.startsWith("..") ||
    path.isAbsolute(relCheck)
  ) {
    throw new Error(`Artifact path escapes conversation root: ${relativePath}`);
  }

  // Verify realpath containment to guard against symlink escapes
  const [realConvDir, realTargetPath] = await Promise.all([
    fs.realpath(convDir),
    fs.realpath(targetPath),
  ]);
  const realRel = path.relative(realConvDir, realTargetPath);
  if (
    !realRel ||
    realRel.startsWith("..") ||
    path.isAbsolute(realRel) ||
    realRel.split(path.sep).some((seg) => isExcludedEntryName(seg))
  ) {
    throw new Error(`Artifact path escapes safe containment: ${relativePath}`);
  }

  const stat = await fs.stat(realTargetPath);
  if (!stat.isFile()) {
    throw new Error(`Artifact path is not a regular file: ${relativePath}`);
  }

  const normalizedRel = segments.join("/");
  const name = segments[segments.length - 1] ?? normalizedRel;
  return { realTargetPath, normalizedRel, name, stat };
}

/**
 * Opens a stream descriptor for an artifact file without buffering its full bytes in RAM.
 */
export async function openArtifactStream(
  brainDir: string,
  conversationId: string,
  relativePath: string,
): Promise<ArtifactStreamDescriptor> {
  const { realTargetPath, normalizedRel, name, stat } =
    await resolveSafeArtifactPath(brainDir, conversationId, relativePath);
  return {
    path: normalizedRel,
    name,
    mimeType: inferMimeType(name),
    sizeBytes: stat.size,
    updatedAt: stat.mtime.toISOString(),
    etag: `W/"${stat.size}-${Math.trunc(stat.mtimeMs)}"`,
    createReadStream: () => fsSync.createReadStream(realTargetPath),
  };
}

/**
 * Reads a single artifact file inside `<brainDir>/<conversationId>/`,
 * rejecting path traversal, hidden directories, and `scratch/`.
 */
export async function readArtifactFile(
  brainDir: string,
  conversationId: string,
  relativePath: string,
): Promise<ArtifactFileContent> {
  const { realTargetPath, normalizedRel, name, stat } =
    await resolveSafeArtifactPath(brainDir, conversationId, relativePath);
  const content = await fs.readFile(realTargetPath);

  return {
    path: normalizedRel,
    name,
    mimeType: inferMimeType(name),
    sizeBytes: stat.size,
    updatedAt: stat.mtime.toISOString(),
    content,
  };
}
