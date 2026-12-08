import os from "node:os";
import cors from "@fastify/cors";
import multipart from "@fastify/multipart";
import websocket from "@fastify/websocket";
import Fastify, { type FastifyInstance } from "fastify";
import QRCode from "qrcode";
import { z } from "zod";
import { PairingManager } from "./auth/pairing.js";
import type { BridgeConfig } from "./config.js";
import { AcpEngine } from "./engines/acp/index.js";
import { LiveAgy2Engine } from "./engines/liveAgy2/index.js";
import { loadProjects } from "./services/projectRegistry.js";

const pairExchangeBodySchema = z.object({
  pin: z.string().regex(/^\d{6}$/),
  deviceName: z.string().trim().min(1).max(80),
  platform: z.literal("android").default("android"),
});

export interface ServerContext {
  readonly app: FastifyInstance;
  readonly pairing: PairingManager;
  readonly liveEngine: LiveAgy2Engine;
  readonly acpEngine: AcpEngine;
}

export async function createServer(config: BridgeConfig): Promise<ServerContext> {
  const app = Fastify({
    logger: {
      level: config.logLevel,
    },
  });

  await app.register(cors, { origin: true });
  await app.register(multipart, {
    limits: {
      fileSize: 25 * 1024 * 1024,
      files: 5,
    },
  });
  await app.register(websocket);

  const pairing = new PairingManager();
  const liveEngine = new LiveAgy2Engine(config);
  const acpEngine = new AcpEngine();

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
    const pairingUri = `pocketagy://pair?host=${encodeURIComponent(baseUrl)}&pin=${challenge.pin}`;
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

    const result = pairing.exchangePin(parsed.data.pin, parsed.data.deviceName);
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

    authed.get("/api/v1/status", async () => ({
      hostName: os.hostname(),
      advertiseHost: config.advertiseHost,
      port: config.port,
      hostMode: config.hostMode,
      agyVersion: null,
      engines: {
        liveAgy2Ready: liveEngine.isReady(),
        acpReady: acpEngine.isReady(),
      },
    }));

    authed.get("/api/v1/projects", async () => {
      const projects = await loadProjects(config.projectsDir);
      return { projects };
    });

    authed.get("/api/v1/conversations", async () => {
      const live = await liveEngine.listConversations();
      return {
        conversations: live.conversations,
        nextPageToken: live.nextPageToken,
      };
    });
  });

  app.get("/ws", { websocket: true }, (socket, request) => {
    const device = pairing.verifyBearerToken(request.headers.authorization);
    if (!device) {
      socket.close(4001, "UNAUTHORIZED");
      return;
    }

    socket.send(
      JSON.stringify({
        type: "hello",
        protocolVersion: config.protocolVersion,
        hostMode: config.hostMode,
        serverTime: new Date().toISOString(),
      }),
    );

    socket.on("message", (raw: { toString(): string }) => {
      try {
        const msg = JSON.parse(raw.toString()) as { type?: string; ts?: number };
        if (msg.type === "ping" && typeof msg.ts === "number") {
          socket.send(JSON.stringify({ type: "pong", ts: msg.ts }));
        }
      } catch {
        socket.send(
          JSON.stringify({
            type: "error",
            code: "INVALID_JSON",
            message: "Malformed WebSocket JSON frame.",
          }),
        );
      }
    });
  });

  return { app, pairing, liveEngine, acpEngine };
}
