import crypto from "node:crypto";
import os from "node:os";
import path from "node:path";
import { promisify } from "node:util";
import { gzip } from "node:zlib";
import cors from "@fastify/cors";
import multipart from "@fastify/multipart";
import websocket from "@fastify/websocket";
import Fastify, { type FastifyInstance, type FastifyReply } from "fastify";
import QRCode from "qrcode";
import { z } from "zod";
import { PairingManager } from "./auth/pairing.js";
import type { BridgeConfig } from "./config.js";
import {
  AcpEngine,
  AcpNotFoundError,
  AcpRollbackUnavailableError,
  type AcpAttachmentInput,
} from "./engines/acp/index.js";
import { formatMessageWithAttachments } from "./engines/liveAgy2/agentApiRunner.js";
import {
  listConversationOverview,
  openArtifactStream,
  readSubagentDetail,
  type OverviewGitSummary,
} from "./engines/liveAgy2/artifactReader.js";
import {
  ConversationServiceError,
  redactSecret,
} from "./engines/liveAgy2/conversationClient.js";
import {
  AgentApiError,
  LiveAgy2Engine,
  LiveAgy2NotReadyError,
} from "./engines/liveAgy2/index.js";
import {
  assertSafeConversationId,
  buildAgentContentWithQuotes,
  normalizeQuoteInputs,
  openLiveConversationMedia,
  sliceTranscriptSteps,
  TranscriptStore,
} from "./engines/liveAgy2/transcriptReader.js";
import { AgyCliService } from "./services/agyCliService.js";
import {
  AkagiPulseService,
  toSnakeCaseTimer,
  type AkagiTimer,
} from "./services/akagiPulseService.js";
import {
  AkagiRoomNotFoundError,
  AkagiRoomsService,
  AkagiUnsupportedEngineError,
} from "./services/akagiRoomsService.js";
import {
  AutomationNotFoundError,
  AutomationProtectedError,
  listAutomations,
  setAutomationEnabled,
} from "./services/automationsService.js";
import {
  MessageQueueService,
  QueueItemNotFoundError,
} from "./services/messageQueueService.js";
import {
  listCrowdControlRuns,
  listPlugins,
} from "./services/pluginsService.js";
import { ProjectPrefsStore } from "./services/projectPrefsStore.js";
import {
  applyProjectPreferences,
  loadProjects,
} from "./services/projectRegistry.js";
import {
  UploadStore,
  UploadTooLargeError,
  UploadValidationError,
} from "./services/uploadStore.js";
import {
  getProjectDiff,
  getProjectDiffSummary,
  listProjectFiles,
  openProjectFileRaw,
  readProjectFile,
  resolveProjectRoot,
  WorkspaceNotFoundError,
  WorkspacePathError,
  type GitExecRunner,
} from "./services/workspaceService.js";
import { StreamHub } from "./ws/streamHub.js";

const gzipAsync = promisify(gzip);
const DEFAULT_MAX_UPLOAD_BYTES = 25 * 1024 * 1024;
const COMPRESS_THRESHOLD_BYTES = 1024;

const pairExchangeBodySchema = z.object({
  pin: z.string().regex(/^\d{6}$/),
  deviceName: z.string().trim().min(1).max(80),
  platform: z.literal("android").default("android"),
});

const deviceIdParamSchema = z.object({
  deviceId: z.string().trim().min(1),
});

const conversationIdParamSchema = z.object({
  conversationId: z.string().min(1),
});

const listConversationsQuerySchema = z.object({
  projectId: z.string().min(1).optional(),
  engine: z.enum(["live_agy2", "acp"]).optional(),
  includeArchived: z
    .union([z.boolean(), z.enum(["true", "false"])])
    .transform((val) => (typeof val === "boolean" ? val : val === "true"))
    .optional(),
  pageSize: z.coerce.number().int().min(1).max(100).optional(),
  pageToken: z.string().min(1).optional(),
});

const quoteInputSchema = z.object({
  preview: z.string().optional(),
  text: z.string().min(1),
});

const permissionModeSchema = z.enum(["request_review", "auto", "turbo"]);

const createConversationBodySchema = z.object({
  engine: z.enum(["live_agy2", "acp"]).optional(),
  projectId: z.string().min(1).optional(),
  title: z.string().min(1).optional(),
  model: z.string().min(1).optional(),
  effort: z.enum(["low", "medium", "high", "xhigh", "max"]).optional(),
  permissionMode: permissionModeSchema.optional(),
  prompt: z.string().optional(),
  attachmentIds: z.array(z.string().min(1)).optional(),
  quotes: z.array(quoteInputSchema).optional(),
});

const updateConversationBodySchema = z.object({
  title: z.string().optional(),
  pinned: z.boolean().optional(),
  starred: z.boolean().optional(),
  archived: z.boolean().optional(),
});

const transcriptQuerySchema = z.object({
  afterStepIndex: z.coerce.number().int().min(-1).default(-1),
  beforeStepIndex: z.coerce.number().int().min(0).optional(),
  limit: z.coerce.number().int().min(1).max(500).optional(),
});

const sendMessageBodySchema = z.object({
  content: z.string().refine((val) => val.trim().length > 0, {
    message: "Message content must not be empty.",
  }),
  model: z.string().min(1).optional(),
  effort: z.enum(["low", "medium", "high", "xhigh", "max"]).optional(),
  attachmentIds: z.array(z.string().min(1)).optional(),
  deliveryMode: z.enum(["immediate", "queue", "delayed"]).optional(),
  delaySeconds: z.coerce.number().int().min(5).max(86_400).optional(),
  quotes: z.array(quoteInputSchema).optional(),
});

const updateQueueItemBodySchema = z.object({
  content: z.string().refine((val) => val.trim().length > 0, {
    message: "Message content must not be empty.",
  }),
});

const setPermissionModeBodySchema = z.object({
  permissionMode: permissionModeSchema,
});

const rollbackBodySchema = z.object({
  targetStepIndex: z.coerce.number().int().min(0),
});

const artifactContentQuerySchema = z.object({
  path: z.string().min(1),
});

const permissionDecisionBodySchema = z.object({
  decision: z.enum(["allow_once", "allow_always", "deny"]),
});

const elicitationAnswerBodySchema = z.object({
  answers: z.record(z.unknown()),
});

const automationToggleBodySchema = z.object({
  enabled: z.boolean(),
});

const updateProjectBodySchema = z.object({
  pinned: z.boolean().optional(),
  starred: z.boolean().optional(),
});

const listModelsQuerySchema = z.object({
  refresh: z
    .union([z.boolean(), z.enum(["true", "false", "1", "0"])])
    .transform((val) =>
      typeof val === "boolean" ? val : val === "true" || val === "1",
    )
    .optional(),
});

const workspaceFilesQuerySchema = z.object({
  path: z.string().default(""),
});

const workspaceFileContentQuerySchema = z.object({
  path: z.string().min(1),
});

const akagiTimerCamelSchema = z.object({
  id: z.string().min(1).max(120),
  kind: z.enum(["heartbeat", "alarm"]),
  roomId: z.string().min(1).max(200),
  fireAt: z.string().min(1),
  prompt: z.string().min(1),
  label: z.string().default(""),
  onLate: z.enum(["deliver", "skip"]).default("deliver"),
  maxLateMinutes: z.number().int().min(0).nullable().optional().default(null),
  status: z
    .enum(["pending", "delivered", "skipped", "cancelled", "interrupted"])
    .default("pending"),
  createdAt: z.string().min(1),
  deliveredAt: z.string().nullable().optional().default(null),
  resolvedAt: z.string().nullable().optional(),
  lateByMinutes: z.number().int().min(0).nullable().optional(),
  skipReason: z.string().nullable().optional(),
  interruptedReason: z.string().nullable().optional(),
  resetAt: z.string().nullable().optional(),
});

const akagiPulseTimerInputSchema = z
  .object({
    id: z.string().min(1).max(120),
    kind: z.enum(["heartbeat", "alarm"]),
    room_id: z.string().min(1).max(200).optional(),
    roomId: z.string().min(1).max(200).optional(),
    fire_at: z.string().min(1).optional(),
    fireAt: z.string().min(1).optional(),
    prompt: z.string().min(1),
    label: z.string().optional().default(""),
    on_late: z.enum(["deliver", "skip"]).optional(),
    onLate: z.enum(["deliver", "skip"]).optional(),
    max_late_minutes: z.number().int().min(0).nullable().optional(),
    maxLateMinutes: z.number().int().min(0).nullable().optional(),
    status: z
      .enum(["pending", "delivered", "skipped", "cancelled", "interrupted"])
      .optional()
      .default("pending"),
    created_at: z.string().min(1).optional(),
    createdAt: z.string().min(1).optional(),
    delivered_at: z.string().nullable().optional(),
    deliveredAt: z.string().nullable().optional(),
  })
  .superRefine((val, ctx) => {
    const roomId = val.room_id ?? val.roomId;
    const fireAt = val.fire_at ?? val.fireAt;
    const onLate = val.on_late ?? val.onLate ?? "deliver";
    const maxLate = val.max_late_minutes ?? val.maxLateMinutes ?? null;
    if (!roomId) {
      ctx.addIssue({ code: z.ZodIssueCode.custom, message: "room_id is required.", path: ["room_id"] });
    }
    if (!fireAt || Number.isNaN(Date.parse(fireAt))) {
      ctx.addIssue({ code: z.ZodIssueCode.custom, message: "Valid ISO fire_at is required.", path: ["fire_at"] });
    }
    if (onLate === "skip" && (maxLate === null || maxLate < 0)) {
      ctx.addIssue({
        code: z.ZodIssueCode.custom,
        message: "max_late_minutes >= 0 is required when on_late is 'skip'.",
        path: ["max_late_minutes"],
      });
    }
  });

