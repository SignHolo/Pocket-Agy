import fsSync from "node:fs";
import { z } from "zod";
import type { HostMode } from "../config.js";
import type {
  AcpBridgeEvent,
  AcpElicitationQuestion,
  AcpEngine,
} from "../engines/acp/index.js";
import { extractBackgroundTasksFromSteps } from "../engines/liveAgy2/artifactReader.js";
import type { LiveAgy2Engine } from "../engines/liveAgy2/index.js";
import {
  assertSafeConversationId,
  detectAwaitingDesktopInput,
  extractLatestContextUsage,
  TranscriptStore,
  TranscriptWatcher,
  type ContextUsage,
  type ToolCallItem,
  type TranscriptStep,
} from "../engines/liveAgy2/transcriptReader.js";
import type {
  ActivityPhase,
  ConversationSummary,
  PermissionMode,
  QueuedMessageItem,
  RunState,
} from "../engines/types.js";
import type { AgyCliService, QuotaSnapshot } from "../services/agyCliService.js";
import type {
  AkagiPulseOp,
  AkagiPulseService,
  AkagiTimerInterruptedEvent,
} from "../services/akagiPulseService.js";
import type {
  AkagiRoomsService,
  AkagiRoomsSnapshot,
} from "../services/akagiRoomsService.js";
import type { MessageQueueService } from "../services/messageQueueService.js";
import type { ProjectPrefsStore } from "../services/projectPrefsStore.js";
import {
  applyProjectPreferences,
  loadProjects,
  type ProjectItem,
} from "../services/projectRegistry.js";

const WS_OPEN_STATE = 1;
const DEFAULT_ACTIVE_POLL_INTERVAL_MS = 600;
const DEFAULT_IDLE_POLL_INTERVAL_MS = 6_000;
const DEFAULT_ACTIVE_WATCH_POLL_MS = 350;
const DEFAULT_IDLE_WATCH_POLL_MS = 2_000;
const ACTIVE_BOOST_WINDOW_MS = 12_000;
const MAX_RING_BUFFER_SIZE = 512;
const ACP_DELTA_COALESCE_MS = 18;
const HEARTBEAT_INTERVAL_MS = 45_000;
const QUOTA_BROADCAST_INTERVAL_MS = 300_000;
const DEFAULT_CHANNEL_IDLE_GRACE_MS = 180_000;
const MAX_BUFFERED_AMOUNT_BYTES = 4 * 1024 * 1024;

export interface StreamSocket {
  readonly readyState?: number;
  readonly bufferedAmount?: number;
  send(data: string): void;
  close(code?: number, reason?: string): void;
  ping?(): void;
  terminate?(): void;
  on(event: "message", listener: (data: unknown) => void): unknown;
  on(event: "close", listener: () => void): unknown;
  on(event: "error", listener: (err: unknown) => void): unknown;
  on(event: "pong", listener: () => void): unknown;
}

export interface StreamHubOptions {
  readonly protocolVersion: string;
  readonly hostMode: HostMode;
  readonly brainDir: string;
  readonly projectsDir?: string | undefined;
  readonly projectPrefs?: ProjectPrefsStore | undefined;
  readonly liveEngine?: LiveAgy2Engine | undefined;
  readonly acpEngine?: AcpEngine | undefined;
  readonly agyCli?: AgyCliService | undefined;
  readonly messageQueue?: MessageQueueService | undefined;
  readonly akagiPulse?: AkagiPulseService | undefined;
  readonly akagiRooms?: AkagiRoomsService | undefined;
  readonly transcriptStore?: TranscriptStore | undefined;
  readonly pollIntervalMs?: number | undefined;
  readonly acpCoalesceMs?: number | undefined;
  readonly channelIdleGraceMs?: number | undefined;
}

const clientSubscribeSchema = z
  .object({
    type: z.literal("subscribe"),
    conversationId: z.string().min(1),
    lastSeq: z.number().int().min(0).optional(),
    lastStepIndex: z.number().int().min(-1).optional(),
  })
  .strict();

const clientUnsubscribeSchema = z
  .object({
    type: z.literal("unsubscribe"),
    conversationId: z.string().min(1),
  })
  .strict();

const clientSubscribeGlobalSchema = z
  .object({
    type: z.literal("subscribe_global"),
  })
  .strict();

const clientUnsubscribeGlobalSchema = z
  .object({
    type: z.literal("unsubscribe_global"),
  })
  .strict();

const clientPingSchema = z
  .object({
    type: z.literal("ping"),
    ts: z.number().int(),
  })
  .strict();

const clientFrameSchema = z.discriminatedUnion("type", [
  clientSubscribeSchema,
  clientUnsubscribeSchema,
  clientSubscribeGlobalSchema,
  clientUnsubscribeGlobalSchema,
  clientPingSchema,
]);

type SequencedConversationFrame =
  | {
      type: "transcript.step";
      seq: number;
      conversationId: string;
      step: TranscriptStep;
    }
  | {
      type: "transcript.reset";
      seq: number;
      conversationId: string;
      steps: readonly TranscriptStep[];
      latestStepIndex: number;
    }
  | {
      type: "conversation.state";
      seq: number;
      conversationId: string;
      runState: RunState;
      activityPhase?: ActivityPhase | undefined;
      activeBackgroundTaskCount?: number | undefined;
      permissionMode?: PermissionMode | null | undefined;
      contextUsage?: ContextUsage | null | undefined;
      title: string | null;
      awaitingDesktopInput: boolean;
      updatedAt: string;
    }
  | {
      type: "conversation.queue_updated";
      seq: number;
      conversationId: string;
      items: readonly QueuedMessageItem[];
    }
  | {
      type: "acp.delta";
      seq: number;
      conversationId: string;
      channel: "text" | "thinking";
      delta: string;
    }
  | {
      type: "acp.turn_snapshot";
      seq: number;
      conversationId: string;
      text: string;
      thinking: string;
      toolCalls: readonly ToolCallItem[];
    }
  | {
      type: "acp.tool_call";
      seq: number;
      conversationId: string;
      toolCallId: string;
      name: string;
      status: "running" | "done" | "error";
      summary: string | null;
      diffPreview: string | null;
    }
  | {
      type: "acp.permission_request";
      seq: number;
      conversationId: string;
      requestId: string;
      toolName: string;
      summary: string;
      commandOrPath: string | null;
    }
  | {
      type: "acp.elicitation_request";
      seq: number;
      conversationId: string;
      requestId: string;
      questions: readonly AcpElicitationQuestion[];
    };

type ServerFrame =
  | SequencedConversationFrame
  | {
      type: "hello";
      protocolVersion: string;
      hostMode: HostMode;
      serverTime: string;
    }
  | {
      type: "pong";
      ts: number;
      serverTs: number;
    }
  | {
      type: "subscribe.ack";
      conversationId: string;
      latestSeq: number;
      latestStepIndex: number;
      replayedCount: number;
      resyncRequired: boolean;
    }
  | {
      type: "conversations.delta";
      upserted: readonly ConversationSummary[];
      deletedIds: readonly string[];
      revision: number;
    }
  | {
      type: "projects.updated";
      projects: readonly ProjectItem[];
    }
  | {
      type: "quota.updated";
      quota: QuotaSnapshot;
    }
  | {
      type: "akagi.pulse_ops";
      ops: readonly AkagiPulseOp[];
    }
  | {
      type: "akagi.timers_refresh_requested";
      requestId: string;
    }
  | {
      type: "akagi.rooms_updated";
      snapshot: AkagiRoomsSnapshot;
    }
  | {
      type: "akagi.timer_interrupted";
      timerId: string;
      deliveryKey: string;
      reason: string;
      resetAt: string | null;
      message: string | null;
    }
  | {
      type: "error";
      code: string;
      message: string;
      conversationId?: string | null;
    };

