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
  type AcpAttachmentInput,
} from "./engines/acp/index.js";
import { formatMessageWithAttachments } from "./engines/liveAgy2/agentApiRunner.js";
import {
  listConversationOverview,
  openArtifactStream,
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
  sliceTranscriptSteps,
  TranscriptStore,
} from "./engines/liveAgy2/transcriptReader.js";
import { AgyCliService } from "./services/agyCliService.js";
import {
  AutomationNotFoundError,
  AutomationProtectedError,
  listAutomations,
  setAutomationEnabled,
} from "./services/automationsService.js";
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
  listProjectFiles,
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

const createConversationBodySchema = z.object({
  engine: z.enum(["live_agy2", "acp"]).default("live_agy2"),
  projectId: z.string().min(1).optional(),
  title: z.string().min(1).optional(),
  model: z.string().min(1).optional(),
  effort: z.enum(["low", "medium", "high", "xhigh", "max"]).optional(),
  prompt: z.string().optional(),
  attachmentIds: z.array(z.string().min(1)).optional(),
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

export interface ServerDeps {
  readonly pairing?: PairingManager | undefined;
  readonly projectPrefs?: ProjectPrefsStore | undefined;
  readonly liveEngine?: LiveAgy2Engine | undefined;
  readonly acpEngine?: AcpEngine | undefined;
  readonly uploadStore?: UploadStore | undefined;
  readonly agyCli?: AgyCliService | undefined;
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
    message.startsWith("Artifact path is not a regular file:")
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

    const compressed = await gzipAsync(rawBuffer);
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
  const liveEngine = deps.liveEngine ?? new LiveAgy2Engine(config);
  const acpEngine =
    deps.acpEngine ?? new AcpEngine({ projectsDir: config.projectsDir });
  const uploadStore =
    deps.uploadStore ?? new UploadStore({ uploadsDir: config.uploadsDir });
  const agyCli =
    deps.agyCli ?? new AgyCliService({ swrMaxStaleMs: 5 * 60_000 });
  const transcriptStore = new TranscriptStore();
  const streamHub = new StreamHub({
    protocolVersion: config.protocolVersion,
    hostMode: config.hostMode,
    brainDir: config.antigravityBrainDir,
    projectsDir: config.projectsDir,
    projectPrefs,
    liveEngine,
    acpEngine,
    agyCli,
    transcriptStore,
    pollIntervalMs: deps.pollIntervalMs,
  });

  uploadStore.startPeriodicCleanup();

  const redact = (text: string): string =>
    redactSecret(text, config.antigravityCsrfToken ?? "");

  app.addHook("onClose", async () => {
    uploadStore.stopPeriodicCleanup();
    liveEngine.stopBackgroundSync();
    streamHub.closeAll();
    acpEngine.close();
    await Promise.all([
      liveEngine.flushCache().catch(() => undefined),
      pairing.flush().catch(() => undefined),
      projectPrefs.flush().catch(() => undefined),
    ]);
  });

  app.setErrorHandler((error, request, reply) => {
    if (
      error instanceof AcpNotFoundError ||
      error instanceof AutomationNotFoundError ||
      error instanceof WorkspaceNotFoundError
    ) {
      return reply.code(404).send({
        error: "NOT_FOUND",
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

  app.get("/health", async () => ({
    status: "ok",
    service: "@pocket-agy/bridge",
    version: config.version,
    protocolVersion: config.protocolVersion,
    hostMode: config.hostMode,
    engines: {
      liveAgy2Ready: liveEngine.isReady(),
      acpReady: acpEngine.isReady(),
    },
  }));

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
      if (query.engine === "acp") {
        return acpEngine.listConversations({
          projectId: query.projectId,
          includeArchived: query.includeArchived,
          pageSize: query.pageSize,
          pageToken: query.pageToken,
        });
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
        };
      }

      const acpList = query.pageToken
        ? { conversations: [], nextPageToken: null }
        : await acpEngine.listConversations({
            projectId: query.projectId,
            includeArchived: query.includeArchived,
            pageSize: query.pageSize,
          });

      if (!liveEngine.isReady() && acpList.conversations.length > 0) {
        return {
          conversations: acpList.conversations,
          nextPageToken: null,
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
      const bounded =
        query.pageSize !== undefined ? merged.slice(0, query.pageSize) : merged;
      return {
        conversations: bounded,
        nextPageToken: live.nextPageToken,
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

      if (body.engine === "acp") {
        const created = await acpEngine.createConversation({
          projectId: body.projectId,
          title: body.title,
          model: body.model,
          effort: body.effort,
          prompt: body.prompt,
          attachments:
            stagedAttachments.length > 0 ? stagedAttachments : undefined,
        });
        return reply.code(201).send(created);
      }

      let prompt = body.prompt;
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
          return acpEngine.updateConversation(safeId, parsed.data);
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

        if (acpEngine.hasSession(safeId)) {
          await acpEngine.sendMessage({
            conversationId: safeId,
            content: parsed.data.content,
            model: parsed.data.model,
            effort: parsed.data.effort,
            attachments:
              stagedAttachments.length > 0 ? stagedAttachments : undefined,
          });
          return reply.code(202).send({
            accepted: true,
            conversationId: safeId,
          });
        }

        const attachmentPaths = stagedAttachments.map((a) => a.localPath);
        await liveEngine.sendMessage({
          conversationId: safeId,
          content: parsed.data.content,
          model: parsed.data.model,
          attachmentPaths:
            attachmentPaths.length > 0 ? attachmentPaths : undefined,
        });
        streamHub.notifyLiveMessageDispatched(safeId);

        return reply.code(202).send({
          accepted: true,
          conversationId: safeId,
        });
      },
    );

    authed.get(
      "/api/v1/conversations/:conversationId/artifacts",
      async (request) => {
        const { conversationId } = request.params as { conversationId: string };
        const safeId = parseSafeConversationId(conversationId);
        const steps = acpEngine.hasSession(safeId)
          ? acpEngine.getTranscript(safeId)
          : (await transcriptStore.readSnapshot(config.antigravityBrainDir, safeId))
              .steps;
        return listConversationOverview(
          config.antigravityBrainDir,
          safeId,
          steps,
        );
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

        const artifact = await openArtifactStream(
          config.antigravityBrainDir,
          safeId,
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
    streamHub,
  };
}
