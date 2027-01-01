import type {
  ConversationSummary,
  EngineCapabilities,
  RunState,
} from "../types.js";

export const LIVE_AGY2_CAPABILITIES: EngineCapabilities = {
  tokenStreaming: false,
  canApproveTools: false,
  canAnswerQuestions: false,
  canCancelTurn: false,
  canSteerTurn: false,
};

const VALID_RUN_STATES: ReadonlySet<RunState> = new Set([
  "RUN_STATE_IDLE",
  "RUN_STATE_RUNNING",
  "RUN_STATE_CANCELLING",
]);

export type ConversationServiceMethod =
  | "ListConversations"
  | "GetConversation"
  | "CreateConversation"
  | "UpdateConversation"
  | "DeleteConversation";

export interface ConversationServiceClientOptions {
  readonly lsAddress: string;
  readonly csrfToken: string;
  readonly fetchImpl?: typeof fetch;
  readonly timeoutMs?: number;
  readonly listTimeoutMs?: number;
}

export interface ListConversationsInput {
  readonly projectId?: string | undefined;
  readonly includeArchived?: boolean | undefined;
  readonly pageSize?: number | undefined;
  readonly pageToken?: string | undefined;
  readonly parentConversationId?: string | undefined;
  readonly tags?: readonly string[] | undefined;
}

export interface CreateConversationInput {
  readonly projectId?: string | undefined;
  readonly environmentId?: string | undefined;
  readonly title?: string | undefined;
  readonly model?: string | undefined;
  readonly prompt?: string | undefined;
  readonly tags?: readonly string[] | undefined;
}

export interface UpdateConversationInput {
  readonly title?: string | undefined;
  readonly pinned?: boolean | undefined;
  readonly starred?: boolean | undefined;
  readonly archived?: boolean | undefined;
  readonly tags?: readonly string[] | undefined;
  readonly conversationGroupId?: string | undefined;
}

export interface RawConversationMetadata {
  readonly createTime?: string;
  readonly projectId?: string;
  readonly environmentId?: string;
  readonly parentConversationId?: string;
  readonly rootConversationId?: string;
  readonly tags?: readonly string[];
}

export interface RawConversationAnnotations {
  readonly title?: string;
  readonly tags?: readonly string[];
  readonly archived?: boolean;
  readonly pinned?: boolean;
  readonly starred?: boolean;
  readonly conversationGroupId?: string;
}

export interface RawConversationState {
  readonly summary?: string;
  readonly runState?: string;
  readonly updateTime?: string;
}

export interface RawConversation {
  readonly id: string;
  readonly metadata?: RawConversationMetadata;
  readonly annotations?: RawConversationAnnotations;
  readonly state?: RawConversationState;
}

interface RawListConversationsResponse {
  readonly conversations?: readonly RawConversation[];
  readonly nextPageToken?: string;
}

interface RawWrappedConversationResponse {
  readonly conversation?: RawConversation;
}

/**
 * Redacts the CSRF token from any error message or upstream body text.
 */
export function redactSecret(text: string, secret: string): string {
  if (!secret) {
    return text;
  }
  return text.split(secret).join("[REDACTED]");
}

export class ConversationServiceError extends Error {
  public readonly method: ConversationServiceMethod;
  public readonly statusCode: number | undefined;
  public readonly code: string | undefined;

  public constructor(
    method: ConversationServiceMethod,
    message: string,
    options?: {
      readonly statusCode?: number | undefined;
      readonly code?: string | undefined;
      readonly cause?: unknown;
    },
  ) {
    super(message, options?.cause !== undefined ? { cause: options.cause } : undefined);
    this.name = "ConversationServiceError";
    this.method = method;
    this.statusCode = options?.statusCode;
    this.code = options?.code;
  }
}

function normalizeRunState(value: string | undefined): RunState {
  if (value && VALID_RUN_STATES.has(value as RunState)) {
    return value as RunState;
  }
  return "RUN_STATE_IDLE";
}

function nonEmptyStringOrNull(value: string | undefined): string | null {
  if (typeof value !== "string") {
    return null;
  }
  const trimmed = value.trim();
  return trimmed.length > 0 ? trimmed : null;
}

export function mapConversationToSummary(raw: RawConversation): ConversationSummary {
  const titleFromAnnotation = nonEmptyStringOrNull(raw.annotations?.title);
  const summaryText = nonEmptyStringOrNull(raw.state?.summary);
  const title = titleFromAnnotation ?? summaryText ?? "(untitled)";
  const createdAt = nonEmptyStringOrNull(raw.metadata?.createTime);
  const updatedAt =
    nonEmptyStringOrNull(raw.state?.updateTime) ??
    createdAt ??
    new Date(0).toISOString();

  return {
    id: raw.id,
    engine: "live_agy2",
    projectId: nonEmptyStringOrNull(raw.metadata?.projectId),
    title,
    summary: summaryText,
    runState: normalizeRunState(raw.state?.runState),
    pinned: Boolean(raw.annotations?.pinned),
    starred: Boolean(raw.annotations?.starred),
    archived: Boolean(raw.annotations?.archived),
    createdAt,
    updatedAt,
    capabilities: LIVE_AGY2_CAPABILITIES,
  };
}