interface DeltaCoalesceBucket {
  text: string;
  thinking: string;
  timer: NodeJS.Timeout | null;
}

interface ConversationChannel {
  readonly conversationId: string;
  readonly subscribers: Set<ConnectionState>;
  seq: number;
  readonly ringBuffer: SequencedConversationFrame[];
  watcher: TranscriptWatcher | null;
  stateTimer: NodeJS.Timeout | null;
  stepStateFollowUpTimer: NodeJS.Timeout | null;
  idleGraceTimer: NodeJS.Timeout | null;
  statePollInFlight: boolean;
  lastStateKey: string | null;
  lastRunState: RunState;
  lastActivityPhase: ActivityPhase;
  lastActiveBackgroundTaskCount: number;
  lastPermissionMode: PermissionMode | null;
  lastContextUsage: ContextUsage | null;
  lastTitle: string | null;
  lastUpdatedAt: string;
  lastAwaitingDesktopInput: boolean;
  latestStep: TranscriptStep | null;
  activeBoostUntilMs: number;
  liveInitPromise: Promise<void> | null;
  stopped: boolean;
}

interface ConnectionState {
  readonly socket: StreamSocket;
  readonly deviceId: string | null;
  readonly subscribedConversations: Set<string>;
  globalSubscribed: boolean;
  processingChain: Promise<void>;
  alive: boolean;
  closed: boolean;
}

function rawDataToString(raw: unknown): string {
  if (typeof raw === "string") {
    return raw;
  }
  if (Buffer.isBuffer(raw)) {
    return raw.toString("utf8");
  }
  if (raw instanceof ArrayBuffer) {
    return Buffer.from(raw).toString("utf8");
  }
  if (Array.isArray(raw)) {
    return Buffer.concat(
      raw.map((chunk) =>
        Buffer.isBuffer(chunk) ? chunk : Buffer.from(String(chunk)),
      ),
    ).toString("utf8");
  }
  if (
    raw !== null &&
    raw !== undefined &&
    typeof (raw as { toString?: unknown }).toString === "function"
  ) {
    return String(raw);
  }
  return "";
}

/**
 * Manages shared, cursor-resumable WebSocket channels over `transcript.jsonl`,
 * Live Antigravity 2.0 state, Interactive ACP streams, and global workspace sync deltas.
 */
export class StreamHub {
  private readonly protocolVersion: string;
  private readonly hostMode: HostMode;
  private readonly brainDir: string;
  private readonly projectsDir: string | undefined;
  private readonly projectPrefs: ProjectPrefsStore | undefined;
  private readonly liveEngine: LiveAgy2Engine | undefined;
  private readonly acpEngine: AcpEngine | undefined;
  private readonly agyCli: AgyCliService | undefined;
  private readonly messageQueue: MessageQueueService | undefined;
  private readonly akagiPulse: AkagiPulseService | undefined;
  private readonly akagiRooms: AkagiRoomsService | undefined;
  private readonly transcriptStore: TranscriptStore;
  private readonly customPollIntervalMs: number | undefined;
  private readonly acpCoalesceMs: number;
  private readonly channelIdleGraceMs: number;

  private readonly connections = new Set<ConnectionState>();
  private readonly channels = new Map<string, ConversationChannel>();
  private readonly acpDeltaBuckets = new Map<string, DeltaCoalesceBucket>();
  private readonly burstTimers = new Set<NodeJS.Timeout>();

  private globalRevision = 0;
  private unsubscribeAcpEvents: (() => void) | null = null;
  private unsubscribeAcpDelta: (() => void) | null = null;
  private unsubscribeLiveDelta: (() => void) | null = null;
  private unsubscribeQueueUpdates: (() => void) | null = null;
  private unsubscribePulseOps: (() => void) | null = null;
  private unsubscribePulseRefresh: (() => void) | null = null;
  private unsubscribeTimerInterrupted: (() => void) | null = null;
  private unsubscribeRoomsUpdated: (() => void) | null = null;
  private heartbeatTimer: NodeJS.Timeout | null = null;
  private quotaTimer: NodeJS.Timeout | null = null;
  private projectsWatcher: fsSync.FSWatcher | null = null;
  private projectsDebounceTimer: NodeJS.Timeout | null = null;
  private closed = false;

  public constructor(options: StreamHubOptions) {
    this.protocolVersion = options.protocolVersion;
    this.hostMode = options.hostMode;
    this.brainDir = options.brainDir;
    this.projectsDir = options.projectsDir;
    this.projectPrefs = options.projectPrefs;
    this.liveEngine = options.liveEngine;
    this.acpEngine = options.acpEngine;
    this.agyCli = options.agyCli;
    this.messageQueue = options.messageQueue;
    this.akagiPulse = options.akagiPulse;
    this.akagiRooms = options.akagiRooms;
    this.transcriptStore = options.transcriptStore ?? new TranscriptStore();
    this.customPollIntervalMs = options.pollIntervalMs;
    this.acpCoalesceMs = options.acpCoalesceMs ?? ACP_DELTA_COALESCE_MS;
    this.channelIdleGraceMs =
      options.channelIdleGraceMs ?? DEFAULT_CHANNEL_IDLE_GRACE_MS;

    if (this.acpEngine) {
      this.unsubscribeAcpEvents = this.acpEngine.onEvent((event) => {
        this.handleAcpEvent(event);
      });
      this.unsubscribeAcpDelta = this.acpEngine.onConversationsDelta((delta) => {
        this.broadcastConversationsDelta(delta.upserted, delta.deletedIds);
      });
    }

    if (this.liveEngine) {
      this.unsubscribeLiveDelta = this.liveEngine.onConversationsDelta((delta) => {
        this.broadcastConversationsDelta(delta.upserted, delta.deletedIds);
      });
    }

    if (this.messageQueue) {
      this.unsubscribeQueueUpdates = this.messageQueue.onQueueUpdated(
        (conversationId, items) => {
          const channel = this.channels.get(conversationId);
          if (!channel || channel.stopped) {
            return;
          }
          if (items.length > 0 && !channel.stateTimer && this.liveEngine?.isReady()) {
            this.rescheduleStateTimer(channel);
          }
          this.emitConversationFrame(channel, {
            type: "conversation.queue_updated",
            seq: this.nextChannelSeq(channel),
            conversationId,
            items,
          });
        },
      );
    }

    if (this.akagiPulse) {
      this.unsubscribePulseOps = this.akagiPulse.onPulseOps((ops) => {
        this.broadcastAkagiPulseOps(ops);
      });
      this.unsubscribePulseRefresh = this.akagiPulse.onRefreshRequested((requestId) => {
        this.broadcastGlobalFrame({
          type: "akagi.timers_refresh_requested",
          requestId,
        });
      });
      this.unsubscribeTimerInterrupted = this.akagiPulse.onTimerInterrupted((ev) => {
        this.broadcastAkagiTimerInterrupted(ev);
      });
    }

    if (this.akagiRooms) {
      this.unsubscribeRoomsUpdated = this.akagiRooms.onRoomsUpdated((snapshot) => {
        this.broadcastAkagiRoomsUpdated(snapshot);
      });
    }

    this.heartbeatTimer = setInterval(() => {
      this.runHeartbeatSweep();
    }, HEARTBEAT_INTERVAL_MS);
    this.heartbeatTimer.unref();

    this.quotaTimer = setInterval(() => {
      void this.broadcastQuotaIfSubscribed();
    }, QUOTA_BROADCAST_INTERVAL_MS);
    this.quotaTimer.unref();

    this.startProjectsWatcher();
  }