const akagiPulseCommandSchema = z.discriminatedUnion("cmd", [
  z.object({
    cmd: z.literal("timer.set"),
    timer: akagiPulseTimerInputSchema,
  }),
  z.object({
    cmd: z.literal("timer.cancel"),
    id: z.string().min(1),
  }),
  z.object({
    cmd: z.literal("timer.move"),
    id: z.string().min(1),
    room_id: z.string().min(1).optional(),
    roomId: z.string().min(1).optional(),
  }),
  z.object({
    cmd: z.literal("timer.list"),
    status: z
      .enum(["pending", "delivered", "skipped", "cancelled", "interrupted"])
      .optional(),
  }),
]);

const akagiPulseAckBodySchema = z.object({
  ackedOpIds: z.array(z.string().min(1)).default([]),
  timers: z.array(akagiTimerCamelSchema),
});

const akagiTimersSyncBodySchema = z.object({
  timers: z.array(akagiTimerCamelSchema),
});

const akagiTimerDeliverBodySchema = z.object({
  timerId: z.string().min(1),
  kind: z.enum(["heartbeat", "alarm"]),
  roomId: z.string().min(1),
  fireAt: z.string().min(1),
  prompt: z.string().min(1),
  label: z.string().optional(),
  lateByMinutes: z.coerce.number().int().min(0).default(0),
  deliveryKey: z.string().min(1),
  manualRecover: z.boolean().optional().default(false),
  recoveryReason: z.string().nullable().optional(),
  clientClockOffsetMs: z.coerce.number().int().nullable().optional(),
  lateBySeconds: z.coerce.number().int().min(0).nullable().optional(),
  triggerSource: z
    .enum(["exact_alarm", "delayed_catchup", "reconnect", "manual"])
    .nullable()
    .optional(),
});

const akagiRoomRegisterBodySchema = z.object({
  id: z.string().min(1),
  name: z.string().min(1),
  purpose: z.string().optional(),
  tone: z.string().optional(),
});

const akagiRoomBriefBodySchema = z.object({
  room_id: z.string().min(1).optional(),
  roomId: z.string().min(1).optional(),
  room: z.string().min(1).optional(),
  text: z.string(),
});

const akagiRoomTailBodySchema = z.object({
  room_id: z.string().min(1).optional(),
  roomId: z.string().min(1).optional(),
  room: z.string().min(1).optional(),
  n: z.coerce.number().int().min(1).max(50).optional(),
});

const akagiRoomHopBodySchema = z.object({
  to: z.string().min(1).optional(),
  toRoomId: z.string().min(1).optional(),
  from: z.string().min(1).optional(),
  fromRoomId: z.string().min(1).optional(),
  n: z.coerce.number().int().min(1).max(50).optional(),
  dryRun: z.boolean().optional(),
});

const akagiSummonBodySchema = z
  .object({
    name: z.string().min(1).max(120).optional(),
    tailCount: z.coerce.number().int().min(1).max(50).optional(),
  })
  .optional();

function isLoopbackAddress(rawAddr: string | undefined): boolean {
  if (!rawAddr) {
    return false;
  }
  const addr = rawAddr.trim().toLowerCase();
  return (
    addr === "127.0.0.1" ||
    addr === "::1" ||
    addr === "::ffff:127.0.0.1" ||
    addr === "localhost"
  );
}

function timingSafeMatch(a: string, b: string): boolean {
  const bufA = Buffer.from(a, "utf8");
  const bufB = Buffer.from(b, "utf8");
  if (bufA.length !== bufB.length) {
    return false;
  }
  return crypto.timingSafeEqual(bufA, bufB);
}

function normalizePulseTimerInput(
  raw: z.infer<typeof akagiPulseTimerInputSchema>,
): AkagiTimer {
  const isHeartbeat = raw.kind === "heartbeat";
  const onLate = isHeartbeat ? "deliver" : (raw.on_late ?? raw.onLate ?? "deliver");
  return {
    id: isHeartbeat ? "heartbeat" : raw.id,
    kind: raw.kind,
    roomId: (raw.room_id ?? raw.roomId)!,
    fireAt: (raw.fire_at ?? raw.fireAt)!,
    prompt: raw.prompt,
    label: raw.label ?? "",
    onLate,
    maxLateMinutes: isHeartbeat
      ? null
      : (raw.max_late_minutes ?? raw.maxLateMinutes ?? null),
    status: raw.status ?? "pending",
    createdAt: raw.created_at ?? raw.createdAt ?? new Date().toISOString(),
    deliveredAt: raw.delivered_at ?? raw.deliveredAt ?? null,
  };
}

export interface ServerDeps {
  readonly pairing?: PairingManager | undefined;
  readonly projectPrefs?: ProjectPrefsStore | undefined;
  readonly liveEngine?: LiveAgy2Engine | undefined;
  readonly acpEngine?: AcpEngine | undefined;
  readonly uploadStore?: UploadStore | undefined;
  readonly agyCli?: AgyCliService | undefined;
  readonly akagiPulse?: AkagiPulseService | undefined;
  readonly akagiRooms?: AkagiRoomsService | undefined;
  readonly gitRunner?: GitExecRunner | undefined;
  readonly pollIntervalMs?: number | undefined;
}

export interface ServerContext {
  readonly app: FastifyInstance;
  readonly pairing: PairingManager;
  readonly projectPrefs: ProjectPrefsStore;
  readonly liveEngine: LiveAgy2Engine;
  readonly acpEngine: AcpEngine;
  readonly uploadStore: UploadStore;
  readonly agyCli: AgyCliService;
  readonly akagiPulse: AkagiPulseService;
  readonly akagiRooms: AkagiRoomsService;
  readonly streamHub: StreamHub;
}

function sendValidationError(
  reply: FastifyReply,
  code: string,
  error: z.ZodError,
) {
  return reply.code(400).send({
    error: code,
    message: "Request validation failed.",
    issues: error.flatten(),
  });
}

function parseSafeConversationId(rawId: unknown): string {
  const parsed = conversationIdParamSchema.parse({ conversationId: rawId });
  assertSafeConversationId(parsed.conversationId);
  return parsed.conversationId;
}

function isPathValidationMessage(message: string): boolean {
  return (
    message.startsWith("Invalid conversationId:") ||
    message.startsWith("Invalid artifact path:") ||
    message.startsWith("Forbidden artifact path:") ||
    message.startsWith("Artifact path escapes") ||
    message.startsWith("Artifact path is not a regular file:") ||
    message.startsWith("Invalid mediaId:") ||
    message.startsWith("Forbidden media path:") ||
    message.startsWith("Media entry is not a")
  );
}

