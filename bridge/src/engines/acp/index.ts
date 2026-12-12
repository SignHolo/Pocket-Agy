import crypto from "node:crypto";
import fs from "node:fs/promises";
import { loadProjects, type ProjectItem } from "../../services/projectRegistry.js";
import type {
  ConversationSummary,
  EngineAdapter,
  EngineCapabilities,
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
  readonly prompt?: string | undefined;
  readonly attachments?: readonly AcpAttachmentInput[] | undefined;
}

export interface AcpSendMessageInput {
  readonly conversationId: string;
  readonly content: string;
  readonly model?: string | undefined;
  readonly effort?: string | undefined;
  readonly attachments?: readonly AcpAttachmentInput[] | undefined;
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
      readonly type: "conversation.state";
      readonly conversationId: string;
      readonly runState: RunState;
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

interface PendingPermission {
  readonly requestId: string;
  readonly conversationId: string;
  readonly rpcId: string | number;
  readonly toolName: string;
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

interface AcpSessionRecord {
  summary: ConversationSummary;
  readonly steps: TranscriptStep[];
  activeTurn: ActiveTurnAccumulator | null;
  nextTurnId: number;
  lastModel: string | null;
  lastEffort: string | null;
}

export interface AcpEngineOptions {
  readonly projectsDir?: string | undefined;
  readonly defaultCwd?: string | undefined;
  readonly transportFactory?: AcpTransportFactory | undefined;
  readonly client?: AcpClient | undefined;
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

/**
 * Secondary opt-in Interactive ACP engine backed by official `agy acp` (ACP v1 JSON-RPC over stdio).
 */
export class AcpEngine implements EngineAdapter {
  public readonly kind = "acp" as const;
  public readonly capabilities = ACP_CAPABILITIES;

  private readonly projectsDir: string | undefined;
  private readonly defaultCwd: string;
  private readonly client: AcpClient;
  private readonly sessions = new Map<string, AcpSessionRecord>();
  private readonly pendingPermissions = new Map<string, PendingPermission>();
  private readonly pendingElicitations = new Map<string, PendingElicitation>();
  private readonly listeners = new Set<(event: AcpBridgeEvent) => void>();
  private readonly deltaListeners = new Set<(delta: AcpConversationsDelta) => void>();
  private readonly observedAvailableModelIds = new Set<string>();
  private readonly observedConfigModelValues = new Set<string>();
  private readonly observedThoughtLevels = new Set<string>();

  public constructor(options: AcpEngineOptions = {}) {
    this.projectsDir = options.projectsDir;
    this.defaultCwd = options.defaultCwd ?? process.cwd();
    this.client = options.client ?? new AcpClient(options.transportFactory);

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
    const record = this.sessions.get(conversationId);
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
      .filter((p) => p.conversationId === conversationId)
      .map((p) => ({
        requestId: p.requestId,
        toolName: p.toolName,
        summary: p.summary,
        commandOrPath: p.commandOrPath,
      }));

    const pendingElicitations = Array.from(this.pendingElicitations.values())
      .filter((e) => e.conversationId === conversationId)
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
    return this.sessions.has(conversationId);
  }

  public getConversation(conversationId: string): ConversationSummary | null {
    return this.sessions.get(conversationId)?.summary ?? null;
  }

  public getTranscript(
    conversationId: string,
    afterStepIndex: number = -1,
  ): TranscriptStep[] {
    const record = this.sessions.get(conversationId);
    if (!record) {
      return [];
    }
    return afterStepIndex < 0
      ? [...record.steps]
      : record.steps.filter((s) => s.stepIndex > afterStepIndex);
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
      pinned: false,
      starred: false,
      archived: false,
      createdAt: now,
      updatedAt: now,
      capabilities: ACP_CAPABILITIES,
    };

    this.sessions.set(sessionId, {
      summary,
      steps: [],
      activeTurn: null,
      nextTurnId: 1,
      lastModel: input.model ?? null,
      lastEffort: input.effort ?? null,
    });
    this.emitDelta({ upserted: [summary], deletedIds: [] });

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
      });
      return this.sessions.get(sessionId)?.summary ?? summary;
    }

