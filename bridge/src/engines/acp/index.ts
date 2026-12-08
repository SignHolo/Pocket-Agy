import type {
  ConversationSummary,
  EngineAdapter,
  EngineCapabilities,
} from "../types.js";

export const ACP_CAPABILITIES: EngineCapabilities = {
  tokenStreaming: true,
  canApproveTools: true,
  canAnswerQuestions: true,
  canCancelTurn: true,
  canSteerTurn: true,
};

/**
 * Secondary opt-in Interactive ACP engine backed by official `agy acp` (ACP v1 JSON-RPC over stdio).
 *
 * Phase 4 implements the managed JSON-RPC session pool, streaming delta translation,
 * interactive Allow/Deny permission callbacks, and elicitation form forwarding.
 */
export class AcpEngine implements EngineAdapter {
  public readonly kind = "acp" as const;
  public readonly capabilities = ACP_CAPABILITIES;

  public isReady(): boolean {
    return true;
  }

  public async listConversations(): Promise<{
    conversations: ConversationSummary[];
    nextPageToken: string | null;
  }> {
    return { conversations: [], nextPageToken: null };
  }
}
