import type { BridgeConfig } from "../../config.js";
import type {
  ConversationSummary,
  EngineAdapter,
  EngineCapabilities,
} from "../types.js";

export const LIVE_AGY2_CAPABILITIES: EngineCapabilities = {
  tokenStreaming: false,
  canApproveTools: false,
  canAnswerQuestions: false,
  canCancelTurn: false,
  canSteerTurn: false,
};

/**
 * First-class Live Antigravity 2.0 Desktop App adapter.
 *
 * Uses strictly official, documented Antigravity 2.0 Sidecar surfaces:
 * - product.v1.ConversationService (ANTIGRAVITY_LS_ADDRESS + ANTIGRAVITY_CSRF_TOKEN)
 * - agentapi send-message --as-user / new-conversation
 * - ~/.gemini/antigravity/brain/<id>/.system_generated/logs/transcript.jsonl (read-only tail)
 * - ~/.gemini/antigravity/brain/<id>/ artifacts (read-only)
 */
export class LiveAgy2Engine implements EngineAdapter {
  public readonly kind = "live_agy2" as const;
  public readonly capabilities = LIVE_AGY2_CAPABILITIES;

  public constructor(private readonly config: BridgeConfig) {}

  public isReady(): boolean {
    return (
      this.config.hostMode === "sidecar" &&
      Boolean(this.config.antigravityLsAddress) &&
      Boolean(this.config.antigravityCsrfToken)
    );
  }

  public async listConversations(): Promise<{
    conversations: ConversationSummary[];
    nextPageToken: string | null;
  }> {
    // Phase 1 implements the full ConversationService Connect HTTP+JSON client here.
    return { conversations: [], nextPageToken: null };
  }
}
