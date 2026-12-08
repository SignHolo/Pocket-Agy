import { z } from "zod";
import type { HostMode } from "../config.js";
import type {
  AcpBridgeEvent,
  AcpElicitationQuestion,
  AcpEngine,
} from "../engines/acp/index.js";
import type { LiveAgy2Engine } from "../engines/liveAgy2/index.js";
import {
  assertSafeConversationId,
  detectAwaitingDesktopInput,
  readTranscript,
  TranscriptWatcher,
  type TranscriptStep,
} from "../engines/liveAgy2/transcriptReader.js";
import type { RunState } from "../engines/types.js";

const WS_OPEN_STATE = 1;
const DEFAULT_POLL_INTERVAL_MS = 1500;

export interface StreamSocket {
  readonly readyState?: number;
  send(data: string): void;
  close(code?: number, reason?: string): void;
  on(event: "message", listener: (data: unknown) => void): unknown;
  on(event: "close", listener: () => void): unknown;
  on(event: "error", listener: (err: unknown) => void): unknown;
}

export interface StreamHubOptions {
  readonly protocolVersion: string;
  readonly hostMode: HostMode;
  readonly brainDir: string;
  readonly liveEngine?: LiveAgy2Engine | undefined;
  readonly acpEngine?: AcpEngine | undefined;
  readonly pollIntervalMs?: number | undefined;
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

const clientPingSchema = z
  .object({
    type: z.literal("ping"),
    ts: z.number().int(),
  })
  .strict();

const clientFrameSchema = z.discriminatedUnion("type", [
  clientSubscribeSchema,
  clientUnsubscribeSchema,
  clientPingSchema,
]);

type ServerFrame =
  | {
      type: "hello";
      protocolVersion: string;
      hostMode: HostMode;
      serverTime: string;
    }
  | {
      type: "pong";
      ts: number;
    }
  | {
      type: "transcript.step";
      seq: number;
      conversationId: string;
      step: TranscriptStep;
    }
  | {
      type: "conversation.state";
      seq: number;
      conversationId: string;
      runState: RunState;
      title: string | null;
      awaitingDesktopInput: boolean;
      updatedAt: string;
    }
  | {
      type: "acp.delta";
      seq: number;
      conversationId: string;
      channel: "text" | "thinking";
      delta: string;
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
    }
  | {
      type: "error";
      code: string;
      message: string;
      conversationId?: string | null;
    };

interface SubscriptionState {
  readonly conversationId: string;
  watcher: TranscriptWatcher | null;
  stateTimer: NodeJS.Timeout | null;
  statePollInFlight: boolean;
  lastStateKey: string | null;
  latestStep: TranscriptStep | null;
  stopped: boolean;
}

interface ConnectionState {
  readonly socket: StreamSocket;
  readonly subscriptions: Map<string, SubscriptionState>;
  seq: number;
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
      raw.map((chunk) => (Buffer.isBuffer(chunk) ? chunk : Buffer.from(String(chunk)))),
    ).toString("utf8");
  }
  if (raw !== null && raw !== undefined && typeof (raw as { toString?: unknown }).toString === "function") {
    return String(raw);
  }
  return "";
}

/**
 * Manages cursor-resumable WebSocket subscriptions over transcript.jsonl and LiveAgy2 conversation state.
 */
export class StreamHub {
  private readonly protocolVersion: string;
  private readonly hostMode: HostMode;
  private readonly brainDir: string;
  private readonly liveEngine: LiveAgy2Engine | undefined;
  private readonly acpEngine: AcpEngine | undefined;
  private readonly pollIntervalMs: number;
  private readonly connections = new Set<ConnectionState>();
  private unsubscribeAcp: (() => void) | null = null;

  public constructor(options: StreamHubOptions) {
    this.protocolVersion = options.protocolVersion;
    this.hostMode = options.hostMode;
    this.brainDir = options.brainDir;
    this.liveEngine = options.liveEngine;
    this.acpEngine = options.acpEngine;
    this.pollIntervalMs = options.pollIntervalMs ?? DEFAULT_POLL_INTERVAL_MS;
    if (this.acpEngine) {
      this.unsubscribeAcp = this.acpEngine.onEvent((event) => {
        this.broadcastAcpEvent(event);
      });
    }
  }

