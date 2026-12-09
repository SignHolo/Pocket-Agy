import os from "node:os";
import path from "node:path";
import { z } from "zod";

const envSchema = z.object({
  POCKET_AGY_HOST: z.string().default("0.0.0.0"),
  POCKET_AGY_ADVERTISE_HOST: z.string().default("192.168.1.6"),
  POCKET_AGY_PORT: z.coerce.number().int().min(1).max(65535).default(7842),
  POCKET_AGY_PUBLIC_URL: z.string().url().optional(),
  POCKET_AGY_LOG_LEVEL: z
    .enum(["fatal", "error", "warn", "info", "debug", "trace", "silent"])
    .default("info"),
  ANTIGRAVITY_LS_ADDRESS: z.string().optional(),
  ANTIGRAVITY_CSRF_TOKEN: z.string().optional(),
  ANTIGRAVITY_EXECUTABLE_DATA_DIR: z.string().optional(),
});

export type HostMode = "sidecar" | "standalone";

export interface BridgeConfig {
  readonly host: string;
  readonly advertiseHost: string;
  readonly port: number;
  readonly publicUrl: string | undefined;
  readonly logLevel: "fatal" | "error" | "warn" | "info" | "debug" | "trace" | "silent";
  readonly hostMode: HostMode;
  readonly antigravityLsAddress: string | undefined;
  readonly antigravityCsrfToken: string | undefined;
  readonly dataDir: string;
  readonly projectsDir: string;
  readonly sidecarsDir: string;
  readonly pluginsDir: string;
  readonly globalConfigPath: string;
  readonly antigravityBrainDir: string;
  readonly uploadsDir: string;
  readonly protocolVersion: string;
  readonly version: string;
}

export function loadConfig(env: NodeJS.ProcessEnv = process.env): BridgeConfig {
  const parsed = envSchema.parse(env);
  const homeDir = os.homedir();
  const hasSidecarCredentials = Boolean(
    parsed.ANTIGRAVITY_LS_ADDRESS && parsed.ANTIGRAVITY_CSRF_TOKEN,
  );
  const dataDir =
    parsed.ANTIGRAVITY_EXECUTABLE_DATA_DIR ??
    path.join(process.cwd(), ".data");

  return {
    host: parsed.POCKET_AGY_HOST,
    advertiseHost: parsed.POCKET_AGY_ADVERTISE_HOST,
    port: parsed.POCKET_AGY_PORT,
    publicUrl: parsed.POCKET_AGY_PUBLIC_URL,
    logLevel: parsed.POCKET_AGY_LOG_LEVEL,
    hostMode: hasSidecarCredentials ? "sidecar" : "standalone",
    antigravityLsAddress: parsed.ANTIGRAVITY_LS_ADDRESS,
    antigravityCsrfToken: parsed.ANTIGRAVITY_CSRF_TOKEN,
    dataDir,
    projectsDir: path.join(homeDir, ".gemini", "config", "projects"),
    sidecarsDir: path.join(homeDir, ".gemini", "config", "sidecars"),
    pluginsDir: path.join(homeDir, ".gemini", "config", "plugins"),
    globalConfigPath: path.join(homeDir, ".gemini", "config", "config.json"),
    antigravityBrainDir: path.join(homeDir, ".gemini", "antigravity", "brain"),
    uploadsDir: path.join(dataDir, "uploads"),
    protocolVersion: "1.0.0",
    version: "0.1.0",
  };
}