export async function createServer(
  config: BridgeConfig,
  deps: ServerDeps = {},
): Promise<ServerContext> {
  const app = Fastify({
    logger: {
      level: config.logLevel,
    },
  });

  await app.register(cors, { origin: true });
  await app.register(multipart, {
    limits: {
      fileSize: DEFAULT_MAX_UPLOAD_BYTES,
      files: 5,
    },
  });
  await app.register(websocket, {
    options: {
      perMessageDeflate: {
        threshold: COMPRESS_THRESHOLD_BYTES,
      },
    },
  });

  // Lightweight built-in gzip compression for REST JSON/text responses >= 1 KB (zero extra deps)
  app.addHook("onSend", async (request, reply, payload) => {
    const acceptEncoding = request.headers["accept-encoding"];
    if (
      typeof acceptEncoding !== "string" ||
      !acceptEncoding.includes("gzip") ||
      reply.getHeader("content-encoding")
    ) {
      return payload;
    }
    const contentType = String(reply.getHeader("content-type") ?? "").toLowerCase();
    const isCompressible =
      contentType.includes("application/json") ||
      contentType.includes("text/") ||
      contentType.includes("svg+xml");
    if (!isCompressible) {
      return payload;
    }

    let rawBuffer: Buffer | null = null;
    if (typeof payload === "string") {
      if (Buffer.byteLength(payload, "utf8") < COMPRESS_THRESHOLD_BYTES) {
        return payload;
      }
      rawBuffer = Buffer.from(payload, "utf8");
    } else if (Buffer.isBuffer(payload)) {
      if (payload.byteLength < COMPRESS_THRESHOLD_BYTES) {
        return payload;
      }
      rawBuffer = payload;
    }

    if (!rawBuffer) {
      return payload;
    }

    const compressed = await gzipAsync(rawBuffer, { level: 1 });
    reply.header("Content-Encoding", "gzip");
    reply.header("Vary", "Accept-Encoding");
    reply.removeHeader("Content-Length");
    return compressed;
  });

  const pairing =
    deps.pairing ??
    new PairingManager({
      storageFilePath: path.join(config.dataDir, "devices.json"),
    });
  const projectPrefs =
    deps.projectPrefs ??
    new ProjectPrefsStore({
      storageFilePath: path.join(config.dataDir, "project-prefs.json"),
    });
  const transcriptStore = new TranscriptStore();
  const liveEngine = deps.liveEngine ?? new LiveAgy2Engine(config);
  const acpEngine =
    deps.acpEngine ??
    new AcpEngine({
      projectsDir: config.projectsDir,
      extraAllowedCwds: [config.akagiHomeDir],
      idleTimeoutMs: config.acpIdleTimeoutMs,
      storageFilePath: path.join(config.dataDir, "acp-sessions.json"),
      cliBrainDir: config.antigravityCliBrainDir,
      transcriptStore,
    });
  await acpEngine.load();
  const uploadStore =
    deps.uploadStore ?? new UploadStore({ uploadsDir: config.uploadsDir });
  const agyCli =
    deps.agyCli ?? new AgyCliService({ swrMaxStaleMs: 5 * 60_000 });
  const messageQueue = new MessageQueueService({
    storageFilePath: path.join(config.dataDir, "message-queue.json"),
  });
  const akagiPulse =
    deps.akagiPulse ??
    new AkagiPulseService({
      dataDir: config.dataDir,
      akagiHomeDir: config.akagiHomeDir,
      acpEngine,
      agyCli,
    });
  await akagiPulse.load();
  const akagiRooms =
    deps.akagiRooms ??
    new AkagiRoomsService({
      akagiHomeDir: config.akagiHomeDir,
      cliBrainDir: config.antigravityCliBrainDir,
      acpEngine,
      pulseService: akagiPulse,
      messageQueue,
    });
  akagiPulse.setRoomHooks({
    getFallbackRoomId: () => akagiRooms.getCurrentRoomId(),
    getRoomDisplayName: (roomId) => akagiRooms.getRoomDisplayName(roomId),
    onRoomTouched: (roomId) => akagiRooms.touchRoomActive(roomId),
  });
  const streamHub = new StreamHub({
    protocolVersion: config.protocolVersion,
    hostMode: config.hostMode,
    brainDir: config.antigravityBrainDir,
    projectsDir: config.projectsDir,
    projectPrefs,
    liveEngine,
    acpEngine,
    agyCli,
    messageQueue,
    akagiPulse,
    akagiRooms,
    transcriptStore,
    pollIntervalMs: deps.pollIntervalMs,
  });
  akagiPulse.setPhoneConnectedProvider(() => streamHub.hasConnectedGlobalClient());
  liveEngine.setHasActiveClientsProvider(() => streamHub.hasAnyConnectedClient());

  const dispatchConversationMessage = async (payload: {
    readonly conversationId: string;
    readonly content: string;
    readonly model?: string | undefined;
    readonly effort?: string | undefined;
    readonly attachments?: readonly AcpAttachmentInput[] | undefined;
    readonly quotes?: readonly import("./engines/types.js").StepQuote[] | undefined;
  }): Promise<void> => {
    if (acpEngine.hasSession(payload.conversationId)) {
      await acpEngine.sendMessage({
        conversationId: payload.conversationId,
        content: payload.content,
        model: payload.model,
        effort: payload.effort,
        attachments: payload.attachments,
        quotes: payload.quotes,
      });
      return;
    }

    const attachmentPaths = (payload.attachments ?? []).map((a) => a.localPath);
    const liveContent =
      payload.quotes && payload.quotes.length > 0
        ? buildAgentContentWithQuotes(payload.content, payload.quotes)
        : payload.content;
    await liveEngine.sendMessage({
      conversationId: payload.conversationId,
      content: liveContent,
      model: payload.model,
      attachmentPaths:
        attachmentPaths.length > 0 ? attachmentPaths : undefined,
    });
    streamHub.notifyLiveMessageDispatched(payload.conversationId);
  };

  messageQueue.setDispatcher(dispatchConversationMessage);
  await messageQueue.load();
  const unsubscribeAcpReady = acpEngine.onSessionReady((conversationId) => {
    messageQueue.onConversationReady(conversationId);
  });

  uploadStore.startPeriodicCleanup();

  const redact = (text: string): string =>
    redactSecret(text, config.antigravityCsrfToken ?? "");

  app.addHook("onClose", async () => {
    unsubscribeAcpReady();
    akagiPulse.close();
    messageQueue.close();
    uploadStore.stopPeriodicCleanup();
    liveEngine.stopBackgroundSync();
    streamHub.closeAll();
    acpEngine.close();
    await Promise.all([
      liveEngine.flushCache().catch(() => undefined),
      acpEngine.flush().catch(() => undefined),
      akagiPulse.flush().catch(() => undefined),
      messageQueue.flush().catch(() => undefined),
      pairing.flush().catch(() => undefined),
      projectPrefs.flush().catch(() => undefined),
    ]);
  });

  app.setErrorHandler((error, request, reply) => {
    if (
      error instanceof AcpNotFoundError ||
      error instanceof AkagiRoomNotFoundError ||
      error instanceof AutomationNotFoundError ||
      error instanceof WorkspaceNotFoundError ||
      error instanceof QueueItemNotFoundError
    ) {
      return reply.code(404).send({
        error: "NOT_FOUND",
        message: redact(error.message),
      });
    }

    if (error instanceof AkagiUnsupportedEngineError) {
      return reply.code(409).send({
        error: "UNSUPPORTED_BY_ENGINE",
        message: redact(error.message),
      });
    }

    if (error instanceof AcpRollbackUnavailableError) {
      return reply.code(409).send({
        error: "ROLLBACK_UNAVAILABLE",
        message: redact(error.message),
      });
    }

    if (error instanceof AutomationProtectedError) {
      return reply.code(409).send({
        error: "SELF_SIDECAR_PROTECTED",
        message: redact(error.message),
      });
    }

    if (error instanceof WorkspacePathError) {
      return reply.code(400).send({
        error: "INVALID_WORKSPACE_PATH",
        message: redact(error.message),
      });
    }

    if (error instanceof LiveAgy2NotReadyError) {
      return reply.code(503).send({
        error: "LIVE_AGY2_NOT_READY",
        message: redact(error.message),
      });
    }

    if (error instanceof ConversationServiceError) {
      if (error.statusCode === 404 || error.code === "not_found") {
        return reply.code(404).send({
          error: "NOT_FOUND",
          message: redact(error.message),
        });
      }
      if (error.statusCode === 400 || error.code === "invalid_argument") {
        return reply.code(400).send({
          error: "BAD_REQUEST",
          message: redact(error.message),
        });
      }
      const status =
        error.statusCode && error.statusCode >= 400 && error.statusCode < 600
          ? error.statusCode
          : 502;
      return reply.code(status).send({
        error: "CONVERSATION_SERVICE_ERROR",
        message: redact(error.message),
      });
    }

    if (error instanceof AgentApiError) {
      return reply.code(502).send({
        error: "AGENT_API_ERROR",
        message: redact(error.message),
      });
    }

    if (error instanceof UploadValidationError) {
      return reply.code(400).send({
        error: "INVALID_UPLOAD",
        message: redact(error.message),
      });
    }

    const errorMessage = error instanceof Error ? error.message : String(error);
    const errObj = (error && typeof error === "object" ? error : {}) as {
      code?: unknown;
      statusCode?: unknown;
      message?: unknown;
    };

    if (
      error instanceof UploadTooLargeError ||
      errObj.code === "FST_REQ_FILE_TOO_LARGE" ||
      errObj.statusCode === 413
    ) {
      return reply.code(413).send({
        error: "UPLOAD_TOO_LARGE",
        message: redact(errorMessage),
      });
    }

    if (error instanceof z.ZodError) {
      return sendValidationError(reply, "VALIDATION_ERROR", error);
    }

    if (errObj.code === "ENOENT") {
      return reply.code(404).send({
        error: "NOT_FOUND",
        message: "Requested resource was not found.",
      });
    }

    if (isPathValidationMessage(errorMessage)) {
      return reply.code(400).send({
        error: "INVALID_PATH",
        message: redact(errorMessage),
      });
    }

    const rawStatus =
      typeof errObj.statusCode === "number" ? errObj.statusCode : 500;
    const status = rawStatus >= 400 && rawStatus < 600 ? rawStatus : 500;
    if (status >= 500) {
      request.log.error(
        { err: error, url: request.url, method: request.method },
        "Unhandled 5xx bridge error",
      );
    }
    return reply.code(status).send({
      error: status >= 500 ? "INTERNAL_ERROR" : "BAD_REQUEST",
      message:
        status >= 500
          ? "Internal bridge error."
          : redact(errorMessage || "Bad request."),
    });
  });

  app.get("/health", async () => {
    const nowMs = Date.now();
    return {
      status: "ok",
      service: "@pocket-agy/bridge",
      version: config.version,
      protocolVersion: config.protocolVersion,
      hostMode: config.hostMode,
      defaultEngine: config.defaultEngine,
      serverTime: new Date(nowMs).toISOString(),
      serverEpochMs: nowMs,
      engines: {
        liveAgy2Ready: liveEngine.isReady(),
        acpReady: acpEngine.isReady(),
      },
    };
  });

  app.get("/pair", async (_request, reply) => {
    const challenge = pairing.getOrCreateChallenge();
    const baseUrl =
      config.publicUrl ?? `http://${config.advertiseHost}:${config.port}`;
    const pairingUri = pairing.buildPairingUri(baseUrl, challenge);
    const qrDataUrl = await QRCode.toDataURL(pairingUri, {
      margin: 2,
      width: 280,
      color: { dark: "#F1F3F6", light: "#15171C" },
    });

    const html = `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>Pocket Agy — Pair Android Device</title>
  <style>
    body { margin: 0; min-height: 100vh; display: grid; place-items: center; background: #0D0E11; color: #F1F3F6; font-family: system-ui, -apple-system, sans-serif; }
    .card { background: #15171C; border: 1px solid #262A34; border-radius: 20px; padding: 32px; width: min(380px, 90vw); text-align: center; }
    h1 { font-size: 20px; margin: 0 0 8px; }
    p { color: #9BA3B0; font-size: 14px; margin: 0 0 20px; }
    img { border-radius: 14px; border: 1px solid #262A34; }
    .pin { font-size: 32px; letter-spacing: 8px; font-weight: 700; margin: 20px 0 8px; font-variant-numeric: tabular-nums; color: #7C9BFF; }
    .meta { font-size: 12px; color: #9BA3B0; }
  </style>
</head>
<body>
  <main class="card">
    <h1>Pair Pocket Agy</h1>
    <p>Scan with Pocket Agy on Android or enter the single-use PIN below.</p>
    <img src="${qrDataUrl}" alt="Pocket Agy Pairing QR Code" width="240" height="240" />
    <div class="pin">${challenge.pin}</div>
    <div class="meta">Host: ${baseUrl} &middot; Mode: ${config.hostMode}</div>
  </main>
</body>
</html>`;

    return reply.type("text/html; charset=utf-8").send(html);
  });

  app.post("/api/v1/pair/exchange", async (request, reply) => {
    const parsed = pairExchangeBodySchema.safeParse(request.body);
    if (!parsed.success) {
      return reply.code(400).send({
        error: "INVALID_PAIR_REQUEST",
        issues: parsed.error.flatten(),
      });
    }

    const result = await pairing.exchangePinAndPersist(
      parsed.data.pin,
      parsed.data.deviceName,
    );
    if (!result) {
      return reply.code(401).send({
        error: "INVALID_OR_EXPIRED_PIN",
        message: "Pairing PIN is invalid or expired. Reload /pair on your laptop.",
      });
    }

    return reply.code(200).send({
      deviceId: result.deviceId,
      accessToken: result.accessToken,
      hostName: os.hostname(),
      protocolVersion: config.protocolVersion,
    });
  });

  // Localhost-only Akagi agent endpoints (strict loopback + anti-CSRF + optional shared token)
  app.register(async (localAkagi) => {
    localAkagi.addHook("preHandler", async (request, reply) => {
      const remoteAddr = request.socket?.remoteAddress ?? request.ip;
      if (!isLoopbackAddress(remoteAddr)) {
        return reply.code(403).send({
          error: "LOCALHOST_ONLY",
          message: "This endpoint accepts requests from loopback (127.0.0.1 / ::1) only.",
        });
      }
      if (
        request.headers.origin !== undefined ||
        request.headers["sec-fetch-site"] !== undefined ||
        request.headers["sec-fetch-mode"] !== undefined
      ) {
        return reply.code(403).send({
          error: "BROWSER_ORIGIN_FORBIDDEN",
          message: "Browser cross-origin requests are not allowed on localhost agent endpoints.",
        });
      }
      if (config.localPulseToken) {
        const authHeader = request.headers.authorization;
        const xToken = request.headers["x-pocket-agy-local-token"];
        const supplied =
          typeof authHeader === "string" && authHeader.startsWith("Bearer ")
            ? authHeader.slice("Bearer ".length).trim()
            : typeof xToken === "string"
              ? xToken.trim()
              : "";
        if (!supplied || !timingSafeMatch(supplied, config.localPulseToken)) {
          return reply.code(403).send({
            error: "INVALID_LOCAL_TOKEN",
            message: "Valid POCKET_AGY_LOCAL_TOKEN is required.",
          });
        }
      }
    });

    localAkagi.post("/akagi/pulse", async (request, reply) => {
      const parsed = akagiPulseCommandSchema.safeParse(request.body);
      if (!parsed.success) {
        return sendValidationError(reply, "INVALID_PULSE_COMMAND", parsed.error);
      }

      const body = parsed.data;
      if (body.cmd === "timer.list") {
        const res = await akagiPulse.listTimers(body.status);
        return reply.code(200).send({
          ok: res.ok,
          queued: false,
          phoneConnected: res.phoneConnected,
          stale: res.stale ?? false,
          timers: res.timers.map(toSnakeCaseTimer),
        });
      }

      if (body.cmd === "timer.set") {
        const timer = normalizePulseTimerInput(body.timer);
        const res = await akagiPulse.enqueueMutation({ cmd: "timer.set", timer });
        return reply.code(res.queued ? 202 : 200).send({
          ok: res.ok,
          queued: res.queued,
          phoneConnected: res.phoneConnected,
          ...(res.opId ? { opId: res.opId } : {}),
          timers: res.timers.map(toSnakeCaseTimer),
        });
      }

      if (body.cmd === "timer.cancel") {
        const res = await akagiPulse.enqueueMutation({
          cmd: "timer.cancel",
          id: body.id,
        });
        return reply.code(res.queued ? 202 : 200).send({
          ok: res.ok,
          queued: res.queued,
          phoneConnected: res.phoneConnected,
          ...(res.opId ? { opId: res.opId } : {}),
          timers: res.timers.map(toSnakeCaseTimer),
        });
      }

      const moveRoomId = body.room_id ?? body.roomId;
      if (!moveRoomId) {
        return reply.code(400).send({
          error: "INVALID_PULSE_COMMAND",
          message: "timer.move requires room_id.",
        });
      }
      const res = await akagiPulse.enqueueMutation({
        cmd: "timer.move",
        id: body.id,
        roomId: moveRoomId,
      });
      return reply.code(res.queued ? 202 : 200).send({
        ok: res.ok,
        queued: res.queued,
        phoneConnected: res.phoneConnected,
        ...(res.opId ? { opId: res.opId } : {}),
        timers: res.timers.map(toSnakeCaseTimer),
      });
    });

    localAkagi.get("/akagi/rooms", async () => {
      const [raw, snapshot] = await Promise.all([
        akagiRooms.readRawFile(),
        akagiRooms.getSnapshot(),
      ]);
      return {
        ...raw,
        next_heartbeat_fire_at: snapshot.nextHeartbeatFireAt,
        snapshot,
      };
    });

    localAkagi.post("/akagi/rooms/register", async (request, reply) => {
      const parsed = akagiRoomRegisterBodySchema.safeParse(request.body);
      if (!parsed.success) {
        return sendValidationError(reply, "INVALID_ROOM_REGISTER", parsed.error);
      }
      const snapshot = await akagiRooms.registerRoom(parsed.data);
      return reply.code(200).send({ ok: true, snapshot });
    });

    localAkagi.post("/akagi/rooms/brief", async (request, reply) => {
      const parsed = akagiRoomBriefBodySchema.safeParse(request.body);
      if (!parsed.success) {
        return sendValidationError(reply, "INVALID_ROOM_BRIEF", parsed.error);
      }
      const roomId = parsed.data.room_id ?? parsed.data.roomId ?? parsed.data.room;
      if (!roomId) {
        return reply.code(400).send({
          error: "INVALID_ROOM_BRIEF",
          message: "room_id is required.",
        });
      }
      const snapshot = await akagiRooms.updateBrief({
        roomId,
        text: parsed.data.text,
      });
      return reply.code(200).send({ ok: true, snapshot });
    });

    localAkagi.post("/akagi/rooms/tail", async (request, reply) => {
      const parsed = akagiRoomTailBodySchema.safeParse(request.body);
      if (!parsed.success) {
        return sendValidationError(reply, "INVALID_ROOM_TAIL", parsed.error);
      }
      const roomId = parsed.data.room_id ?? parsed.data.roomId ?? parsed.data.room;
      if (!roomId) {
        return reply.code(400).send({
          error: "INVALID_ROOM_TAIL",
          message: "room_id is required.",
        });
      }
      const result = await akagiRooms.writeTail(roomId, parsed.data.n);
      return reply.code(200).send({ ok: true, ...result });
    });

    localAkagi.post("/akagi/rooms/hop", async (request, reply) => {
      const parsed = akagiRoomHopBodySchema.safeParse(request.body);
      if (!parsed.success) {
        return sendValidationError(reply, "INVALID_ROOM_HOP", parsed.error);
      }
      const toRoomId = parsed.data.to ?? parsed.data.toRoomId;
      if (!toRoomId) {
        return reply.code(400).send({
          error: "INVALID_ROOM_HOP",
          message: "'to' room id is required.",
        });
      }
      const result = await akagiRooms.hop({
        toRoomId,
        fromRoomId: parsed.data.from ?? parsed.data.fromRoomId,
        tailCount: parsed.data.n,
        dryRun: parsed.data.dryRun,
      });
      return reply.code(200).send(result);
    });
  });

  app.register(async (authed) => {
    authed.addHook("preHandler", async (request, reply) => {
      const device = pairing.verifyBearerToken(request.headers.authorization);
      if (!device) {
        return reply.code(401).send({
          error: "UNAUTHORIZED",
          message: "Valid Bearer token required.",
        });
      }
    });

    authed.get("/api/v1/status", async () => {
      const agyVersion = await agyCli.getAgyVersion().catch(() => null);
      return {
        hostName: os.hostname(),
        advertiseHost: config.advertiseHost,
        port: config.port,
        hostMode: config.hostMode,
        defaultEngine: config.defaultEngine,
        agyVersion,
        engines: {
          liveAgy2Ready: liveEngine.isReady(),
          acpReady: acpEngine.isReady(),
        },
      };
    });

    authed.get("/api/v1/devices", async () => ({
      devices: pairing.listDevices(),
    }));

    authed.delete("/api/v1/devices/:deviceId", async (request, reply) => {
      const parsed = deviceIdParamSchema.safeParse(request.params);
      if (!parsed.success) {
        return sendValidationError(reply, "INVALID_DEVICE_ID", parsed.error);
      }

      const revoked = await pairing.revokeDevice(parsed.data.deviceId);
      if (!revoked) {
        return reply.code(404).send({
          error: "DEVICE_NOT_FOUND",
          message: "Paired device was not found.",
        });
      }

      streamHub.disconnectDevice(parsed.data.deviceId);
      return reply.code(204).send();
    });

    authed.get("/api/v1/projects", async () => {
      await projectPrefs.load();
      const rawProjects = await loadProjects(config.projectsDir);
      const projects = applyProjectPreferences(rawProjects, projectPrefs);
      return { projects };
    });

    authed.patch("/api/v1/projects/:projectId", async (request, reply) => {
      const { projectId } = request.params as { projectId: string };
      const parsed = updateProjectBodySchema.safeParse(request.body);
      if (!parsed.success) {
        return sendValidationError(reply, "INVALID_PROJECT_UPDATE", parsed.error);
      }
      await projectPrefs.load();
      const rawProjects = await loadProjects(config.projectsDir);
      const target = rawProjects.find((item) => item.id === projectId);
      if (!target) {
        return reply.code(404).send({
          error: "PROJECT_NOT_FOUND",
          message: `Project '${projectId}' was not found.`,
        });
      }

      await projectPrefs.update(projectId, parsed.data);
      const updatedProjects = applyProjectPreferences(rawProjects, projectPrefs);
      streamHub.broadcastProjects(updatedProjects);
      const updatedItem = updatedProjects.find((item) => item.id === projectId)!;
      return reply.code(200).send(updatedItem);
    });

    authed.get("/api/v1/projects/:projectId/files", async (request, reply) => {
      const { projectId } = request.params as { projectId: string };
      const parsed = workspaceFilesQuerySchema.safeParse(request.query);
      if (!parsed.success) {
        return sendValidationError(reply, "INVALID_FILES_QUERY", parsed.error);
      }
      const root = await resolveProjectRoot(config.projectsDir, projectId);
      const entries = await listProjectFiles(root, parsed.data.path);
      return {
        projectId,
        path: parsed.data.path,
        entries,
      };
    });

    authed.get("/api/v1/projects/:projectId/files/content", async (request, reply) => {
      const { projectId } = request.params as { projectId: string };
      const parsed = workspaceFileContentQuerySchema.safeParse(request.query);
      if (!parsed.success) {
        return sendValidationError(reply, "INVALID_FILE_QUERY", parsed.error);
      }
      const root = await resolveProjectRoot(config.projectsDir, projectId);
      return readProjectFile(root, parsed.data.path);
    });

    authed.get("/api/v1/projects/:projectId/files/raw", async (request, reply) => {
      const { projectId } = request.params as { projectId: string };
      const parsed = workspaceFileContentQuerySchema.safeParse(request.query);
      if (!parsed.success) {
        return sendValidationError(reply, "INVALID_FILE_QUERY", parsed.error);
      }
      const root = await resolveProjectRoot(config.projectsDir, projectId);
      const rawFile = await openProjectFileRaw(root, parsed.data.path);
      const ifNoneMatch = request.headers["if-none-match"];
      if (typeof ifNoneMatch === "string" && ifNoneMatch === rawFile.etag) {
        return reply.code(304).send();
      }
      reply.header("Content-Type", rawFile.mimeType);
      reply.header("Content-Length", String(rawFile.sizeBytes));
      reply.header("ETag", rawFile.etag);
      reply.header("Cache-Control", "private, max-age=120");
      return reply.send(rawFile.createReadStream());
    });

    authed.get("/api/v1/projects/:projectId/diff", async (request) => {
      const { projectId } = request.params as { projectId: string };
      const root = await resolveProjectRoot(config.projectsDir, projectId);
      return getProjectDiff(projectId, root, deps.gitRunner);
    });

    authed.get("/api/v1/automations", async () => {
      const automations = await listAutomations(
        config.sidecarsDir,
        config.globalConfigPath,
      );
      return { automations };
    });

    authed.patch("/api/v1/automations/:automationId", async (request, reply) => {
      const { automationId } = request.params as { automationId: string };
      const parsed = automationToggleBodySchema.safeParse(request.body);
      if (!parsed.success) {
        return sendValidationError(reply, "INVALID_AUTOMATION_BODY", parsed.error);
      }
      return setAutomationEnabled(
        config.sidecarsDir,
        config.globalConfigPath,
        automationId,
        parsed.data.enabled,
      );
    });

    authed.get("/api/v1/plugins", async () => {
      const plugins = await listPlugins(
        config.pluginsDir,
        config.globalConfigPath,
      );
      return { plugins };
    });

    authed.get("/api/v1/plugins/crowd-control/runs", async () => {
      const runs = await listCrowdControlRuns(config.projectsDir);
      return { runs };
    });

    authed.get("/api/v1/conversations", async (request, reply) => {
      const parsed = listConversationsQuerySchema.safeParse(request.query);
      if (!parsed.success) {
        return sendValidationError(reply, "INVALID_QUERY", parsed.error);
      }

      const query = parsed.data;
      const isUnfilteredFirstPage =
        !query.projectId &&
        !query.engine &&
        !query.includeArchived &&
        !query.pageToken;

      if (query.engine === "acp") {
        const acpOnly = await acpEngine.listConversations({
          projectId: query.projectId,
          includeArchived: query.includeArchived,
          pageSize: query.pageSize,
          pageToken: query.pageToken,
        });
        return {
          ...acpOnly,
          isCompleteSnapshot: false,
        };
      }

      if (query.engine === "live_agy2") {
        const liveOnly = await liveEngine.listConversations({
          projectId: query.projectId,
          includeArchived: query.includeArchived,
          pageSize: query.pageSize,
          pageToken: query.pageToken,
        });
        return {
          conversations: liveOnly.conversations,
          nextPageToken: liveOnly.nextPageToken,
          isCompleteSnapshot: false,
        };
      }

      const acpList = query.pageToken
        ? { conversations: [], nextPageToken: null }
        : await acpEngine.listConversations({
            projectId: query.projectId,
            includeArchived: query.includeArchived,
            pageSize: undefined,
          });

      if (
        !liveEngine.isReady() &&
        (acpList.conversations.length > 0 || config.defaultEngine === "acp")
      ) {
        const truncatedAcp =
          query.pageSize !== undefined &&
          acpList.conversations.length > query.pageSize;
        const boundedAcp = truncatedAcp
          ? acpList.conversations.slice(0, query.pageSize)
          : acpList.conversations;
        return {
          conversations: boundedAcp,
          nextPageToken: null,
          isCompleteSnapshot: isUnfilteredFirstPage && !truncatedAcp,
        };
      }

      const live = await liveEngine.listConversations({
        projectId: query.projectId,
        includeArchived: query.includeArchived,
        pageSize: query.pageSize,
        pageToken: query.pageToken,
      });

      const merged = [...acpList.conversations, ...live.conversations].sort(
        (a, b) => {
          if (a.pinned !== b.pinned) {
            return a.pinned ? -1 : 1;
          }
          return b.updatedAt.localeCompare(a.updatedAt);
        },
      );
      const truncatedMerged =
        query.pageSize !== undefined && merged.length > query.pageSize;
      const bounded = truncatedMerged ? merged.slice(0, query.pageSize) : merged;
      const isCompleteSnapshot =
        isUnfilteredFirstPage &&
        !truncatedMerged &&
        live.nextPageToken === null &&
        liveEngine.isCompleteActiveSnapshot();
      return {
        conversations: bounded,
        nextPageToken: live.nextPageToken,
        isCompleteSnapshot,
      };
    });

    authed.post("/api/v1/conversations", async (request, reply) => {
      const parsed = createConversationBodySchema.safeParse(request.body);
      if (!parsed.success) {
        return sendValidationError(
          reply,
          "INVALID_CONVERSATION_BODY",
          parsed.error,
        );
      }

      const body = parsed.data;
      const stagedAttachments: AcpAttachmentInput[] = [];
      for (const uploadId of body.attachmentIds ?? []) {
        const record = uploadStore.get(uploadId);
        if (!record) {
          return reply.code(400).send({
            error: "UNKNOWN_ATTACHMENT",
            message: `Staged attachment '${uploadId}' was not found.`,
          });
        }
        stagedAttachments.push({
          localPath: record.localPath,
          mimeType: record.mimeType,
          fileName: record.fileName,
        });
      }

      const requestedEngine = body.engine ?? config.defaultEngine;
      const effectiveEngine =
        requestedEngine === "live_agy2" &&
        config.defaultEngine === "acp" &&
        !liveEngine.isReady()
          ? "acp"
          : requestedEngine;

      const normalizedQuotes = normalizeQuoteInputs(body.quotes);
      if (effectiveEngine === "acp") {
        const created = await acpEngine.createConversation({
          projectId: body.projectId,
          title: body.title,
          model: body.model,
          effort: body.effort,
          permissionMode: body.permissionMode,
          prompt: body.prompt,
          attachments:
            stagedAttachments.length > 0 ? stagedAttachments : undefined,
          quotes: normalizedQuotes.length > 0 ? normalizedQuotes : undefined,
        });
        return reply.code(201).send(created);
      }

      let prompt = body.prompt;
      if (prompt && normalizedQuotes.length > 0) {
        prompt = buildAgentContentWithQuotes(prompt, normalizedQuotes);
      }
      if (stagedAttachments.length > 0) {
        const attachmentPaths = stagedAttachments.map((a) => a.localPath);
        prompt =
          prompt && prompt.trim().length > 0
            ? formatMessageWithAttachments(prompt, attachmentPaths)
            : formatMessageWithAttachments(
                "Attached files for context:",
                attachmentPaths,
              );
      }

      const created = await liveEngine.createConversation({
        projectId: body.projectId,
        title: body.title,
        model: body.model,
        prompt,
      });
      return reply.code(201).send(created);
    });

    authed.get("/api/v1/conversations/:conversationId", async (request) => {
      const { conversationId } = request.params as { conversationId: string };
      const safeId = parseSafeConversationId(conversationId);
      const acpSession = acpEngine.getConversation(safeId);
      if (acpSession) {
        return acpSession;
      }
      return liveEngine.getConversation(safeId);
    });

    authed.patch(
      "/api/v1/conversations/:conversationId",
      async (request, reply) => {
        const { conversationId } = request.params as { conversationId: string };
        const safeId = parseSafeConversationId(conversationId);

        const parsed = updateConversationBodySchema.safeParse(request.body);
        if (!parsed.success) {
          return sendValidationError(
            reply,
            "INVALID_CONVERSATION_UPDATE",
            parsed.error,
          );
        }

        if (acpEngine.hasSession(safeId)) {
          const updated = acpEngine.updateConversation(safeId, parsed.data);
          if (parsed.data.title !== undefined) {
            await akagiRooms.syncRoomName(updated.id, updated.title).catch(() => undefined);
          }
          return updated;
        }
        return liveEngine.updateConversation(safeId, parsed.data);
      },
    );

    authed.delete(
      "/api/v1/conversations/:conversationId",
      async (request, reply) => {
        const { conversationId } = request.params as { conversationId: string };
        const safeId = parseSafeConversationId(conversationId);
        if (acpEngine.hasSession(safeId)) {
          await acpEngine.deleteConversation(safeId);
          return reply.code(204).send();
        }
        await liveEngine.deleteConversation(safeId);
        return reply.code(204).send();
      },
    );

    authed.get(
      "/api/v1/conversations/:conversationId/transcript",
      async (request, reply) => {
        const { conversationId } = request.params as { conversationId: string };
        const safeId = parseSafeConversationId(conversationId);

        const parsedQuery = transcriptQuerySchema.safeParse(request.query);
        if (!parsedQuery.success) {
          return sendValidationError(
            reply,
            "INVALID_TRANSCRIPT_QUERY",
            parsedQuery.error,
          );
        }

        if (acpEngine.hasSession(safeId)) {
          const allAcp = acpEngine.getTranscript(safeId);
          const paged = sliceTranscriptSteps(allAcp, {
            afterStepIndex: parsedQuery.data.afterStepIndex,
            beforeStepIndex: parsedQuery.data.beforeStepIndex,
            limit: parsedQuery.data.limit,
          });
          return {
            conversationId: safeId,
            steps: paged.steps,
            hasMore: paged.hasMore,
          };
        }

        const snapshot = await transcriptStore.readSnapshot(
          config.antigravityBrainDir,
          safeId,
          {
            afterStepIndex: parsedQuery.data.afterStepIndex,
            beforeStepIndex: parsedQuery.data.beforeStepIndex,
            limit: parsedQuery.data.limit,
          },
        );
        const ifNoneMatch = request.headers["if-none-match"];
        if (typeof ifNoneMatch === "string" && ifNoneMatch === snapshot.etag) {
          return reply.code(304).send();
        }
        reply.header("ETag", snapshot.etag);
        reply.header("Cache-Control", "private, no-cache");
        return {
          conversationId: safeId,
          steps: snapshot.steps,
          hasMore: snapshot.hasMore,
        };
      },
    );

    authed.post(
      "/api/v1/conversations/:conversationId/messages",
      async (request, reply) => {
        const { conversationId } = request.params as { conversationId: string };
        const safeId = parseSafeConversationId(conversationId);

        const parsed = sendMessageBodySchema.safeParse(request.body);
        if (!parsed.success) {
          return sendValidationError(
            reply,
            "INVALID_MESSAGE_BODY",
            parsed.error,
          );
        }

        const stagedAttachments: AcpAttachmentInput[] = [];
        for (const uploadId of parsed.data.attachmentIds ?? []) {
          const record = uploadStore.get(uploadId);
          if (!record) {
            return reply.code(400).send({
              error: "UNKNOWN_ATTACHMENT",
              message: `Staged attachment '${uploadId}' was not found.`,
            });
          }
          stagedAttachments.push({
            localPath: record.localPath,
            mimeType: record.mimeType,
            fileName: record.fileName,
          });
        }

        const normalizedQuotes = normalizeQuoteInputs(parsed.data.quotes);
        const deliveryMode = parsed.data.deliveryMode ?? "immediate";

        if (deliveryMode === "delayed") {
          const queuedItem = messageQueue.enqueue({
            conversationId: safeId,
            content: parsed.data.content,
            model: parsed.data.model,
            effort: parsed.data.effort,
            attachments:
              stagedAttachments.length > 0 ? stagedAttachments : undefined,
            quotes: normalizedQuotes.length > 0 ? normalizedQuotes : undefined,
            deliveryMode: "delayed",
            delaySeconds: parsed.data.delaySeconds ?? 60,
          });
          return reply.code(202).send({
            accepted: true,
            conversationId: safeId,
            queuedItem,
          });
        }

        if (deliveryMode === "queue") {
          const shouldHoldInQueue = acpEngine.hasSession(safeId)
            ? acpEngine.isForegroundBusy(safeId)
            : (await liveEngine.getConversation(safeId).catch(() => null))
                ?.runState === "RUN_STATE_RUNNING";
          if (shouldHoldInQueue) {
            const queuedItem = messageQueue.enqueue({
              conversationId: safeId,
              content: parsed.data.content,
              model: parsed.data.model,
              effort: parsed.data.effort,
              attachments:
                stagedAttachments.length > 0 ? stagedAttachments : undefined,
              quotes: normalizedQuotes.length > 0 ? normalizedQuotes : undefined,
              deliveryMode: "queue",
            });
            return reply.code(202).send({
              accepted: true,
              conversationId: safeId,
              queuedItem,
            });
          }
        }

        await dispatchConversationMessage({
          conversationId: safeId,
          content: parsed.data.content,
          model: parsed.data.model,
          effort: parsed.data.effort,
          attachments:
            stagedAttachments.length > 0 ? stagedAttachments : undefined,
          quotes: normalizedQuotes.length > 0 ? normalizedQuotes : undefined,
        });

        return reply.code(202).send({
          accepted: true,
          conversationId: safeId,
        });
      },
    );

    authed.get(
      "/api/v1/conversations/:conversationId/queue",
      async (request) => {
        const { conversationId } = request.params as { conversationId: string };
        const safeId = parseSafeConversationId(conversationId);
        return {
          conversationId: safeId,
          items: messageQueue.list(safeId),
        };
      },
    );

    authed.post(
      "/api/v1/conversations/:conversationId/queue/:itemId/send-now",
      async (request, reply) => {
        const { conversationId, itemId } = request.params as {
          conversationId: string;
          itemId: string;
        };
        const safeId = parseSafeConversationId(conversationId);
        await messageQueue.sendNow(safeId, itemId);
        return reply.code(202).send({
          accepted: true,
          conversationId: safeId,
        });
      },
    );

    authed.patch(
      "/api/v1/conversations/:conversationId/queue/:itemId",
      async (request, reply) => {
        const { conversationId, itemId } = request.params as {
          conversationId: string;
          itemId: string;
        };
        const safeId = parseSafeConversationId(conversationId);
        const parsed = updateQueueItemBodySchema.safeParse(request.body);
        if (!parsed.success) {
          return sendValidationError(
            reply,
            "INVALID_QUEUE_UPDATE",
            parsed.error,
          );
        }
        return messageQueue.updateContent(safeId, itemId, parsed.data.content);
      },
    );

    authed.delete(
      "/api/v1/conversations/:conversationId/queue/:itemId",
      async (request, reply) => {
        const { conversationId, itemId } = request.params as {
          conversationId: string;
          itemId: string;
        };
        const safeId = parseSafeConversationId(conversationId);
        const removed = messageQueue.cancel(safeId, itemId);
        if (!removed) {
          return reply.code(404).send({
            error: "NOT_FOUND",
            message: `Queued item '${itemId}' was not found.`,
          });
        }
        return reply.code(204).send();
      },
    );

    authed.patch(
      "/api/v1/conversations/:conversationId/permissions/mode",
      async (request, reply) => {
        const { conversationId } = request.params as { conversationId: string };
        const safeId = parseSafeConversationId(conversationId);
        const parsed = setPermissionModeBodySchema.safeParse(request.body);
        if (!parsed.success) {
          return sendValidationError(
            reply,
            "INVALID_PERMISSION_MODE",
            parsed.error,
          );
        }
        if (!acpEngine.hasSession(safeId)) {
          return reply.code(409).send({
            error: "UNSUPPORTED_BY_ENGINE",
            message:
              "Permission mode switching is only supported on Interactive ACP sessions.",
          });
        }
        return acpEngine.setPermissionMode(safeId, parsed.data.permissionMode);
      },
    );

    authed.post(
      "/api/v1/conversations/:conversationId/rollback",
      async (request, reply) => {
        const { conversationId } = request.params as { conversationId: string };
        const safeId = parseSafeConversationId(conversationId);
        const parsed = rollbackBodySchema.safeParse(request.body);
        if (!parsed.success) {
          return sendValidationError(
            reply,
            "INVALID_ROLLBACK_BODY",
            parsed.error,
          );
        }
        if (!acpEngine.hasSession(safeId)) {
          return reply.code(409).send({
            error: "UNSUPPORTED_BY_ENGINE",
            message:
              "Message rollback is supported on Interactive ACP sessions (or in Antigravity Desktop for Live sessions).",
          });
        }
        messageQueue.clearConversation(safeId);
        return acpEngine.rollbackToStep(safeId, parsed.data.targetStepIndex);
      },
    );

    authed.get(
      "/api/v1/conversations/:conversationId/media/:mediaId",
      async (request, reply) => {
        const { conversationId, mediaId } = request.params as {
          conversationId: string;
          mediaId: string;
        };
        const safeId = parseSafeConversationId(conversationId);
        const media = acpEngine.hasSession(safeId)
          ? await acpEngine.openMedia(safeId, mediaId)
          : await openLiveConversationMedia(
              config.antigravityBrainDir,
              safeId,
              mediaId,
            );
        const ifNoneMatch = request.headers["if-none-match"];
        if (typeof ifNoneMatch === "string" && ifNoneMatch === media.etag) {
          return reply.code(304).send();
        }
        reply.header("Content-Type", media.mimeType);
        reply.header("Content-Length", String(media.sizeBytes));
        reply.header("ETag", media.etag);
        reply.header("Cache-Control", "private, max-age=3600");
        return reply.send(media.createReadStream());
      },
    );

    authed.get(
      "/api/v1/conversations/:conversationId/artifacts",
      async (request) => {
        const { conversationId } = request.params as { conversationId: string };
        const safeId = parseSafeConversationId(conversationId);
        const isAcp = acpEngine.hasSession(safeId);
        const liveBgTasks = isAcp
          ? acpEngine.getActiveBackgroundTasks(safeId)
          : undefined;
        const brainDir = isAcp
          ? config.antigravityCliBrainDir
          : config.antigravityBrainDir;
        const artifactConvId = isAcp
          ? acpEngine.getAcpSessionId(safeId) ?? safeId
          : safeId;

        const [steps, convSummary, liveChildren] = await Promise.all([
          isAcp
            ? Promise.resolve(acpEngine.getTranscriptWithActiveTurn(safeId))
            : transcriptStore
                .readSnapshot(config.antigravityBrainDir, safeId)
                .then((snap) => snap.steps),
          isAcp
            ? Promise.resolve(acpEngine.getConversation(safeId))
            : liveEngine
                .getConversation(safeId, { preferCache: true })
                .catch(() => null),
          !isAcp && liveEngine.isReady()
            ? liveEngine.listChildConversations(safeId)
            : Promise.resolve([]),
        ]);

        const gitSummaryPromise: Promise<OverviewGitSummary | null> =
          convSummary?.projectId
            ? resolveProjectRoot(config.projectsDir, convSummary.projectId)
                .then((root) =>
                  getProjectDiffSummary(
                    convSummary.projectId!,
                    root,
                    deps.gitRunner,
                  ),
                )
                .then((diff): OverviewGitSummary | null =>
                  diff.branch !== null || diff.files.length > 0
                    ? {
                        branch: diff.branch,
                        totalFiles: diff.totalFiles,
                        additions: diff.additions,
                        deletions: diff.deletions,
                        files: [...diff.files],
                      }
                    : null,
                )
                .catch(() => null)
            : Promise.resolve(null);

        const pendingCounts = isAcp
          ? acpEngine.getPendingCounts(safeId)
          : { permissions: 0, elicitations: 0 };
        const parentIsActive =
          convSummary?.runState === "RUN_STATE_RUNNING" ||
          convSummary?.activityPhase === "foreground_busy" ||
          convSummary?.activityPhase === "background_only";
        const persistentTimers = akagiPulse.getTimersForRoom(safeId);

        const [gitSummary, baseOverview] = await Promise.all([
          gitSummaryPromise,
          listConversationOverview(
            brainDir,
            artifactConvId,
            steps,
            liveBgTasks,
            {
              liveChildConversations: liveChildren,
              parentIsActive,
              queuedMessages: messageQueue.list(safeId),
              pendingPermissionsCount: pendingCounts.permissions,
              pendingElicitationsCount: pendingCounts.elicitations,
              contextUsage: convSummary?.contextUsage ?? null,
              permissionMode: convSummary?.permissionMode ?? null,
              activityPhase: convSummary?.activityPhase ?? null,
              persistentTimers,
              transcriptStore,
            },
          ),
        ]);

        const overview = {
          ...baseOverview,
          gitSummary,
        };
        return artifactConvId === safeId
          ? overview
          : { ...overview, conversationId: safeId };
      },
    );

    authed.get(
      "/api/v1/conversations/:conversationId/subagents/:subagentConversationId",
      async (request, reply) => {
        const { conversationId, subagentConversationId } = request.params as {
          conversationId: string;
          subagentConversationId: string;
        };
        const safeParentId = parseSafeConversationId(conversationId);
        const safeSubId = parseSafeConversationId(subagentConversationId);
        const isAcp = acpEngine.hasSession(safeParentId);
        const brainDir = isAcp
          ? config.antigravityCliBrainDir
          : config.antigravityBrainDir;

        const parentSteps = isAcp
          ? acpEngine.getTranscriptWithActiveTurn(safeParentId)
          : (await transcriptStore.readSnapshot(config.antigravityBrainDir, safeParentId))
              .steps;
        const liveChildren =
          !isAcp && liveEngine.isReady()
            ? await liveEngine.listChildConversations(safeParentId)
            : [];
        const parentOverview = await listConversationOverview(
          brainDir,
          isAcp ? acpEngine.getAcpSessionId(safeParentId) ?? safeParentId : safeParentId,
          parentSteps,
          undefined,
          { liveChildConversations: liveChildren, transcriptStore },
        );

        const matchedSub = parentOverview.subagents.find(
          (s) => s.conversationId === safeSubId || s.id === safeSubId,
        );
        const matchedLiveChild = liveChildren.find((c) => c.id === safeSubId);
        if (!matchedSub && !matchedLiveChild) {
          return reply.code(404).send({
            error: "NOT_FOUND",
            message: `Subagent '${safeSubId}' was not found under conversation '${safeParentId}'.`,
          });
        }

        const existingAcpSteps = acpEngine.hasSession(safeSubId)
          ? acpEngine.getTranscriptWithActiveTurn(safeSubId)
          : undefined;

        return readSubagentDetail({
          brainDir,
          parentConversationId: safeParentId,
          subagentConversationId: safeSubId,
          fallbackRole: matchedSub?.role ?? matchedLiveChild?.title ?? "Subagent",
          fallbackTypeName: matchedSub?.typeName ?? null,
          fallbackStatus:
            matchedSub?.status ??
            (matchedLiveChild?.runState === "RUN_STATE_RUNNING" ? "running" : "done"),
          fallbackModel: matchedSub?.model ?? null,
          fallbackSummary: matchedSub?.promptPreview ?? matchedLiveChild?.summary ?? null,
          fallbackStartedAt: matchedSub?.startedAt ?? matchedLiveChild?.createdAt ?? null,
          fallbackUpdatedAt: matchedSub?.updatedAt ?? matchedLiveChild?.updatedAt ?? null,
          existingSteps: existingAcpSteps,
          transcriptStore,
        });
      },
    );

    authed.get(
      "/api/v1/conversations/:conversationId/artifacts/content",
      async (request, reply) => {
        const { conversationId } = request.params as { conversationId: string };
        const safeId = parseSafeConversationId(conversationId);

        const parsedQuery = artifactContentQuerySchema.safeParse(request.query);
        if (!parsedQuery.success) {
          return sendValidationError(
            reply,
            "INVALID_ARTIFACT_QUERY",
            parsedQuery.error,
          );
        }

        const isAcp = acpEngine.hasSession(safeId);
        const brainDir = isAcp
          ? config.antigravityCliBrainDir
          : config.antigravityBrainDir;
        const artifactConvId = isAcp
          ? acpEngine.getAcpSessionId(safeId) ?? safeId
          : safeId;
        const artifact = await openArtifactStream(
          brainDir,
          artifactConvId,
          parsedQuery.data.path,
        );
        const ifNoneMatch = request.headers["if-none-match"];
        if (typeof ifNoneMatch === "string" && ifNoneMatch === artifact.etag) {
          return reply.code(304).send();
        }
        reply.header("Content-Type", artifact.mimeType);
        reply.header("Content-Length", String(artifact.sizeBytes));
        reply.header("ETag", artifact.etag);
        reply.header("Cache-Control", "private, max-age=60");
        return reply.send(artifact.createReadStream());
      },
    );

    authed.post(
      "/api/v1/conversations/:conversationId/cancel",
      async (request, reply) => {
        const { conversationId } = request.params as { conversationId: string };
        const safeId = parseSafeConversationId(conversationId);
        if (acpEngine.hasSession(safeId)) {
          await acpEngine.cancelTurn(safeId);
          return reply.code(202).send({
            accepted: true,
            conversationId: safeId,
          });
        }
        return reply.code(409).send({
          error: "UNSUPPORTED_BY_ENGINE",
          message: "Mid-turn cancel is not supported by the live_agy2 engine.",
        });
      },
    );

    authed.post(
      "/api/v1/conversations/:conversationId/permissions/:requestId",
      async (request, reply) => {
        const { conversationId, requestId } = request.params as {
          conversationId: string;
          requestId: string;
        };
        const safeId = parseSafeConversationId(conversationId);
        const parsed = permissionDecisionBodySchema.safeParse(request.body);
        if (!parsed.success) {
          return sendValidationError(
            reply,
            "INVALID_PERMISSION_DECISION",
            parsed.error,
          );
        }
        acpEngine.respondToPermission(safeId, requestId, parsed.data.decision);
        return reply.code(200).send({ accepted: true });
      },
    );

    authed.post(
      "/api/v1/conversations/:conversationId/elicitations/:requestId",
      async (request, reply) => {
        const { conversationId, requestId } = request.params as {
          conversationId: string;
          requestId: string;
        };
        const safeId = parseSafeConversationId(conversationId);
        const parsed = elicitationAnswerBodySchema.safeParse(request.body);
        if (!parsed.success) {
          return sendValidationError(
            reply,
            "INVALID_ELICITATION_ANSWER",
            parsed.error,
          );
        }
        acpEngine.respondToElicitation(safeId, requestId, parsed.data.answers);
        return reply.code(200).send({ accepted: true });
      },
    );

    authed.get("/api/v1/models", async (request, reply) => {
      const parsedQuery = listModelsQuerySchema.safeParse(request.query);
      if (!parsedQuery.success) {
        return sendValidationError(reply, "INVALID_MODELS_QUERY", parsedQuery.error);
      }
      try {
        const rawModels = await agyCli.listModels(parsedQuery.data.refresh === true);
        const observedAcpIds = acpEngine.getObservedAvailableModelIds();
        const models =
          observedAcpIds.size > 0
            ? rawModels.map((model) => ({
                ...model,
                availableOnAcp: observedAcpIds.has(model.id),
              }))
            : rawModels;
        return { models };
      } catch (err) {
        return reply.code(502).send({
          error: "AGY_CLI_ERROR",
          message:
            err instanceof Error
              ? redact(err.message)
              : "Failed to list models via agy CLI.",
        });
      }
    });

    authed.get("/api/v1/quota", async (_request, reply) => {
      try {
        return await agyCli.getQuota();
      } catch (err) {
        return reply.code(502).send({
          error: "AGY_CLI_ERROR",
          message:
            err instanceof Error
              ? redact(err.message)
              : "Failed to fetch quota via agy CLI.",
        });
      }
    });

    authed.post("/api/v1/uploads", async (request, reply) => {
      const file = await request.file();
      if (!file) {
        return reply.code(400).send({
          error: "MISSING_FILE",
          message: "Multipart form field 'file' is required.",
        });
      }

      const record = await uploadStore.saveStream({
        fileName: file.filename || "upload.bin",
        mimeType: file.mimetype || "application/octet-stream",
        stream: file.file,
      });

      if (file.file.truncated) {
        await uploadStore.remove(record.uploadId);
        return reply.code(413).send({
          error: "UPLOAD_TOO_LARGE",
          message: `Upload exceeds maximum allowed size of ${DEFAULT_MAX_UPLOAD_BYTES} bytes.`,
        });
      }

      uploadStore.pruneExpiredSync();

      return reply.code(201).send({
        uploadId: record.uploadId,
        fileName: record.fileName,
        mimeType: record.mimeType,
        sizeBytes: record.sizeBytes,
      });
    });

    // Phone-authenticated Akagi Persistent Timers, Recovery & Rooms endpoints
    authed.get("/api/v1/akagi/pulse/pending", async () => ({
      ops: akagiPulse.getPendingOps(),
    }));

    authed.post("/api/v1/akagi/pulse/ack", async (request, reply) => {
      const parsed = akagiPulseAckBodySchema.safeParse(request.body);
      if (!parsed.success) {
        return sendValidationError(reply, "INVALID_PULSE_ACK", parsed.error);
      }
      const res = await akagiPulse.ackOperations(
        parsed.data.ackedOpIds,
        parsed.data.timers,
      );
      return reply.code(200).send({ ok: true, remainingOps: res.remainingOps });
    });

    authed.post("/api/v1/akagi/timers/sync", async (request, reply) => {
      const parsed = akagiTimersSyncBodySchema.safeParse(request.body);
      if (!parsed.success) {
        return sendValidationError(reply, "INVALID_TIMERS_SYNC", parsed.error);
      }
      await akagiPulse.syncTimers(parsed.data.timers);
      return reply.code(200).send({ ok: true });
    });

    authed.post("/api/v1/akagi/timers/deliver", async (request, reply) => {
      const parsed = akagiTimerDeliverBodySchema.safeParse(request.body);
      if (!parsed.success) {
        return sendValidationError(reply, "INVALID_TIMER_DELIVER", parsed.error);
      }
      try {
        const result = await akagiPulse.deliverTimer(parsed.data);
        return reply.code(200).send(result);
      } catch (err) {
        const msg = err instanceof Error ? err.message : String(err);
        return reply.code(503).send({
          error: "ACP_UNAVAILABLE",
          message: redact(msg),
        });
      }
    });

    authed.get("/api/v1/akagi/rooms", async () => akagiRooms.getSnapshot());

    authed.post("/api/v1/akagi/rooms/:roomId/summon", async (request, reply) => {
      const { roomId } = request.params as { roomId: string };
      const safeRoomId = parseSafeConversationId(roomId);
      const parsed = akagiSummonBodySchema.safeParse(request.body ?? {});
      if (!parsed.success) {
        return sendValidationError(reply, "INVALID_SUMMON_BODY", parsed.error);
      }
      const result = await akagiRooms.summon({
        roomId: safeRoomId,
        name: parsed.data?.name,
        tailCount: parsed.data?.tailCount,
      });
      return reply.code(202).send(result);
    });
  });

  app.get("/ws", { websocket: true }, (socket, request) => {
    const device = pairing.verifyBearerToken(request.headers.authorization);
    if (!device) {
      socket.close(4001, "UNAUTHORIZED");
      return;
    }

    streamHub.attach(socket, device.deviceId);
  });

  return {
    app,
    pairing,
    projectPrefs,
    liveEngine,
    acpEngine,
    uploadStore,
    agyCli,
    akagiPulse,
    akagiRooms,
    streamHub,
  };
}