  public getTranscriptStore(): TranscriptStore {
    return this.transcriptStore;
  }

  public attach(socket: StreamSocket, deviceId: string | null = null): void {
    const conn: ConnectionState = {
      socket,
      deviceId,
      subscribedConversations: new Set(),
      globalSubscribed: false,
      processingChain: Promise.resolve(),
      alive: true,
      closed: false,
    };
    this.connections.add(conn);

    this.sendFrame(conn, {
      type: "hello",
      protocolVersion: this.protocolVersion,
      hostMode: this.hostMode,
      serverTime: new Date().toISOString(),
    });

    socket.on("message", (raw: unknown) => {
      conn.alive = true;
      conn.processingChain = conn.processingChain
        .then(() => this.handleMessage(conn, raw))
        .catch(() => undefined);
    });

    socket.on("pong", () => {
      conn.alive = true;
    });

    socket.on("close", () => {
      this.teardownConnection(conn);
    });

    socket.on("error", () => {
      this.teardownConnection(conn);
    });
  }

  /**
   * Immediately terminates all open WebSockets associated with a revoked deviceId.
   */
  public disconnectDevice(deviceId: string): void {
    for (const conn of Array.from(this.connections)) {
      if (conn.deviceId !== deviceId) {
        continue;
      }
      this.teardownConnection(conn);
      try {
        if (
          conn.socket.readyState === undefined ||
          conn.socket.readyState === WS_OPEN_STATE
        ) {
          conn.socket.close(4001, "DEVICE_REVOKED");
        }
      } catch {
        // Ignore close errors
      }
    }
  }

  /**
   * Called after `POST /messages` dispatches to `live_agy2` (`agentapi`),
   * immediately boosting poll/watch cadence and broadcasting optimistic RUNNING state.
   */
  public notifyLiveMessageDispatched(conversationId: string): void {
    const channel = this.channels.get(conversationId);
    if (!channel || channel.stopped) {
      return;
    }
    const nowMs = Date.now();
    channel.activeBoostUntilMs = nowMs + ACTIVE_BOOST_WINDOW_MS;
    channel.watcher?.setPollInterval(this.getActiveWatchPollMs());
    channel.watcher?.nudge();
    this.rescheduleStateTimer(channel);

    if (channel.lastRunState !== "RUN_STATE_RUNNING") {
      channel.lastRunState = "RUN_STATE_RUNNING";
      channel.lastActivityPhase = "foreground_busy";
      channel.lastUpdatedAt = new Date(nowMs).toISOString();
      channel.lastStateKey = this.computeChannelStateKey(channel);
      this.emitConversationFrame(channel, {
        type: "conversation.state",
        seq: this.nextChannelSeq(channel),
        conversationId,
        runState: "RUN_STATE_RUNNING",
        activityPhase: channel.lastActivityPhase,
        activeBackgroundTaskCount: channel.lastActiveBackgroundTaskCount,
        permissionMode: channel.lastPermissionMode,
        contextUsage: channel.lastContextUsage,
        title: channel.lastTitle,
        awaitingDesktopInput: channel.lastAwaitingDesktopInput,
        updatedAt: channel.lastUpdatedAt,
      });
    }

    // Burst nudges catch Antigravity's initial USER_INPUT flush within ~150-450ms
    for (const delayMs of [150, 450, 1_000]) {
      const timer = setTimeout(() => {
        this.burstTimers.delete(timer);
        if (!this.closed && !channel.stopped) {
          channel.watcher?.nudge();
        }
      }, delayMs);
      timer.unref();
      this.burstTimers.add(timer);
    }
  }

  public hasAnyConnectedClient(): boolean {
    for (const conn of this.connections) {
      if (
        !conn.closed &&
        (conn.socket.readyState === undefined || conn.socket.readyState === WS_OPEN_STATE)
      ) {
        return true;
      }
    }
    return false;
  }

  public hasConnectedGlobalClient(): boolean {
    for (const conn of this.connections) {
      if (
        !conn.closed &&
        conn.globalSubscribed &&
        (conn.socket.readyState === undefined || conn.socket.readyState === WS_OPEN_STATE)
      ) {
        return true;
      }
    }
    return false;
  }

  public broadcastAkagiPulseOps(ops: readonly AkagiPulseOp[]): void {
    if (ops.length === 0) {
      return;
    }
    this.broadcastGlobalFrame({ type: "akagi.pulse_ops", ops });
  }

  public broadcastAkagiRoomsUpdated(snapshot: AkagiRoomsSnapshot): void {
    this.broadcastGlobalFrame({ type: "akagi.rooms_updated", snapshot });
  }

  public broadcastAkagiTimerInterrupted(event: AkagiTimerInterruptedEvent): void {
    this.broadcastGlobalFrame({
      type: "akagi.timer_interrupted",
      timerId: event.timerId,
      deliveryKey: event.deliveryKey,
      reason: event.reason,
      resetAt: event.resetAt,
      message: event.message,
    });
  }

  private broadcastGlobalFrame(frame: ServerFrame): void {
    let serialized: string | null = null;
    for (const conn of this.connections) {
      if (!conn.closed && conn.globalSubscribed) {
        if (serialized === null) {
          serialized = JSON.stringify(frame);
        }
        this.sendSerializedFrame(conn, serialized);
      }
    }
  }

  public broadcastProjects(projects: readonly ProjectItem[]): void {
    this.broadcastGlobalFrame({ type: "projects.updated", projects });
  }

  public broadcastConversationsDelta(
    upserted: readonly ConversationSummary[],
    deletedIds: readonly string[],
  ): void {
    if (upserted.length === 0 && deletedIds.length === 0) {
      return;
    }
    this.globalRevision += 1;
    this.broadcastGlobalFrame({
      type: "conversations.delta",
      upserted,
      deletedIds,
      revision: this.globalRevision,
    });
  }