    return summary;
  }

  public async sendMessage(input: AcpSendMessageInput): Promise<void> {
    const record = this.sessions.get(input.conversationId);
    if (!record) {
      throw new AcpNotFoundError(
        `ACP session '${input.conversationId}' was not found.`,
      );
    }

    await this.syncSessionConfigOptions(
      input.conversationId,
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

    // If steering an active turn, flush any partial assistant work into a step before starting the new turn
    if (record.activeTurn) {
      this.finalizeTurnIntoStep(record, record.activeTurn, input.model, "CANCELLED");
      record.activeTurn = null;
    }

    const now = new Date().toISOString();
    const userStep: TranscriptStep = {
      stepIndex: record.steps.length,
      role: "user",
      type: "USER_INPUT",
      status: "DONE",
      createdAt: now,
      model: input.model ?? null,
      content: input.content,
      thinking: null,
      toolCalls: [],
    };
    record.steps.push(userStep);
    const turnId = record.nextTurnId;
    record.nextTurnId += 1;
    record.activeTurn = {
      turnId,
      text: "",
      thinking: "",
      toolCalls: new Map(),
    };
    record.summary = {
      ...record.summary,
      runState: "RUN_STATE_RUNNING",
      updatedAt: now,
    };

    this.emit({
      type: "transcript.step",
      conversationId: input.conversationId,
      step: userStep,
    });
    this.emitState(record);

    // Build prompt blocks & run prompt turn asynchronously so POST /messages returns 202 immediately
    void this.executePromptTurn(
      input.conversationId,
      turnId,
      input.content,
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

    record.summary = {
      ...record.summary,
      runState: "RUN_STATE_CANCELLING",
      updatedAt: new Date().toISOString(),
    };
    this.emitState(record);

    this.client.notify("session/cancel", { sessionId: conversationId });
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
    const record = this.sessions.get(conversationId);
    if (!record) {
      throw new AcpNotFoundError(
        `ACP session '${conversationId}' was not found.`,
      );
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
    return record.summary;
  }

  public async deleteConversation(conversationId: string): Promise<void> {
    if (!this.sessions.has(conversationId)) {
      throw new AcpNotFoundError(
        `ACP session '${conversationId}' was not found.`,
      );
    }
    this.sessions.delete(conversationId);
    this.clearPendingForConversation(conversationId);
    this.emitDelta({ upserted: [], deletedIds: [conversationId] });
    try {
      await this.client.request("session/close", { sessionId: conversationId }, 5_000);
    } catch {
      // Ignore close errors if session was already disposed
    }
  }

  public close(): void {
    this.pendingPermissions.clear();
    this.pendingElicitations.clear();
    this.client.close();
  }

  private async executePromptTurn(
    conversationId: string,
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
          sessionId: conversationId,
          prompt: promptBlocks,
        },
        0,
      );
    } catch (err) {
      const record = this.sessions.get(conversationId);
      if (record && record.activeTurn && record.activeTurn.turnId === turnId) {
        const msg = err instanceof Error ? err.message : String(err);
        if (!record.activeTurn.text) {
          record.activeTurn.text = `Error: ${msg}`;
        }
      }
    } finally {
      const record = this.sessions.get(conversationId);
      if (record && record.activeTurn && record.activeTurn.turnId === turnId) {
        const turn = record.activeTurn;
        record.activeTurn = null;
        this.finalizeTurnIntoStep(record, turn, model, "DONE");

        record.summary = {
          ...record.summary,
          runState: "RUN_STATE_IDLE",
          updatedAt: new Date().toISOString(),
        };
        this.emitState(record);
      }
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
      stepIndex: record.steps.length,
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
    this.pendingPermissions.clear();
    this.pendingElicitations.clear();
    const now = new Date().toISOString();
    const updatedSummaries: ConversationSummary[] = [];
    for (const record of this.sessions.values()) {
      const wasActive =
        record.activeTurn !== null || record.summary.runState !== "RUN_STATE_IDLE";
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
      record.summary = {
        ...record.summary,
        runState: "RUN_STATE_IDLE",
        updatedAt: now,
      };
      this.emitState(record);
      updatedSummaries.push(record.summary);
    }
    if (updatedSummaries.length > 0) {
      this.emitDelta({ upserted: updatedSummaries, deletedIds: [] });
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

    const sessionId =
      asString(params.sessionId) ?? asString(params.session_id);
    if (!sessionId) {
      return;
    }
    const record = this.sessions.get(sessionId);
    if (!record) {
      return;
    }

    const update = asRecord(params.update) ?? params;
    const updateType =
      asString(update.sessionUpdate) ??
      asString(update.session_update) ??
      asString(update.type);

    if (!updateType) {
      return;
    }

    if (updateType === "agent_message_chunk") {
      const delta = extractTextBlock(update.content ?? update);
      if (delta && delta.length > 0) {
        if (!record.activeTurn) {
          record.activeTurn = {
            turnId: record.nextTurnId++,
            text: "",
            thinking: "",
            toolCalls: new Map(),
          };
        }
        record.activeTurn.text += delta;
        this.emit({
          type: "acp.delta",
          conversationId: sessionId,
          channel: "text",
          delta,
        });
      }
      return;
    }

    if (updateType === "agent_thought_chunk") {
      const delta = extractTextBlock(update.content ?? update);
      if (delta && delta.length > 0) {
        if (!record.activeTurn) {
          record.activeTurn = {
            turnId: record.nextTurnId++,
            text: "",
            thinking: "",
            toolCalls: new Map(),
          };
        }
        record.activeTurn.thinking += delta;
        this.emit({
          type: "acp.delta",
          conversationId: sessionId,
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
      const name =
        asString(update.title) ??
        asString(update.name) ??
        asString(update.kind) ??
        existing?.name ??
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

      if (!record.activeTurn) {
        record.activeTurn = {
          turnId: record.nextTurnId++,
          text: "",
          thinking: "",
          toolCalls: new Map(),
        };
      }
      record.activeTurn.toolCalls.set(toolCallId, {
        id: toolCallId,
        name,
        summary,
        argsJson: update.rawInput ? JSON.stringify(update.rawInput) : existing?.argsJson ?? null,
        outputPreview: diffPreview ?? existing?.outputPreview ?? null,
        status,
      });

      this.emit({
        type: "acp.tool_call",
        conversationId: sessionId,
        toolCallId,
        name,
        status,
        summary,
        diffPreview,
      });
      return;
    }

    if (updateType === "session_info_update") {
      const title = asString(update.title);
      if (title) {
        record.summary = {
          ...record.summary,
          title,
          updatedAt: new Date().toISOString(),
        };
        this.emitState(record);
      }
    }
  }

  private handleServerRequest(
    rpcId: string | number,
    method: string,
    params: Record<string, unknown>,
  ): void {
    const sessionId =
      asString(params.sessionId) ?? asString(params.session_id);
    if (!sessionId || !this.sessions.has(sessionId)) {
      this.client.respondError(rpcId, -32001, "Unknown ACP session.");
      return;
    }

    if (method === "session/request_permission") {
      const requestId = crypto.randomUUID();
      const toolCall = asRecord(params.toolCall) ?? {};
      const toolName =
        asString(toolCall.title) ??
        asString(toolCall.kind) ??
        asString(params.toolName) ??
        "Tool Permission";
      const summary =
        asString(toolCall.title) ??
        asString(params.summary) ??
        `Allow ${toolName}?`;
      const commandOrPath = extractCommandOrPath(params);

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

      this.pendingPermissions.set(requestId, {
        requestId,
        conversationId: sessionId,
        rpcId,
        toolName,
        summary,
        commandOrPath,
        optionIds: { allowOnce, allowAlways, rejectOnce },
      });

      this.emit({
        type: "acp.permission_request",
        conversationId: sessionId,
        requestId,
        toolName,
        summary,
        commandOrPath,
      });
      return;
    }

    if (method === "session/elicit" || method === "elicitation/create") {
      const requestId = crypto.randomUUID();
      const questions = parseElicitationQuestions(params);
      this.pendingElicitations.set(requestId, {
        requestId,
        conversationId: sessionId,
        rpcId,
        questions,
      });
      this.emit({
        type: "acp.elicitation_request",
        conversationId: sessionId,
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
    const ops: Promise<void>[] = [];
    if (resolved.configModel && resolved.configModel !== prevResolved.configModel) {
      ops.push(this.trySetConfigOption(sessionId, "model", resolved.configModel));
    }
    if (resolved.configEffort && resolved.configEffort !== prevResolved.configEffort) {
      ops.push(
        this.trySetConfigOption(sessionId, "thought_level", resolved.configEffort),
      );
    }
    if (ops.length > 0) {
      await Promise.all(ops);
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