  public attach(socket: StreamSocket): void {
    const conn: ConnectionState = {
      socket,
      subscriptions: new Map(),
      seq: 0,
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
      void this.handleMessage(conn, raw);
    });

    socket.on("close", () => {
      this.teardownConnection(conn);
    });

    socket.on("error", () => {
      this.teardownConnection(conn);
    });
  }

  public closeAll(): void {
    this.unsubscribeAcp?.();
    this.unsubscribeAcp = null;
    for (const conn of Array.from(this.connections)) {
      this.teardownConnection(conn);
      try {
        if (conn.socket.readyState === undefined || conn.socket.readyState === WS_OPEN_STATE) {
          conn.socket.close(1001, "SERVER_SHUTDOWN");
        }
      } catch {
        // Ignore socket close errors during shutdown
      }
    }
  }

  private nextSeq(conn: ConnectionState): number {
    conn.seq += 1;
    return conn.seq;
  }

  private sendFrame(conn: ConnectionState, frame: ServerFrame): void {
    if (conn.closed) {
      return;
    }
    if (conn.socket.readyState !== undefined && conn.socket.readyState !== WS_OPEN_STATE) {
      return;
    }
    try {
      conn.socket.send(JSON.stringify(frame));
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
      this.sendFrame(conn, { type: "pong", ts: frame.ts });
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
      this.stopSubscription(conn, frame.conversationId);
      return;
    }

    await this.startSubscription(
      conn,
      frame.conversationId,
      frame.lastSeq,
      frame.lastStepIndex,
    );
  }

  private async startSubscription(
    conn: ConnectionState,
    conversationId: string,
    lastSeq: number | undefined,
    lastStepIndex: number | undefined,
  ): Promise<void> {
    this.stopSubscription(conn, conversationId);

    const sub: SubscriptionState = {
      conversationId,
      watcher: null,
      stateTimer: null,
      statePollInFlight: false,
      lastStateKey: null,
      latestStep: null,
      stopped: false,
    };
    conn.subscriptions.set(conversationId, sub);

    if (lastSeq !== undefined && lastSeq > conn.seq) {
      conn.seq = lastSeq;
    }

    const afterStepIndex = lastStepIndex ?? -1;

    if (this.acpEngine?.hasSession(conversationId)) {
      const replayed = this.acpEngine.getTranscript(conversationId, afterStepIndex);
      for (const step of replayed) {
        if (conn.closed || sub.stopped) {
          return;
        }
        sub.latestStep = step;
        this.sendFrame(conn, {
          type: "transcript.step",
          seq: this.nextSeq(conn),
          conversationId,
          step,
        });
      }
      const summary = this.acpEngine.getConversation(conversationId);
      if (summary && !conn.closed && !sub.stopped) {
        this.sendFrame(conn, {
          type: "conversation.state",
          seq: this.nextSeq(conn),
          conversationId,
          runState: summary.runState,
          title: summary.title,
          awaitingDesktopInput: false,
          updatedAt: summary.updatedAt,
        });
      }
      return;
    }

    let allSteps: TranscriptStep[];
    try {
      allSteps = await readTranscript(this.brainDir, conversationId);
    } catch (err) {
      if (!conn.closed && !sub.stopped) {
        this.sendFrame(conn, {
          type: "error",
          code: "TRANSCRIPT_READ_ERROR",
          message: err instanceof Error ? err.message : "Failed to read transcript.",
          conversationId,
        });
      }
      this.stopSubscription(conn, conversationId);
      return;
    }

    if (conn.closed || sub.stopped) {
      return;
    }

    sub.latestStep = allSteps[allSteps.length - 1] ?? null;

    const replayedSteps =
      afterStepIndex < 0
        ? allSteps
        : allSteps.filter((step) => step.stepIndex > afterStepIndex);

    for (const step of replayedSteps) {
      if (conn.closed || sub.stopped) {
        return;
      }
      if (!sub.latestStep || step.stepIndex >= sub.latestStep.stepIndex) {
        sub.latestStep = step;
      }
      this.sendFrame(conn, {
        type: "transcript.step",
        seq: this.nextSeq(conn),
        conversationId,
        step,
      });
    }

    const lastReplayed = replayedSteps[replayedSteps.length - 1];
    const watcherStartIndex = lastReplayed
      ? Math.max(afterStepIndex, lastReplayed.stepIndex)
      : afterStepIndex;

    const watcher = new TranscriptWatcher({
      brainDir: this.brainDir,
      conversationId,
      afterStepIndex: watcherStartIndex,
      pollIntervalMs: this.pollIntervalMs,
      onStep: (step) => {
        if (conn.closed || sub.stopped) {
          return;
        }
        if (!sub.latestStep || step.stepIndex >= sub.latestStep.stepIndex) {
          sub.latestStep = step;
        }
        this.sendFrame(conn, {
          type: "transcript.step",
          seq: this.nextSeq(conn),
          conversationId,
          step,
        });
      },
      onError: (err) => {
        if (conn.closed || sub.stopped) {
          return;
        }
        this.sendFrame(conn, {
          type: "error",
          code: "TRANSCRIPT_WATCH_ERROR",
          message: err instanceof Error ? err.message : "Failed to watch transcript.",
          conversationId,
        });
      },
    });

    sub.watcher = watcher;
    watcher.start();

    if (this.liveEngine?.isReady()) {
      const pollState = async () => {
        if (conn.closed || sub.stopped || sub.statePollInFlight || !this.liveEngine?.isReady()) {
          return;
        }
        sub.statePollInFlight = true;
        try {
          const summary = await this.liveEngine.getConversation(conversationId);
          if (conn.closed || sub.stopped) {
            return;
          }
          const awaitingDesktopInput = detectAwaitingDesktopInput(
            sub.latestStep ? [sub.latestStep] : [],
          );
          const stateKey = JSON.stringify([
            summary.runState,
            summary.title,
            awaitingDesktopInput,
          ]);
          if (stateKey !== sub.lastStateKey) {
            sub.lastStateKey = stateKey;
            this.sendFrame(conn, {
              type: "conversation.state",
              seq: this.nextSeq(conn),
              conversationId,
              runState: summary.runState,
              title: summary.title,
              awaitingDesktopInput,
              updatedAt: summary.updatedAt,
            });
          }
        } catch {
          // Ignore transient upstream polling errors so active transcript streaming continues
        } finally {
          sub.statePollInFlight = false;
        }
      };

      void pollState();
      sub.stateTimer = setInterval(() => {
        void pollState();
      }, this.pollIntervalMs);
    }
  }

  private stopSubscription(conn: ConnectionState, conversationId: string): void {
    const existing = conn.subscriptions.get(conversationId);
    if (!existing) {
      return;
    }
    existing.stopped = true;
    if (existing.stateTimer !== null) {
      clearInterval(existing.stateTimer);
      existing.stateTimer = null;
    }
    if (existing.watcher !== null) {
      existing.watcher.stop();
      existing.watcher = null;
    }
    conn.subscriptions.delete(conversationId);
  }

  private broadcastAcpEvent(event: AcpBridgeEvent): void {
    for (const conn of this.connections) {
      if (conn.closed) {
        continue;
      }
      const sub = conn.subscriptions.get(event.conversationId);
      if (!sub || sub.stopped) {
        continue;
      }
      const seq = this.nextSeq(conn);
      switch (event.type) {
        case "transcript.step":
          sub.latestStep = event.step;
          this.sendFrame(conn, {
            type: "transcript.step",
            seq,
            conversationId: event.conversationId,
            step: event.step,
          });
          break;
        case "conversation.state":
          this.sendFrame(conn, {
            type: "conversation.state",
            seq,
            conversationId: event.conversationId,
            runState: event.runState,
            title: event.title,
            awaitingDesktopInput: event.awaitingDesktopInput,
            updatedAt: event.updatedAt,
          });
          break;
        case "acp.delta":
          this.sendFrame(conn, {
            type: "acp.delta",
            seq,
            conversationId: event.conversationId,
            channel: event.channel,
            delta: event.delta,
          });
          break;
        case "acp.tool_call":
          this.sendFrame(conn, {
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
          this.sendFrame(conn, {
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
          this.sendFrame(conn, {
            type: "acp.elicitation_request",
            seq,
            conversationId: event.conversationId,
            requestId: event.requestId,
            questions: event.questions,
          });
          break;
      }
    }
  }

  private teardownConnection(conn: ConnectionState): void {
    if (conn.closed) {
      return;
    }
    conn.closed = true;
    for (const conversationId of Array.from(conn.subscriptions.keys())) {
      this.stopSubscription(conn, conversationId);
    }
    this.connections.delete(conn);
  }
}