  public closeAll(): void {
    this.closed = true;
    this.unsubscribeAcpEvents?.();
    this.unsubscribeAcpEvents = null;
    this.unsubscribeAcpDelta?.();
    this.unsubscribeAcpDelta = null;
    this.unsubscribeLiveDelta?.();
    this.unsubscribeLiveDelta = null;
    this.unsubscribeQueueUpdates?.();
    this.unsubscribeQueueUpdates = null;
    this.unsubscribePulseOps?.();
    this.unsubscribePulseOps = null;
    this.unsubscribePulseRefresh?.();
    this.unsubscribePulseRefresh = null;
    this.unsubscribeTimerInterrupted?.();
    this.unsubscribeTimerInterrupted = null;
    this.unsubscribeRoomsUpdated?.();
    this.unsubscribeRoomsUpdated = null;

    if (this.heartbeatTimer !== null) {
      clearInterval(this.heartbeatTimer);
      this.heartbeatTimer = null;
    }
    if (this.quotaTimer !== null) {
      clearInterval(this.quotaTimer);
      this.quotaTimer = null;
    }
    if (this.projectsDebounceTimer !== null) {
      clearTimeout(this.projectsDebounceTimer);
      this.projectsDebounceTimer = null;
    }
    if (this.projectsWatcher !== null) {
      this.projectsWatcher.close();
      this.projectsWatcher = null;
    }
    for (const timer of this.burstTimers) {
      clearTimeout(timer);
    }
    this.burstTimers.clear();

    for (const bucket of this.acpDeltaBuckets.values()) {
      if (bucket.timer !== null) {
        clearTimeout(bucket.timer);
      }
    }
    this.acpDeltaBuckets.clear();

    for (const channel of Array.from(this.channels.values())) {
      this.destroyChannel(channel);
    }

    for (const conn of Array.from(this.connections)) {
      this.teardownConnection(conn);
      try {
        if (
          conn.socket.readyState === undefined ||
          conn.socket.readyState === WS_OPEN_STATE
        ) {
          conn.socket.close(1001, "SERVER_SHUTDOWN");
        }
      } catch {
        // Ignore socket close errors during shutdown
      }
    }
  }

  private getActivePollMs(): number {
    return this.customPollIntervalMs ?? DEFAULT_ACTIVE_POLL_INTERVAL_MS;
  }

  private getIdlePollMs(): number {
    return this.customPollIntervalMs ?? DEFAULT_IDLE_POLL_INTERVAL_MS;
  }

  private getActiveWatchPollMs(): number {
    return this.customPollIntervalMs ?? DEFAULT_ACTIVE_WATCH_POLL_MS;
  }

  private getIdleWatchPollMs(): number {
    return this.customPollIntervalMs ?? DEFAULT_IDLE_WATCH_POLL_MS;
  }

  private isChannelActive(channel: ConversationChannel): boolean {
    return (
      channel.lastRunState === "RUN_STATE_RUNNING" ||
      channel.lastRunState === "RUN_STATE_CANCELLING" ||
      Date.now() < channel.activeBoostUntilMs
    );
  }

  private nextChannelSeq(channel: ConversationChannel): number {
    channel.seq += 1;
    return channel.seq;
  }

  private pushToRingBuffer(
    channel: ConversationChannel,
    frame: SequencedConversationFrame,
  ): void {
    channel.ringBuffer.push(frame);
    if (channel.ringBuffer.length > MAX_RING_BUFFER_SIZE) {
      channel.ringBuffer.splice(
        0,
        channel.ringBuffer.length - MAX_RING_BUFFER_SIZE,
      );
    }
  }

  private computeChannelStateKey(channel: ConversationChannel): string {
    return JSON.stringify([
      channel.lastRunState,
      channel.lastActivityPhase,
      channel.lastActiveBackgroundTaskCount,
      channel.lastContextUsage?.usedTokens ?? 0,
      channel.lastTitle,
      channel.lastAwaitingDesktopInput,
    ]);
  }

  private shouldRetainChannelWithoutSubscribers(
    channel: ConversationChannel,
  ): boolean {
    if (this.messageQueue?.hasPendingItems(channel.conversationId)) {
      return true;
    }
    return (
      channel.lastRunState === "RUN_STATE_RUNNING" ||
      channel.lastRunState === "RUN_STATE_CANCELLING"
    );
  }

  private scheduleChannelIdleGrace(channel: ConversationChannel): void {
    if (channel.stopped || channel.subscribers.size > 0) {
      return;
    }
    if (this.channelIdleGraceMs <= 0 && !this.shouldRetainChannelWithoutSubscribers(channel)) {
      this.destroyChannel(channel);
      return;
    }
    if (channel.idleGraceTimer !== null) {
      clearTimeout(channel.idleGraceTimer);
      channel.idleGraceTimer = null;
    }
    const graceMs = Math.max(1_000, this.channelIdleGraceMs);
    channel.idleGraceTimer = setTimeout(() => {
      channel.idleGraceTimer = null;
      if (channel.stopped || channel.subscribers.size > 0) {
        return;
      }
      if (this.shouldRetainChannelWithoutSubscribers(channel)) {
        this.scheduleChannelIdleGrace(channel);
        return;
      }
      this.destroyChannel(channel);
    }, graceMs);
    channel.idleGraceTimer.unref();
  }

  private cancelChannelIdleGrace(channel: ConversationChannel): void {
    if (channel.idleGraceTimer !== null) {
      clearTimeout(channel.idleGraceTimer);
      channel.idleGraceTimer = null;
    }
  }

  private emitConversationFrame(
    channel: ConversationChannel,
    frame: SequencedConversationFrame,
  ): void {
    this.pushToRingBuffer(channel, frame);
    if (channel.subscribers.size === 0) {
      return;
    }
    const serialized = JSON.stringify(frame);
    for (const conn of Array.from(channel.subscribers)) {
      if (!conn.closed) {
        this.sendSerializedFrame(conn, serialized);
      }
    }
  }

  private sendFrame(conn: ConnectionState, frame: ServerFrame): void {
    if (conn.closed) {
      return;
    }
    this.sendSerializedFrame(conn, JSON.stringify(frame));
  }

  private sendSerializedFrame(conn: ConnectionState, serialized: string): void {
    if (conn.closed) {
      return;
    }
    if (
      conn.socket.readyState !== undefined &&
      conn.socket.readyState !== WS_OPEN_STATE
    ) {
      return;
    }
    if (
      typeof conn.socket.bufferedAmount === "number" &&
      conn.socket.bufferedAmount > MAX_BUFFERED_AMOUNT_BYTES
    ) {
      this.teardownConnection(conn);
      try {
        conn.socket.close(4008, "SLOW_CONSUMER");
      } catch {
        // Ignore close error
      }
      return;
    }
    try {
      conn.socket.send(serialized);
    } catch {
      this.teardownConnection(conn);
    }
  }

  private async handleMessage(conn: ConnectionState, raw: unknown): Promise<void> {
    if (conn.closed) {
      return;
    }

    let parsedJson: unknown;
    try {
      parsedJson = JSON.parse(rawDataToString(raw));
    } catch {
      this.sendFrame(conn, {
        type: "error",
        code: "INVALID_JSON",
        message: "Malformed WebSocket JSON frame.",
      });
      return;
    }

    const parsed = clientFrameSchema.safeParse(parsedJson);
    if (!parsed.success) {
      this.sendFrame(conn, {
        type: "error",
        code: "INVALID_FRAME",
        message: "Unsupported or invalid WebSocket client frame.",
      });
      return;
    }

    const frame = parsed.data;
    if (frame.type === "ping") {
      this.sendFrame(conn, { type: "pong", ts: frame.ts, serverTs: Date.now() });
      return;
    }

    if (frame.type === "subscribe_global") {
      conn.globalSubscribed = true;
      void this.broadcastQuotaToConnection(conn);
      const pendingOps = this.akagiPulse?.getPendingOps() ?? [];
      if (pendingOps.length > 0) {
        this.sendFrame(conn, { type: "akagi.pulse_ops", ops: pendingOps });
      }
      return;
    }

    if (frame.type === "unsubscribe_global") {
      conn.globalSubscribed = false;
      return;
    }

    try {
      assertSafeConversationId(frame.conversationId);
    } catch {
      this.sendFrame(conn, {
        type: "error",
        code: "INVALID_CONVERSATION_ID",
        message: "Invalid conversationId.",
        conversationId: null,
      });
      return;
    }

    if (frame.type === "unsubscribe") {
      this.unsubscribeFromConversation(conn, frame.conversationId);
      return;
    }

    await this.subscribeToConversation(
      conn,
      frame.conversationId,
      frame.lastSeq,
      frame.lastStepIndex,
    );
  }