function unwrapConversation(
  payload: RawConversation | RawWrappedConversationResponse,
  method: ConversationServiceMethod,
): RawConversation {
  const wrapped = (payload as RawWrappedConversationResponse).conversation;
  if (wrapped && typeof wrapped.id === "string") {
    return wrapped;
  }
  if (typeof (payload as RawConversation).id === "string") {
    return payload as RawConversation;
  }
  throw new ConversationServiceError(
    method,
    `ConversationService.${method} returned an unexpected response without conversation id.`,
  );
}

function buildBaseUrl(lsAddress: string): string {
  const trimmed = lsAddress.trim().replace(/\/+$/, "");
  if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
    return trimmed;
  }
  return `http://${trimmed}`;
}

/**
 * Official Connect HTTP+JSON client for Antigravity 2.0 `product.v1.ConversationService`.
 */
export class ConversationServiceClient {
  private readonly baseUrl: string;
  private readonly csrfToken: string;
  private readonly fetchImpl: typeof fetch;
  private readonly timeoutMs: number;
  private readonly listTimeoutMs: number;

  public constructor(options: ConversationServiceClientOptions) {
    if (!options.lsAddress.trim()) {
      throw new Error("ConversationServiceClient requires a non-empty lsAddress.");
    }
    if (!options.csrfToken.trim()) {
      throw new Error("ConversationServiceClient requires a non-empty csrfToken.");
    }
    this.baseUrl = buildBaseUrl(options.lsAddress);
    this.csrfToken = options.csrfToken;
    this.fetchImpl = options.fetchImpl ?? fetch;
    this.timeoutMs = options.timeoutMs ?? 30_000;
    this.listTimeoutMs = options.listTimeoutMs ?? options.timeoutMs ?? 120_000;
  }

  public async listConversations(
    input: ListConversationsInput = {},
  ): Promise<{ conversations: ConversationSummary[]; nextPageToken: string | null }> {
    const body: Record<string, unknown> = {};
    if (input.projectId !== undefined) {
      body.projectId = input.projectId;
    }
    if (input.includeArchived !== undefined) {
      body.includeArchived = input.includeArchived;
    }
    if (input.pageSize !== undefined) {
      body.pageSize = input.pageSize;
    }
    if (input.pageToken !== undefined) {
      body.pageToken = input.pageToken;
    }
    if (input.parentConversationId !== undefined) {
      body.parentConversationId = input.parentConversationId;
    }
    if (input.tags !== undefined) {
      body.tags = input.tags;
    }

    const res = await this.call<RawListConversationsResponse>(
      "ListConversations",
      body,
    );
    const rawItems = res.conversations ?? [];
    // When listing top-level conversations, omit agent-started child/subagent sessions
    // so subagents stay organized under their parent session's Inspector rather than cluttering the sidebar.
    const filteredRaw =
      input.parentConversationId === undefined
        ? rawItems.filter((raw) => !nonEmptyStringOrNull(raw.metadata?.parentConversationId))
        : rawItems;
    const conversations = filteredRaw.map(mapConversationToSummary);
    const nextPageToken = nonEmptyStringOrNull(res.nextPageToken);
    return { conversations, nextPageToken };
  }

  /**
   * Lists direct child/subagent conversations spawned by a parent conversation.
   */
  public async listChildConversations(
    parentConversationId: string,
  ): Promise<ConversationSummary[]> {
    if (!parentConversationId.trim()) {
      return [];
    }
    const { conversations } = await this.listConversations({
      parentConversationId,
      includeArchived: true,
      pageSize: 50,
    });
    return conversations;
  }

  public async getConversation(conversationId: string): Promise<ConversationSummary> {
    const raw = await this.getRawConversation(conversationId);
    return mapConversationToSummary(raw);
  }

  /**
   * Fetches a conversation only if it is a top-level interactive session
   * (omitting agent-started child/subagent sessions that carry `parentConversationId`).
   */
  public async getTopLevelConversation(
    conversationId: string,
  ): Promise<ConversationSummary | null> {
    const raw = await this.getRawConversation(conversationId);
    if (nonEmptyStringOrNull(raw.metadata?.parentConversationId)) {
      return null;
    }
    return mapConversationToSummary(raw);
  }

  private async getRawConversation(conversationId: string): Promise<RawConversation> {
    if (!conversationId.trim()) {
      throw new ConversationServiceError(
        "GetConversation",
        "conversationId must be a non-empty string.",
      );
    }
    const res = await this.call<RawConversation | RawWrappedConversationResponse>(
      "GetConversation",
      { conversationId },
    );
    return unwrapConversation(res, "GetConversation");
  }

