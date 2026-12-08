export type {
  ArtifactFileContent,
  ArtifactItem,
  ConversationOverview,
  SubagentOverviewItem,
} from "./liveAgy2/artifactReader.js";
export type {
  ToolCallItem,
  ToolCallStatus,
  TranscriptRole,
  TranscriptStep,
} from "./liveAgy2/transcriptReader.js";

export type EngineKind = "live_agy2" | "acp";

export type RunState =
  | "RUN_STATE_IDLE"
  | "RUN_STATE_RUNNING"
  | "RUN_STATE_CANCELLING";

export interface EngineCapabilities {
  readonly tokenStreaming: boolean;
  readonly canApproveTools: boolean;
  readonly canAnswerQuestions: boolean;
  readonly canCancelTurn: boolean;
  readonly canSteerTurn: boolean;
}

export interface ConversationSummary {
  readonly id: string;
  readonly engine: EngineKind;
  readonly projectId: string | null;
  readonly title: string;
  readonly summary: string | null;
  readonly runState: RunState;
  readonly pinned: boolean;
  readonly starred: boolean;
  readonly archived: boolean;
  readonly createdAt: string | null;
  readonly updatedAt: string;
  readonly capabilities: EngineCapabilities;
}

export interface EngineAdapter {
  readonly kind: EngineKind;
  readonly capabilities: EngineCapabilities;
  isReady(): boolean;
  listConversations(options?: {
    projectId?: string;
    includeArchived?: boolean;
    pageSize?: number;
    pageToken?: string;
  }): Promise<{ conversations: ConversationSummary[]; nextPageToken: string | null }>;
}