  private getOrCreateChannel(conversationId: string): ConversationChannel {
    const existing = this.channels.get(conversationId);
    if (existing) {
      return existing;
    }
    const channel: ConversationChannel = {
      conversationId,
      subscribers: new Set(),
      seq: 0,
      ringBuffer: [],
      watcher: null,
      stateTimer: null,
      stepStateFollowUpTimer: null,
      idleGraceTimer: null,
      statePollInFlight: false,
      lastStateKey: null,
      lastRunState: "RUN_STATE_IDLE",
      lastActivityPhase: "idle",
      lastActiveBackgroundTaskCount: 0,
      lastPermissionMode: null,
      lastContextUsage: null,
      lastTitle: null,
      lastUpdatedAt: new Date().toISOString(),
      lastAwaitingDesktopInput: false,
      latestStep: null,
      activeBoostUntilMs: 0,
      liveInitPromise: null,
      stopped: false,
    };
    this.channels.set(conversationId, channel);
    return channel;
  }

  private async subscribeToConversation(
    conn: ConnectionState,
    conversationId: string,
    lastSeq: number | undefined,
    lastStepIndex: number | undefined,
  ): Promise<void> {
    if (conn.closed) {
      return;
    }

    const channel = this.getOrCreateChannel(conversationId);
    this.cancelChannelIdleGrace(channel);
    const afterStepIndex = lastStepIndex ?? -1;
    const clientRequestedSeqReplay = lastSeq !== undefined && lastSeq > 0;
    let resyncRequired = false;

    if (lastSeq !== undefined && lastSeq > channel.seq) {
      channel.seq = lastSeq;
    }

    // Attempt exact cursor replay from ring buffer when client supplies lastSeq > 0
    if (clientRequestedSeqReplay) {
      const oldestSeq =
        channel.ringBuffer.length > 0 ? channel.ringBuffer[0]!.seq : null;
      if (oldestSeq !== null && lastSeq! >= oldestSeq - 1) {
        let replayedCount = 0;
        let replayedStateFrame = false;
        for (const buffered of channel.ringBuffer) {
          if (conn.closed) {
            return;
          }
          if (buffered.seq > lastSeq!) {
            if (buffered.type === "conversation.state") {
              replayedStateFrame = true;
            }
            this.sendFrame(conn, buffered);
            replayedCount += 1;
          }
        }
        conn.subscribedConversations.add(conversationId);
        channel.subscribers.add(conn);

        // Always re-emit unresolved ACP interactive requests on reconnect so sheets never deadlock
        if (this.acpEngine?.hasSession(conversationId)) {
          this.emitPendingAcpRequestsToConn(conn, channel, conversationId);
          const summary = this.acpEngine.getConversation(conversationId);
          if (summary && !conn.closed) {
            this.sendFrame(conn, {
              type: "conversation.state",
              seq: this.nextChannelSeq(channel),
              conversationId,
              runState: summary.runState,
              activityPhase: summary.activityPhase ?? "idle",
              activeBackgroundTaskCount: summary.activeBackgroundTaskCount ?? 0,
              permissionMode: summary.permissionMode ?? "request_review",
              contextUsage: summary.contextUsage ?? null,
              title: summary.title,
              awaitingDesktopInput: false,
              updatedAt: summary.updatedAt,
            });
          }
        } else if (this.liveEngine?.isReady()) {
          if (!replayedStateFrame && channel.lastStateKey !== null && !conn.closed) {
            this.sendFrame(conn, {
              type: "conversation.state",
              seq: this.nextChannelSeq(channel),
              conversationId,
              runState: channel.lastRunState,
              activityPhase: channel.lastActivityPhase,
              activeBackgroundTaskCount: channel.lastActiveBackgroundTaskCount,
              permissionMode: null,
              contextUsage: channel.lastContextUsage,
              title: channel.lastTitle,
              awaitingDesktopInput: channel.lastAwaitingDesktopInput,
              updatedAt: channel.lastUpdatedAt,
            });
          }
          void this.pollChannelState(channel);
        }

        if (this.messageQueue && !conn.closed) {
          this.sendFrame(conn, {
            type: "conversation.queue_updated",
            seq: this.nextChannelSeq(channel),
            conversationId,
            items: this.messageQueue.list(conversationId),
          });
        }

        this.sendFrame(conn, {
          type: "subscribe.ack",
          conversationId,
          latestSeq: channel.seq,
          latestStepIndex: channel.latestStep?.stepIndex ?? afterStepIndex,
          replayedCount,
          resyncRequired: false,
        });
        return;
      }
      // Ring buffer missed (evicted overflow, expired grace TTL, or bridge restart)
      resyncRequired = true;
    }

    // ACP session subscription (initial or ring-buffer fallback)
    if (this.acpEngine?.hasSession(conversationId)) {
      this.flushAcpDeltaBucket(conversationId);
      const replayed = this.acpEngine.getTranscript(conversationId, afterStepIndex);
      let replayedCount = 0;
      for (const step of replayed) {
        if (conn.closed) {
          return;
        }
        channel.latestStep = step;
        this.sendFrame(conn, {
          type: "transcript.step",
          seq: this.nextChannelSeq(channel),
          conversationId,
          step,
        });
        replayedCount += 1;
      }

      const recovery = this.acpEngine.getRecoveryState(conversationId);
      if (recovery.activeTurn && !conn.closed) {
        this.sendFrame(conn, {
          type: "acp.turn_snapshot",
          seq: this.nextChannelSeq(channel),
          conversationId,
          text: recovery.activeTurn.text,
          thinking: recovery.activeTurn.thinking,
          toolCalls: recovery.activeTurn.toolCalls,
        });
        replayedCount += 1;
      }

      if (!conn.closed) {
        this.emitPendingAcpRequestsToConn(conn, channel, conversationId);
      }

      const summary = this.acpEngine.getConversation(conversationId);
      if (summary && !conn.closed) {
        channel.lastRunState = summary.runState;
        channel.lastActivityPhase = summary.activityPhase ?? "idle";
        channel.lastActiveBackgroundTaskCount = summary.activeBackgroundTaskCount ?? 0;
        channel.lastPermissionMode = summary.permissionMode ?? "request_review";
        channel.lastContextUsage = summary.contextUsage ?? null;
        channel.lastTitle = summary.title;
        channel.lastUpdatedAt = summary.updatedAt;
        this.sendFrame(conn, {
          type: "conversation.state",
          seq: this.nextChannelSeq(channel),
          conversationId,
          runState: summary.runState,
          activityPhase: channel.lastActivityPhase,
          activeBackgroundTaskCount: channel.lastActiveBackgroundTaskCount,
          permissionMode: channel.lastPermissionMode,
          contextUsage: channel.lastContextUsage,
          title: summary.title,
          awaitingDesktopInput: false,
          updatedAt: summary.updatedAt,
        });
      }

      if (this.messageQueue && !conn.closed) {
        this.sendFrame(conn, {
          type: "conversation.queue_updated",
          seq: this.nextChannelSeq(channel),
          conversationId,
          items: this.messageQueue.list(conversationId),
        });
      }

      conn.subscribedConversations.add(conversationId);
      channel.subscribers.add(conn);

      this.sendFrame(conn, {
        type: "subscribe.ack",
        conversationId,
        latestSeq: channel.seq,
        latestStepIndex: channel.latestStep?.stepIndex ?? afterStepIndex,
        replayedCount,
        resyncRequired,
      });
      return;
    }

    // Live Agy 2.0 subscription (shared TranscriptStore + shared TranscriptWatcher + adaptive poller)
    let snapshot;
    try {
      snapshot = await this.transcriptStore.readSnapshot(
        this.brainDir,
        conversationId,
      );
    } catch (err) {
      if (!conn.closed) {
        this.sendFrame(conn, {
          type: "error",
          code: "TRANSCRIPT_READ_ERROR",
          message:
            err instanceof Error ? err.message : "Failed to read transcript.",
          conversationId,
        });
      }
      if (channel.subscribers.size === 0) {
        this.destroyChannel(channel);
      }
      return;
    }

    if (conn.closed) {
      if (channel.subscribers.size === 0) {
        this.destroyChannel(channel);
      }
      return;
    }

    const allSteps = snapshot.steps;
    const latestFromDisk = allSteps[allSteps.length - 1] ?? null;
    channel.lastContextUsage = extractLatestContextUsage(allSteps);
    channel.lastActiveBackgroundTaskCount = extractBackgroundTasksFromSteps(allSteps).filter(
      (t) => t.status === "running",
    ).length;
    if (
      latestFromDisk &&
      (!channel.latestStep ||
        latestFromDisk.stepIndex >= channel.latestStep.stepIndex)
    ) {
      channel.latestStep = latestFromDisk;
      channel.lastAwaitingDesktopInput = detectAwaitingDesktopInput([
        latestFromDisk,
      ]);
    }

    const replayedSteps =
      afterStepIndex < 0
        ? allSteps
        : allSteps.filter((step) => step.stepIndex > afterStepIndex);

    for (const step of replayedSteps) {
      if (conn.closed) {
        return;
      }
      this.sendFrame(conn, {
        type: "transcript.step",
        seq: this.nextChannelSeq(channel),
        conversationId,
        step,
      });
    }

    conn.subscribedConversations.add(conversationId);
    channel.subscribers.add(conn);

    // Start shared TranscriptWatcher initialized at exact byteOffset already read (ZERO 2nd full-file read!)
    if (!channel.watcher) {
      const watcher = new TranscriptWatcher({
        brainDir: this.brainDir,
        conversationId,
        afterStepIndex: latestFromDisk ? latestFromDisk.stepIndex : -1,
        initialByteOffset: snapshot.byteOffset,
        initialFileIno: snapshot.fileIno,
        initialStepSignatures: snapshot.stepSignatures,
        pollIntervalMs: this.isChannelActive(channel)
          ? this.getActiveWatchPollMs()
          : this.getIdleWatchPollMs(),
        onStep: (step) => {
          if (channel.stopped) {
            return;
          }
          // TranscriptStore reads incrementally from byteOffset & guards same-size rewrites;
          // do NOT invalidate cached byteOffset/fullCursor on append!
          channel.activeBoostUntilMs = Date.now() + ACTIVE_BOOST_WINDOW_MS;
          channel.watcher?.setPollInterval(this.getActiveWatchPollMs());
          this.rescheduleStateTimer(channel);

          if (
            !channel.latestStep ||
            step.stepIndex >= channel.latestStep.stepIndex
          ) {
            channel.latestStep = step;
          }

          if (step.contextUsage && step.contextUsage.usedTokens > 0) {
            channel.lastContextUsage = step.contextUsage;
          }
          if (step.toolCalls.length > 0) {
            const bgDelta = extractBackgroundTasksFromSteps([step]).filter(
              (t) => t.status === "running",
            ).length;
            if (bgDelta > 0) {
              channel.lastActiveBackgroundTaskCount = Math.max(
                channel.lastActiveBackgroundTaskCount,
                bgDelta,
              );
            }
          }

          this.emitConversationFrame(channel, {
            type: "transcript.step",
            seq: this.nextChannelSeq(channel),
            conversationId,
            step,
          });

          // When a final assistant step finishes with no pending tools, confirm IDLE promptly
          if (
            step.role === "assistant" &&
            step.status.toUpperCase() === "DONE" &&
            step.toolCalls.length === 0 &&
            this.liveEngine?.isReady()
          ) {
            if (channel.stepStateFollowUpTimer !== null) {
              clearTimeout(channel.stepStateFollowUpTimer);
            }
            channel.stepStateFollowUpTimer = setTimeout(() => {
              channel.stepStateFollowUpTimer = null;
              if (
                !channel.stopped &&
                (channel.subscribers.size > 0 ||
                  this.shouldRetainChannelWithoutSubscribers(channel))
              ) {
                void this.pollChannelState(channel);
              }
            }, 500);
            channel.stepStateFollowUpTimer.unref();
          }

          // Immediately propagate awaitingDesktopInput flips without waiting for state timer
          const awaitingNow = detectAwaitingDesktopInput(
            channel.latestStep ? [channel.latestStep] : [],
          );
          if (awaitingNow !== channel.lastAwaitingDesktopInput) {
            channel.lastAwaitingDesktopInput = awaitingNow;
            channel.lastUpdatedAt = new Date().toISOString();
            channel.lastStateKey = this.computeChannelStateKey(channel);
            this.emitConversationFrame(channel, {
              type: "conversation.state",
              seq: this.nextChannelSeq(channel),
              conversationId,
              runState: channel.lastRunState,
              activityPhase: channel.lastActivityPhase,
              activeBackgroundTaskCount: channel.lastActiveBackgroundTaskCount,
              permissionMode: channel.lastPermissionMode,
              contextUsage: channel.lastContextUsage,
              title: channel.lastTitle,
              awaitingDesktopInput: awaitingNow,
              updatedAt: channel.lastUpdatedAt,
            });
          }
        },
        onError: (err) => {
          if (channel.stopped) {
            return;
          }
          for (const subConn of channel.subscribers) {
            this.sendFrame(subConn, {
              type: "error",
              code: "TRANSCRIPT_WATCH_ERROR",
              message:
                err instanceof Error
                  ? err.message
                  : "Failed to watch transcript.",
              conversationId,
            });
          }
        },
      });
      channel.watcher = watcher;
      watcher.start();
    }

    if (this.liveEngine?.isReady()) {
      if (channel.lastStateKey !== null) {
        // Channel already polled state for another subscriber — send immediate current snapshot to new subscriber
        this.sendFrame(conn, {
          type: "conversation.state",
          seq: this.nextChannelSeq(channel),
          conversationId,
          runState: channel.lastRunState,
          activityPhase: channel.lastActivityPhase,
          activeBackgroundTaskCount: channel.lastActiveBackgroundTaskCount,
          permissionMode: null,
          contextUsage: channel.lastContextUsage,
          title: channel.lastTitle,
          awaitingDesktopInput: channel.lastAwaitingDesktopInput,
          updatedAt: channel.lastUpdatedAt,
        });
      }
      // Always trigger a fresh LS check on subscribe/reconnect so IDLE transitions are never missed
      void this.pollChannelState(channel);
      if (!channel.stateTimer) {
        this.rescheduleStateTimer(channel);
      }
    }

    if (this.messageQueue && !conn.closed) {
      this.sendFrame(conn, {
        type: "conversation.queue_updated",
        seq: this.nextChannelSeq(channel),
        conversationId,
        items: this.messageQueue.list(conversationId),
      });
    }

    this.sendFrame(conn, {
      type: "subscribe.ack",
      conversationId,
      latestSeq: channel.seq,
      latestStepIndex: channel.latestStep?.stepIndex ?? afterStepIndex,
      replayedCount: replayedSteps.length,
      resyncRequired,
    });
  }