  public async createConversation(
    input: CreateConversationInput = {},
  ): Promise<ConversationSummary> {
    const body: Record<string, unknown> = {};
    if (input.projectId !== undefined) {
      body.projectId = input.projectId;
    }
    if (input.environmentId !== undefined) {
      body.environmentId = input.environmentId;
    }
    if (input.title !== undefined) {
      body.title = input.title;
    }
    if (input.model !== undefined) {
      body.model = input.model;
    }
    if (input.tags !== undefined) {
      body.tags = input.tags;
    }
    if (input.prompt !== undefined && input.prompt.length > 0) {
      body.prompt = [{ text: input.prompt }];
    }

    const res = await this.call<RawConversation | RawWrappedConversationResponse>(
      "CreateConversation",
      body,
    );
    return mapConversationToSummary(unwrapConversation(res, "CreateConversation"));
  }

  public async updateConversation(
    conversationId: string,
    patch: UpdateConversationInput,
  ): Promise<ConversationSummary> {
    if (!conversationId.trim()) {
      throw new ConversationServiceError(
        "UpdateConversation",
        "conversationId must be a non-empty string.",
      );
    }

    const annotations: Record<string, unknown> = {};
    if (patch.title !== undefined) {
      annotations.title = patch.title;
    }
    if (patch.pinned !== undefined) {
      annotations.pinned = patch.pinned;
    }
    if (patch.starred !== undefined) {
      annotations.starred = patch.starred;
    }
    if (patch.archived !== undefined) {
      annotations.archived = patch.archived;
    }
    if (patch.tags !== undefined) {
      annotations.tags = patch.tags;
    }
    if (patch.conversationGroupId !== undefined) {
      annotations.conversationGroupId = patch.conversationGroupId;
    }

    const res = await this.call<RawConversation | RawWrappedConversationResponse>(
      "UpdateConversation",
      {
        conversationId,
        annotations,
      },
    );
    return mapConversationToSummary(unwrapConversation(res, "UpdateConversation"));
  }

  public async deleteConversation(conversationId: string): Promise<void> {
    if (!conversationId.trim()) {
      throw new ConversationServiceError(
        "DeleteConversation",
        "conversationId must be a non-empty string.",
      );
    }
    await this.call<Record<string, unknown>>("DeleteConversation", {
      conversationId,
    });
  }

  private async call<TResponse>(
    method: ConversationServiceMethod,
    payload: Record<string, unknown>,
  ): Promise<TResponse> {
    const url = `${this.baseUrl}/product.v1.ConversationService/${method}`;
    const effectiveTimeoutMs =
      method === "ListConversations" ? this.listTimeoutMs : this.timeoutMs;
    const controller = new AbortController();
    let timedOut = false;
    const timer = setTimeout(() => {
      timedOut = true;
      controller.abort();
    }, effectiveTimeoutMs);

    try {
      const response = await this.fetchImpl(url, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "Connect-Protocol-Version": "1",
          "x-antigravity-csrf-token": this.csrfToken,
        },
        body: JSON.stringify(payload),
        signal: controller.signal,
      });

      const rawText = await response.text();
      if (!response.ok) {
        let errorCode: string | undefined;
        let errorMessage = rawText.trim() || response.statusText || `HTTP ${response.status}`;

        if (rawText.trim().startsWith("{")) {
          try {
            const parsed = JSON.parse(rawText) as { code?: unknown; message?: unknown };
            if (typeof parsed.code === "string") {
              errorCode = redactSecret(parsed.code, this.csrfToken);
            }
            if (typeof parsed.message === "string" && parsed.message.trim().length > 0) {
              errorMessage = parsed.message;
            }
          } catch {
            // Keep rawText fallback when upstream error body is malformed JSON.
          }
        }

        const safeMessage = redactSecret(errorMessage, this.csrfToken);
        throw new ConversationServiceError(
          method,
          `ConversationService.${method} failed (${response.status}): ${safeMessage}`,
          {
            statusCode: response.status,
            code: errorCode,
          },
        );
      }

      if (!rawText.trim()) {
        return {} as TResponse;
      }

      try {
        return JSON.parse(rawText) as TResponse;
      } catch (err) {
        const reason = err instanceof Error ? redactSecret(err.message, this.csrfToken) : "Invalid JSON";
        throw new ConversationServiceError(
          method,
          `ConversationService.${method} returned invalid JSON: ${reason}`,
          { statusCode: response.status },
        );
      }
    } catch (err) {
      if (err instanceof ConversationServiceError) {
        throw err;
      }
      if (timedOut) {
        throw new ConversationServiceError(
          method,
          `ConversationService.${method} timed out after ${effectiveTimeoutMs}ms.`,
          {
            statusCode: 504,
            code: "deadline_exceeded",
            cause: err,
          },
        );
      }
      const rawMessage = err instanceof Error ? err.message : String(err);
      const safeMessage = redactSecret(rawMessage, this.csrfToken);
      throw new ConversationServiceError(
        method,
        `ConversationService.${method} request error: ${safeMessage}`,
      );
    } finally {
      clearTimeout(timer);
    }
  }
}
