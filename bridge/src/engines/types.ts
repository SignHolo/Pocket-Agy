export type {
  AgentStepItem,
  AgentStepStatus,
  ArtifactFileContent,
  ArtifactItem,
  BackgroundTaskItem,
  BackgroundTaskKind,
  ConversationOverview,
  OverviewGitFileItem,
  OverviewGitSummary,
  SubagentDetailResponse,
  SubagentOverviewItem,
  SubagentSource,
  ToolActivityStats,
  ToolActivitySummaryItem,
} from "./liveAgy2/artifactReader.js";
export type {
  ContextUsage,
  StepAttachment,
  StepQuote,
  StepQuoteInput,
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

export type ActivityPhase = "idle" | "foreground_busy" | "background_only";

export type PermissionMode = "request_review" | "auto" | "turbo";

export interface QueuedMessageItem {
  readonly id: string;
  readonly conversationId: string;
  readonly content: string;
  readonly model: string | null;
  readonly effort: string | null;
  readonly attachmentCount: number;
  readonly deliveryMode: "queue" | "delayed";
  readonly createdAt: string;
  readonly sendAt: string | null;
}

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
  readonly activityPhase?: ActivityPhase | undefined;
  readonly activeBackgroundTaskCount?: number | undefined;
  readonly activeSubagentCount?: number | undefined;
  readonly awaitingDesktopInput?: boolean | undefined;
  readonly permissionMode?: PermissionMode | null | undefined;
  readonly contextUsage?: import("./liveAgy2/transcriptReader.js").ContextUsage | null | undefined;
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