  private emitPendingAcpRequestsToConn(
    conn: ConnectionState,
    channel: ConversationChannel,
    conversationId: string,
  ): void {
    if (!this.acpEngine) {
      return;
    }
    const recovery = this.acpEngine.getRecoveryState(conversationId);
    for (const perm of recovery.pendingPermissions) {
      if (conn.closed) {
        return;
      }
      this.sendFrame(conn, {
        type: "acp.permission_request",
        seq: this.nextChannelSeq(channel),
        conversationId,
        requestId: perm.requestId,
        toolName: perm.toolName,
        summary: perm.summary,
        commandOrPath: perm.commandOrPath,
      });
    }
    for (const elicit of recovery.pendingElicitations) {
      if (conn.closed) {
        return;
      }
      this.sendFrame(conn, {
        type: "acp.elicitation_request",
        seq: this.nextChannelSeq(channel),
        conversationId,
        requestId: elicit.requestId,
        questions: elicit.questions,
      });
    }
  }

  private async pollChannelState(channel: ConversationChannel): Promise<void> {
    if (
      channel.stopped ||
      channel.statePollInFlight ||
      !this.liveEngine?.isReady() ||
      (channel.subscribers.size === 0 &&
        !this.shouldRetainChannelWithoutSubscribers(channel) &&
        channel.idleGraceTimer === null)
    ) {
      return;
    }
    channel.statePollInFlight = true;
    try {
      const summary = await this.liveEngine.getConversation(
        channel.conversationId,
      );
      if (channel.stopped) {
        return;
      }
      const prevRunState = channel.lastRunState;
      const awaitingDesktopInput = detectAwaitingDesktopInput(
        channel.latestStep ? [channel.latestStep] : [],
      );
      const activityPhase: ActivityPhase =
        summary.runState === "RUN_STATE_RUNNING"
          ? "foreground_busy"
          : channel.lastActiveBackgroundTaskCount > 0
            ? "background_only"
            : "idle";
      channel.lastRunState = summary.runState;
      channel.lastActivityPhase = activityPhase;
      channel.lastTitle = summary.title;
      channel.lastUpdatedAt = summary.updatedAt;
      channel.lastAwaitingDesktopInput = awaitingDesktopInput;

      const stateKey = this.computeChannelStateKey(channel);

      if (stateKey !== channel.lastStateKey) {
        channel.lastStateKey = stateKey;
        this.emitConversationFrame(channel, {
          type: "conversation.state",
          seq: this.nextChannelSeq(channel),
          conversationId: channel.conversationId,
          runState: summary.runState,
          activityPhase,
          activeBackgroundTaskCount: channel.lastActiveBackgroundTaskCount,
          permissionMode: null,
          contextUsage: channel.lastContextUsage,
          title: summary.title,
          awaitingDesktopInput,
          updatedAt: summary.updatedAt,
        });
      }

      // Adapt poll/watch intervals based on active vs idle state
      const active = this.isChannelActive(channel);
      channel.watcher?.setPollInterval(
        active ? this.getActiveWatchPollMs() : this.getIdleWatchPollMs(),
      );
      this.rescheduleStateTimer(channel);

      // Broadcast fresh quota and flush any FIFO queued messages when a turn finishes RUNNING -> IDLE
      // (or when a queued message is waiting on an already-IDLE conversation)
      if (
        prevRunState === "RUN_STATE_RUNNING" &&
        summary.runState === "RUN_STATE_IDLE"
      ) {
        void this.broadcastQuotaIfSubscribed();
        this.messageQueue?.onConversationReady(channel.conversationId);
      } else if (
        summary.runState === "RUN_STATE_IDLE" &&
        this.messageQueue?.hasPendingItems(channel.conversationId)
      ) {
        this.messageQueue.onConversationReady(channel.conversationId);
      }
    } catch {
      // Ignore transient upstream polling errors so active transcript streaming continues
    } finally {
      channel.statePollInFlight = false;
    }
  }

