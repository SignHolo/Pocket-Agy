import os from "node:os";
import path from "node:path";
import { z } from "zod";

function isPrivateIpv4(address: string): boolean {
  const parts = address.split(".").map((p) => Number.parseInt(p, 10));
  if (parts.length !== 4 || parts.some((n) => !Number.isInteger(n) || n < 0 || n > 255)) {
    return false;
  }
  const [a, b] = parts as [number, number, number, number];
  return a === 10 || (a === 192 && b === 168) || (a === 172 && b >= 16 && b <= 31);
}

export function detectLanIpv4(): string {
  const interfaces = os.networkInterfaces();
  let fallbackIpv4: string | undefined;

  for (const entries of Object.values(interfaces)) {
    if (!entries) continue;
    for (const entry of entries) {
      if (entry.family !== "IPv4" || entry.internal) continue;
      if (isPrivateIpv4(entry.address)) {
        return entry.address;
      }
      fallbackIpv4 ??= entry.address;
    }
  }

  return fallbackIpv4 ?? "127.0.0.1";
}

const envSchema = z.object({
  POCKET_AGY_HOST: z.string().default("0.0.0.0"),
  POCKET_AGY_ADVERTISE_HOST: z.string().optional(),
  POCKET_AGY_PORT: z.coerce.number().int().min(1).max(65535).default(7842),
  POCKET_AGY_PUBLIC_URL: z.string().url().optional(),
  POCKET_AGY_LOG_LEVEL: z
    .enum(["fatal", "error", "warn", "info", "debug", "trace", "silent"])
    .default("info"),
  POCKET_AGY_DEFAULT_ENGINE: z.enum(["live_agy2", "acp"]).default("live_agy2"),
  POCKET_AGY_ACP_IDLE_TIMEOUT_MS: z.coerce.number().int().min(0).default(300_000),
  ANTIGRAVITY_LS_ADDRESS: z.string().optional(),
  ANTIGRAVITY_CSRF_TOKEN: z.string().optional(),
  ANTIGRAVITY_EXECUTABLE_DATA_DIR: z.string().optional(),
  AKAGI_HOME: z.string().optional(),
  POCKET_AGY_LOCAL_TOKEN: z.string().optional(),
});

export type HostMode = "sidecar" | "standalone";
export type DefaultEngine = "live_agy2" | "acp";

export interface BridgeConfig {
  readonly host: string;
  readonly advertiseHost: string;
  readonly port: number;
  readonly publicUrl: string | undefined;
  readonly logLevel: "fatal" | "error" | "warn" | "info" | "debug" | "trace" | "silent";
  readonly defaultEngine: DefaultEngine;
  readonly acpIdleTimeoutMs: number;
  readonly hostMode: HostMode;
  readonly antigravityLsAddress: string | undefined;
  readonly antigravityCsrfToken: string | undefined;
  readonly dataDir: string;
  readonly projectsDir: string;
  readonly sidecarsDir: string;
  readonly pluginsDir: string;
  readonly globalConfigPath: string;
  readonly antigravityBrainDir: string;
  readonly antigravityCliBrainDir: string;
  readonly akagiHomeDir: string;
  readonly localPulseToken: string | undefined;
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
    advertiseHost: parsed.POCKET_AGY_ADVERTISE_HOST?.trim() || detectLanIpv4(),
    port: parsed.POCKET_AGY_PORT,
    publicUrl: parsed.POCKET_AGY_PUBLIC_URL,
    logLevel: parsed.POCKET_AGY_LOG_LEVEL,
    defaultEngine: parsed.POCKET_AGY_DEFAULT_ENGINE,
    acpIdleTimeoutMs: parsed.POCKET_AGY_ACP_IDLE_TIMEOUT_MS,
    hostMode: hasSidecarCredentials ? "sidecar" : "standalone",
    antigravityLsAddress: parsed.ANTIGRAVITY_LS_ADDRESS,
    antigravityCsrfToken: parsed.ANTIGRAVITY_CSRF_TOKEN,
    dataDir,
    projectsDir: path.join(homeDir, ".gemini", "config", "projects"),
    sidecarsDir: path.join(homeDir, ".gemini", "config", "sidecars"),
    pluginsDir: path.join(homeDir, ".gemini", "config", "plugins"),
    globalConfigPath: path.join(homeDir, ".gemini", "config", "config.json"),
    antigravityBrainDir: path.join(homeDir, ".gemini", "antigravity", "brain"),
    antigravityCliBrainDir: path.join(homeDir, ".gemini", "antigravity-cli", "brain"),
    akagiHomeDir:
      parsed.AKAGI_HOME ?? path.join(homeDir, "Documents", "GitHub", "Akagi"),
    localPulseToken: parsed.POCKET_AGY_LOCAL_TOKEN,
    uploadsDir: path.join(dataDir, "uploads"),
    protocolVersion: "1.0.0",
    version: "0.1.0",
  };
}
