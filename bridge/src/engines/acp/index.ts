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

interface PendingPermission {
  readonly conversationId: string;
  readonly rpcId: string | number;
  readonly optionIds: {
    readonly allowOnce?: string | undefined;
    readonly allowAlways?: string | undefined;
    readonly rejectOnce?: string | undefined;
  };
}

interface PendingElicitation {
  readonly conversationId: string;
  readonly rpcId: string | number;
}

interface ActiveTurnAccumulator {
  text: string;
  thinking: string;
  readonly toolCalls: Map<string, ToolCallItem>;
}

interface AcpSessionRecord {
  summary: ConversationSummary;
  readonly steps: TranscriptStep[];
  activeTurn: ActiveTurnAccumulator | null;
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
  }

  public isReady(): boolean {
    return true;
  }

  public onEvent(listener: (event: AcpBridgeEvent) => void): () => void {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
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
    );
    const sessionId =
      asString(result?.sessionId) ??
      asString(result?.session_id) ??
      crypto.randomUUID();

    if (input.model) {
      await this.trySetConfigOption(sessionId, "model", input.model);
    }
    if (input.effort) {
      await this.trySetConfigOption(sessionId, "thought_level", input.effort);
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
    });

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

    if (input.model) {
      await this.trySetConfigOption(input.conversationId, "model", input.model);
    }
    if (input.effort) {
      await this.trySetConfigOption(
        input.conversationId,
        "thought_level",
        input.effort,
      );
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
    record.activeTurn = {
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

    const promptBlocks = await this.buildPromptBlocks(
      input.content,
      input.attachments,
    );

    // Run prompt turn asynchronously so POST /messages returns 202 immediately while deltas stream
    void this.executePromptTurn(input.conversationId, promptBlocks, input.model);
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
    return record.summary;
  }

  public async deleteConversation(conversationId: string): Promise<void> {
    if (!this.sessions.has(conversationId)) {
      throw new AcpNotFoundError(
        `ACP session '${conversationId}' was not found.`,
      );
    }
    this.sessions.delete(conversationId);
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
    promptBlocks: readonly Record<string, unknown>[],
    model: string | undefined,
  ): Promise<void> {
    try {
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
      if (record && record.activeTurn) {
        const msg = err instanceof Error ? err.message : String(err);
        if (!record.activeTurn.text) {
          record.activeTurn.text = `Error: ${msg}`;
        }
      }
    } finally {
      const record = this.sessions.get(conversationId);
      if (record) {
        const turn = record.activeTurn;
        record.activeTurn = null;
        const now = new Date().toISOString();

        if (
          turn &&
          (turn.text.length > 0 ||
            turn.thinking.length > 0 ||
            turn.toolCalls.size > 0)
        ) {
          const assistantStep: TranscriptStep = {
            stepIndex: record.steps.length,
            role: "assistant",
            type: "PLANNER_RESPONSE",
            status: "DONE",
            createdAt: now,
            model: model ?? null,
            content: turn.text.length > 0 ? turn.text : null,
            thinking: turn.thinking.length > 0 ? turn.thinking : null,
            toolCalls: Array.from(turn.toolCalls.values()),
          };
          record.steps.push(assistantStep);
          this.emit({
            type: "transcript.step",
            conversationId,
            step: assistantStep,
          });
        }

        record.summary = {
          ...record.summary,
          runState: "RUN_STATE_IDLE",
          updatedAt: now,
        };
        this.emitState(record);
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
          record.activeTurn = { text: "", thinking: "", toolCalls: new Map() };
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
          record.activeTurn = { text: "", thinking: "", toolCalls: new Map() };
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
        record.activeTurn = { text: "", thinking: "", toolCalls: new Map() };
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
        conversationId: sessionId,
        rpcId,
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
        conversationId: sessionId,
        rpcId,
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
          const data = await fs.readFile(item.localPath);
          blocks.push({
            type: "image",
            data: data.toString("base64"),
            mimeType: item.mimeType,
          });
          continue;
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