  private rescheduleStateTimer(channel: ConversationChannel): void {
    if (channel.stopped || !this.liveEngine?.isReady()) {
      return;
    }
    if (channel.stateTimer !== null) {
      clearTimeout(channel.stateTimer);
      channel.stateTimer = null;
    }
    const intervalMs = this.isChannelActive(channel)
      ? this.getActivePollMs()
      : this.getIdlePollMs();
    channel.stateTimer = setTimeout(() => {
      channel.stateTimer = null;
      void this.pollChannelState(channel).finally(() => {
        if (
          !channel.stopped &&
          (channel.subscribers.size > 0 ||
            channel.idleGraceTimer !== null ||
            this.shouldRetainChannelWithoutSubscribers(channel))
        ) {
          this.rescheduleStateTimer(channel);
        }
      });
    }, intervalMs);
    channel.stateTimer.unref();
  }

  private unsubscribeFromConversation(
    conn: ConnectionState,
    conversationId: string,
  ): void {
    conn.subscribedConversations.delete(conversationId);
    const channel = this.channels.get(conversationId);
    if (!channel) {
      return;
    }
    channel.subscribers.delete(conn);
    if (channel.subscribers.size === 0) {
      this.scheduleChannelIdleGrace(channel);
    }
  }

  private destroyChannel(channel: ConversationChannel): void {
    channel.stopped = true;
    this.cancelChannelIdleGrace(channel);
    if (channel.stateTimer !== null) {
      clearTimeout(channel.stateTimer);
      channel.stateTimer = null;
    }
    if (channel.stepStateFollowUpTimer !== null) {
      clearTimeout(channel.stepStateFollowUpTimer);
      channel.stepStateFollowUpTimer = null;
    }
    if (channel.watcher !== null) {
      channel.watcher.stop();
      channel.watcher = null;
    }
    this.flushAcpDeltaBucket(channel.conversationId);
    this.channels.delete(channel.conversationId);
  }

