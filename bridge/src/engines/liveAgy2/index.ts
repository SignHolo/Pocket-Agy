import type { BridgeConfig } from "../../config.js";
import type { ConversationSummary, EngineAdapter } from "../types.js";
import {
  AgentApiError,
  AgentApiRunner,
  type AgentApiRunnerOptions,
  type ExecFileImpl,
  type SendMessageAsUserInput,
  type SendMessageResult,
} from "./agentApiRunner.js";
import {
  ConversationServiceClient,
  ConversationServiceError,
  LIVE_AGY2_CAPABILITIES,
  type CreateConversationInput,
  type ListConversationsInput,
  type UpdateConversationInput,
} from "./conversationClient.js";

export {
  AgentApiError,
  AgentApiRunner,
  ConversationServiceClient,
  ConversationServiceError,
  LIVE_AGY2_CAPABILITIES,
  type AgentApiRunnerOptions,
  type CreateConversationInput,
  type ExecFileImpl,
  type ListConversationsInput,
  type SendMessageAsUserInput,
  type SendMessageResult,
  type UpdateConversationInput,
};

export class LiveAgy2NotReadyError extends Error {
  public readonly code = "LIVE_AGY2_NOT_READY" as const;

  public constructor(
    message = "Live Antigravity 2.0 engine is not ready. Run the bridge as an Antigravity 2.0 sidecar with ANTIGRAVITY_LS_ADDRESS and ANTIGRAVITY_CSRF_TOKEN.",
  ) {
    super(message);
    this.name = "LiveAgy2NotReadyError";
  }
}

export interface LiveAgy2EngineDeps {
  readonly client?: ConversationServiceClient | undefined;
  readonly agentApi?: AgentApiRunner | undefined;
  readonly fetchImpl?: typeof fetch | undefined;
  readonly execFileImpl?: ExecFileImpl | undefined;
  readonly agentApiOptions?: Omit<AgentApiRunnerOptions, "lsAddress" | "csrfToken" | "execFileImpl"> | undefined;
}

/**
 * First-class Live Antigravity 2.0 Desktop App adapter.
 *
 * Uses strictly official, documented Antigravity 2.0 Sidecar surfaces:
 * - product.v1.ConversationService (ANTIGRAVITY_LS_ADDRESS + ANTIGRAVITY_CSRF_TOKEN)
 * - agentapi send-message --as-user / get-conversation-metadata
 * - ~/.gemini/antigravity/brain/<id>/.system_generated/logs/transcript.jsonl (read-only tail)
 * - ~/.gemini/antigravity/brain/<id>/ artifacts (read-only)
 */
export class LiveAgy2Engine implements EngineAdapter {
  public readonly kind = "live_agy2" as const;
  public readonly capabilities = LIVE_AGY2_CAPABILITIES;

  private readonly client: ConversationServiceClient | null;
  private readonly agentApi: AgentApiRunner | null;

  public constructor(
    private readonly config: BridgeConfig,
    deps: LiveAgy2EngineDeps = {},
  ) {
    if (this.isReady()) {
      const lsAddress = config.antigravityLsAddress!;
      const csrfToken = config.antigravityCsrfToken!;

      this.client =
        deps.client ??
        new ConversationServiceClient({
          lsAddress,
          csrfToken,
          ...(deps.fetchImpl !== undefined ? { fetchImpl: deps.fetchImpl } : {}),
        });

      this.agentApi =
        deps.agentApi ??
        new AgentApiRunner({
          ...deps.agentApiOptions,
          lsAddress,
          csrfToken,
          execFileImpl: deps.execFileImpl,
        });
    } else {
      this.client = null;
      this.agentApi = null;
    }
  }

  public isReady(): boolean {
    return (
      this.config.hostMode === "sidecar" &&
      Boolean(this.config.antigravityLsAddress) &&
      Boolean(this.config.antigravityCsrfToken)
    );
  }

  public async listConversations(
    options?: ListConversationsInput,
  ): Promise<{ conversations: ConversationSummary[]; nextPageToken: string | null }> {
    const { client } = this.ensureReady();
    return client.listConversations(options);
  }

  public async getConversation(conversationId: string): Promise<ConversationSummary> {
    const { client } = this.ensureReady();
    return client.getConversation(conversationId);
  }

  public async createConversation(
    input?: CreateConversationInput,
  ): Promise<ConversationSummary> {
    const { client } = this.ensureReady();
    return client.createConversation(input);
  }

  public async updateConversation(
    conversationId: string,
    patch: UpdateConversationInput,
  ): Promise<ConversationSummary> {
    const { client } = this.ensureReady();
    return client.updateConversation(conversationId, patch);
  }

  public async deleteConversation(conversationId: string): Promise<void> {
    const { client } = this.ensureReady();
    return client.deleteConversation(conversationId);
  }

  public async sendMessage(
    input: SendMessageAsUserInput,
  ): Promise<SendMessageResult> {
    const { agentApi } = this.ensureReady();
    return agentApi.sendMessageAsUser(input);
  }

  public async getConversationMetadata(
    conversationId: string,
  ): Promise<Record<string, unknown>> {
    const { agentApi } = this.ensureReady();
    return agentApi.getConversationMetadata(conversationId);
  }

  private ensureReady(): {
    client: ConversationServiceClient;
    agentApi: AgentApiRunner;
  } {
    if (!this.isReady() || !this.client || !this.agentApi) {
      throw new LiveAgy2NotReadyError();
    }
    return { client: this.client, agentApi: this.agentApi };
  }
}