  private handleAcpEvent(event: AcpBridgeEvent): void {
    const channel = this.channels.get(event.conversationId);
    if (!channel || channel.stopped) {
      return;
    }

    // Coalesce high-frequency acp.delta tokens over 35ms window
    if (event.type === "acp.delta" && this.acpCoalesceMs > 0) {
      let bucket = this.acpDeltaBuckets.get(event.conversationId);
      if (!bucket) {
        bucket = { text: "", thinking: "", timer: null };
        this.acpDeltaBuckets.set(event.conversationId, bucket);
      }
      if (event.channel === "thinking") {
        bucket.thinking += event.delta;
      } else {
        bucket.text += event.delta;
      }
      if (bucket.timer === null) {
        bucket.timer = setTimeout(() => {
          this.flushAcpDeltaBucket(event.conversationId);
        }, this.acpCoalesceMs);
        bucket.timer.unref();
      }
      return;
    }

    // Flush any pending deltas BEFORE emitting non-delta events to preserve strict causal ordering
    this.flushAcpDeltaBucket(event.conversationId);

    const seq = this.nextChannelSeq(channel);
    switch (event.type) {
      case "transcript.step":
        channel.latestStep = event.step;
        this.emitConversationFrame(channel, {
          type: "transcript.step",
          seq,
          conversationId: event.conversationId,
          step: event.step,
        });
        break;
      case "transcript.reset":
        channel.latestStep =
          event.steps.length > 0 ? event.steps[event.steps.length - 1]! : null;
        channel.ringBuffer.length = 0;
        this.emitConversationFrame(channel, {
          type: "transcript.reset",
          seq,
          conversationId: event.conversationId,
          steps: event.steps,
          latestStepIndex: event.latestStepIndex,
        });
        break;
      case "conversation.state": {
        const prevRunState = channel.lastRunState;
        channel.lastRunState = event.runState;
        channel.lastActivityPhase = event.activityPhase;
        channel.lastActiveBackgroundTaskCount = event.activeBackgroundTaskCount;
        channel.lastPermissionMode = event.permissionMode;
        channel.lastContextUsage = event.contextUsage;
        channel.lastTitle = event.title;
        channel.lastUpdatedAt = event.updatedAt;
        this.emitConversationFrame(channel, {
          type: "conversation.state",
          seq,
          conversationId: event.conversationId,
          runState: event.runState,
          activityPhase: event.activityPhase,
          activeBackgroundTaskCount: event.activeBackgroundTaskCount,
          permissionMode: event.permissionMode,
          contextUsage: event.contextUsage,
          title: event.title,
          awaitingDesktopInput: event.awaitingDesktopInput,
          updatedAt: event.updatedAt,
        });
        if (
          prevRunState === "RUN_STATE_RUNNING" &&
          event.runState === "RUN_STATE_IDLE"
        ) {
          void this.broadcastQuotaIfSubscribed();
        }
        break;
      }
      case "acp.delta":
        this.emitConversationFrame(channel, {
          type: "acp.delta",
          seq,
          conversationId: event.conversationId,
          channel: event.channel,
          delta: event.delta,
        });
        break;
      case "acp.tool_call":
        this.emitConversationFrame(channel, {
          type: "acp.tool_call",
          seq,
          conversationId: event.conversationId,
          toolCallId: event.toolCallId,
          name: event.name,
          status: event.status,
          summary: event.summary,
          diffPreview: event.diffPreview,
        });
        break;
      case "acp.permission_request":
        this.emitConversationFrame(channel, {
          type: "acp.permission_request",
          seq,
          conversationId: event.conversationId,
          requestId: event.requestId,
          toolName: event.toolName,
          summary: event.summary,
          commandOrPath: event.commandOrPath,
        });
        break;
      case "acp.elicitation_request":
        this.emitConversationFrame(channel, {
          type: "acp.elicitation_request",
          seq,
          conversationId: event.conversationId,
          requestId: event.requestId,
          questions: event.questions,
        });
        break;
    }
  }

  private flushAcpDeltaBucket(conversationId: string): void {
    const bucket = this.acpDeltaBuckets.get(conversationId);
    if (!bucket) {
      return;
    }
    if (bucket.timer !== null) {
      clearTimeout(bucket.timer);
      bucket.timer = null;
    }
    this.acpDeltaBuckets.delete(conversationId);

    const channel = this.channels.get(conversationId);
    if (!channel || channel.stopped) {
      return;
    }

    if (bucket.thinking.length > 0) {
      this.emitConversationFrame(channel, {
        type: "acp.delta",
        seq: this.nextChannelSeq(channel),
        conversationId,
        channel: "thinking",
        delta: bucket.thinking,
      });
    }
    if (bucket.text.length > 0) {
      this.emitConversationFrame(channel, {
        type: "acp.delta",
        seq: this.nextChannelSeq(channel),
        conversationId,
        channel: "text",
        delta: bucket.text,
      });
    }
  }

  private runHeartbeatSweep(): void {
    for (const conn of Array.from(this.connections)) {
      if (conn.closed) {
        continue;
      }
      if (typeof conn.socket.ping !== "function") {
        continue;
      }
      if (!conn.alive) {
        this.teardownConnection(conn);
        try {
          if (typeof conn.socket.terminate === "function") {
            conn.socket.terminate();
          } else {
            conn.socket.close(4008, "HEARTBEAT_TIMEOUT");
          }
        } catch {
          // Ignore terminate errors
        }
        continue;
      }
      conn.alive = false;
      try {
        conn.socket.ping();
      } catch {
        this.teardownConnection(conn);
      }
    }
  }

  private async broadcastQuotaIfSubscribed(): Promise<void> {
    if (this.closed || !this.agyCli) {
      return;
    }
    let hasGlobalSubscriber = false;
    for (const conn of this.connections) {
      if (!conn.closed && conn.globalSubscribed) {
        hasGlobalSubscriber = true;
        break;
      }
    }
    if (!hasGlobalSubscriber) {
      return;
    }
    try {
      const quota = await this.agyCli.getQuota();
      this.broadcastGlobalFrame({ type: "quota.updated", quota });
    } catch {
      // Non-fatal: quota CLI may be temporarily unavailable
    }
  }

  private async broadcastQuotaToConnection(conn: ConnectionState): Promise<void> {
    if (this.closed || conn.closed || !this.agyCli) {
      return;
    }
    try {
      const quota = await this.agyCli.getQuota();
      if (!conn.closed && conn.globalSubscribed) {
        this.sendFrame(conn, { type: "quota.updated", quota });
      }
    } catch {
      // Ignore quota failures
    }
  }

  private startProjectsWatcher(): void {
    if (!this.projectsDir) {
      return;
    }
    try {
      if (!fsSync.existsSync(this.projectsDir)) {
        return;
      }
      this.projectsWatcher = fsSync.watch(
        this.projectsDir,
        { persistent: false },
        () => {
          if (this.closed) {
            return;
          }
          if (this.projectsDebounceTimer !== null) {
            clearTimeout(this.projectsDebounceTimer);
          }
          this.projectsDebounceTimer = setTimeout(() => {
            this.projectsDebounceTimer = null;
            void this.broadcastProjectsUpdate();
          }, 500);
          this.projectsDebounceTimer.unref();
        },
      );
      this.projectsWatcher.on("error", () => {
        this.projectsWatcher?.close();
        this.projectsWatcher = null;
      });
    } catch {
      // Ignore watcher errors on missing directory
    }
  }

  private async broadcastProjectsUpdate(): Promise<void> {
    if (this.closed || !this.projectsDir) {
      return;
    }
    let hasGlobalSubscriber = false;
    for (const conn of this.connections) {
      if (!conn.closed && conn.globalSubscribed) {
        hasGlobalSubscriber = true;
        break;
      }
    }
    if (!hasGlobalSubscriber) {
      return;
    }
    try {
      await this.projectPrefs?.load();
      const rawProjects = await loadProjects(this.projectsDir, { bypassCache: true });
      const projects = applyProjectPreferences(rawProjects, this.projectPrefs);
      this.broadcastProjects(projects);
    } catch {
      // Ignore transient project scan errors
    }
  }

  private teardownConnection(conn: ConnectionState): void {
    if (conn.closed) {
      return;
    }
    conn.closed = true;
    conn.globalSubscribed = false;
    for (const conversationId of Array.from(conn.subscribedConversations)) {
      this.unsubscribeFromConversation(conn, conversationId);
    }
    this.connections.delete(conn);
  }
}
