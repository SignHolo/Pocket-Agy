import { execFile } from "node:child_process";
import fsSync from "node:fs";
import os from "node:os";
import path from "node:path";
import { promisify } from "node:util";
import { z } from "zod";

const execFileAsync = promisify(execFile);

export type ModelEffortTier = "low" | "medium" | "high" | "xhigh" | "max";

export interface ModelOption {
  readonly id: string;
  readonly displayName: string;
  readonly family?: string | null;
  readonly effort?: ModelEffortTier | null;
  readonly provider?: string | null;
  readonly availableOnLiveAgy2: boolean;
  readonly availableOnAcp: boolean;
}

export interface QuotaBucket {
  readonly id: string;
  readonly name: string;
  readonly window: "5h" | "weekly";
  readonly remainingFraction: number;
  readonly resetTime: string | null;
}

export interface QuotaGroup {
  readonly name: string;
  readonly buckets: readonly QuotaBucket[];
}

export interface QuotaSnapshot {
  readonly fetchedAt: string;
  readonly groups: readonly QuotaGroup[];
}

export interface ExecFileResult {
  readonly stdout: string;
  readonly stderr: string;
}

export type ExecFileImpl = (
  file: string,
  args: readonly string[],
  options: {
    readonly shell: false;
    readonly timeout?: number | undefined;
    readonly windowsHide?: boolean | undefined;
  },
) => Promise<ExecFileResult>;

export interface AgyCliServiceOptions {
  readonly agyExecutable?: string | undefined;
  readonly execFileImpl?: ExecFileImpl | undefined;
  readonly modelsTtlMs?: number | undefined;
  readonly quotaTtlMs?: number | undefined;
  readonly versionTtlMs?: number | undefined;
  readonly swrMaxStaleMs?: number | undefined;
  readonly commandTimeoutMs?: number | undefined;
  readonly now?: (() => number) | undefined;
}

interface CacheEntry<T> {
  readonly value: T;
  readonly fetchedAtMs: number;
}

const rawQuotaResponseSchema = z.object({
  command: z.object({
    name: z.literal("usage"),
    data: z.object({
      groups: z.array(
        z.object({
          name: z.string(),
          buckets: z.array(
            z.object({
              id: z.string(),
              name: z.string(),
              window: z.enum(["5h", "weekly"]),
              remaining_fraction: z.number(),
              reset_time: z.string().nullable().optional(),
            }),
          ),
        }),
      ),
    }),
  }),
});

const defaultExecFileImpl: ExecFileImpl = async (file, args, options) => {
  const result = await execFileAsync(file, [...args], {
    shell: false,
    encoding: "utf8",
    timeout: options.timeout ?? 30_000,
    windowsHide: options.windowsHide ?? true,
  });
  return {
    stdout: result.stdout,
    stderr: result.stderr,
  };
};

function normalizeResetTime(rawResetTime: string | null | undefined): string | null {
  if (!rawResetTime) {
    return null;
  }
  const trimmed = rawResetTime.trim();
  if (!trimmed || trimmed === "1970-01-01T00:00:00Z") {
    return null;
  }
  const timestamp = Date.parse(trimmed);
  if (Number.isNaN(timestamp) || timestamp <= 0) {
    return null;
  }
  return trimmed;
}

function clampFraction(value: number): number {
  if (!Number.isFinite(value)) {
    return 0;
  }
  return Math.min(1, Math.max(0, value));
}

const EFFORT_LABEL_MAP: Readonly<Record<string, ModelEffortTier>> = {
  low: "low",
  medium: "medium",
  med: "medium",
  high: "high",
  xhigh: "xhigh",
  extra: "xhigh",
  "extra high": "xhigh",
  max: "max",
};

const EFFORT_DISPLAY_LABEL: Readonly<Record<ModelEffortTier, string>> = {
  low: "Low",
  medium: "Medium",
  high: "High",
  xhigh: "XHigh",
  max: "Max",
};

const KNOWN_PROVIDER_HEADS: Readonly<Record<string, string>> = {
  gemini: "Gemini",
  claude: "Claude",
  gpt: "GPT",
  openai: "OpenAI",
  orchestrator: "Orchestrator",
};

let cachedResolvedAgyPath: string | null | undefined;

/**
 * Resolves the official `agy` binary path safely, falling back to the standard
 * per-user install location on Windows (`%LOCALAPPDATA%\agy\bin\agy.exe`) and
 * POSIX (`~/.local/bin/agy`) when a Sidecar launches with a minimal PATH.
 */
export function resolveAgyExecutable(
  preferred: string = "agy",
  platform: NodeJS.Platform = process.platform,
  env: NodeJS.ProcessEnv = process.env,
  homeDir: string = os.homedir(),
): string {
  if (preferred !== "agy") {
    return preferred;
  }
  if (
    platform === process.platform &&
    env === process.env &&
    homeDir === os.homedir() &&
    cachedResolvedAgyPath !== undefined
  ) {
    return cachedResolvedAgyPath ?? "agy";
  }

  const candidates: string[] = [];
  if (platform === "win32") {
    const pathEnv = env.PATH ?? env.Path ?? "";
    for (const dir of pathEnv.split(";")) {
      const clean = dir.trim().replace(/^"(.*)"$/, "$1");
      if (clean) {
        candidates.push(path.win32.join(clean, "agy.exe"));
      }
    }
    const localAppData =
      env.LOCALAPPDATA ?? path.win32.join(homeDir, "AppData", "Local");
    candidates.push(path.win32.join(localAppData, "agy", "bin", "agy.exe"));
  } else {
    const pathEnv = env.PATH ?? "";
    for (const dir of pathEnv.split(":")) {
      const clean = dir.trim();
      if (clean) {
        candidates.push(path.posix.join(clean, "agy"));
      }
    }
    candidates.push(path.posix.join(homeDir, ".local", "bin", "agy"));
  }

  let resolved: string | null = null;
  for (const candidate of candidates) {
    try {
      if (fsSync.existsSync(candidate)) {
        resolved = candidate;
        break;
      }
    } catch {
      // Ignore stat errors on inaccessible PATH entries
    }
  }

  if (
    platform === process.platform &&
    env === process.env &&
    homeDir === os.homedir()
  ) {
    cachedResolvedAgyPath = resolved;
  }
  return resolved ?? "agy";
}

function normalizeEffortToken(raw: string): ModelEffortTier | null {
  return EFFORT_LABEL_MAP[raw.trim().toLowerCase()] ?? null;
}

/**
 * Fallback humanizer used only when an upstream CLI emits a raw model slug
 * without a display label. Never hardcodes model IDs.
 */
export function humanizeRawModelSlug(rawId: string): string {
  const cleaned = rawId
    .trim()
    .replace(/^models\//i, "")
    .replace(/^MODEL_PLACEHOLDER_/i, "");
  if (!cleaned) {
    return rawId.trim();
  }
  const tokens = cleaned.split(/[-_]+/).filter(Boolean);
  if (tokens.length === 0) {
    return cleaned;
  }

  let effort: ModelEffortTier | null = null;
  const lastToken = tokens[tokens.length - 1];
  if (tokens.length >= 2 && lastToken) {
    const maybeEffort = normalizeEffortToken(lastToken);
    if (maybeEffort) {
      effort = maybeEffort;
      tokens.pop();
    }
  }

  const formatted: string[] = [];
  for (let i = 0; i < tokens.length; i += 1) {
    const tok = tokens[i]!;
    const next = tokens[i + 1];
    // Join adjacent single-digit version parts like `5`, `5` -> `5.5`
    if (/^\d+$/.test(tok) && next && /^\d+$/.test(next) && i > 0) {
      formatted.push(`${tok}.${next}`);
      i += 1;
      continue;
    }
    const lower = tok.toLowerCase();
    if (lower === "gpt") {
      formatted.push("GPT");
    } else if (/^\d+(\.\d+)?$/.test(tok)) {
      formatted.push(tok);
    } else {
      formatted.push(tok.charAt(0).toUpperCase() + tok.slice(1).toLowerCase());
    }
  }

  const base = formatted.join(" ");
  return effort ? `${base} (${EFFORT_DISPLAY_LABEL[effort]})` : base;
}

function extractFamilyAndEffort(
  id: string,
  displayName: string,
): { family: string; effort: ModelEffortTier | null; provider: string | null } {
  const parenMatch = /^(.*?)\s*\(([^()]+)\)\s*$/.exec(displayName);
  let family = displayName;
  let effort: ModelEffortTier | null = null;

  if (parenMatch && parenMatch[1] && parenMatch[2]) {
    const parsedEffort = normalizeEffortToken(parenMatch[2]);
    if (parsedEffort) {
      family = parenMatch[1].trim();
      effort = parsedEffort;
    }
  }

  if (effort === null) {
    const idParts = id.split("-");
    const tail = idParts[idParts.length - 1];
    if (idParts.length >= 2 && tail) {
      const parsedTail = normalizeEffortToken(tail);
      if (parsedTail) {
        effort = parsedTail;
      }
    }
  }

  const firstWord = family.split(/\s+/)[0]?.toLowerCase() ?? "";
  const provider = KNOWN_PROVIDER_HEADS[firstWord] ?? null;
  return { family, effort, provider };
}

export function parseAgyModelsOutput(
  stdout: string,
  acpAvailableModelIds?: ReadonlySet<string>,
): ModelOption[] {
  const models: ModelOption[] = [];
  const seenIds = new Set<string>();
  const filterByObservedAcp =
    acpAvailableModelIds !== undefined && acpAvailableModelIds.size > 0;

  for (const rawLine of stdout.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || /^fetching\b/i.test(line)) {
      continue;
    }

    let id = "";
    let rawDisplayName = "";
    const tabIndex = line.indexOf("\t");
    if (tabIndex > 0) {
      id = line.slice(0, tabIndex).trim();
      rawDisplayName = line.slice(tabIndex + 1).trim();
    } else {
      const multiSpaceMatch = /^(\S+)\s{2,}(.+)$/.exec(line);
      if (!multiSpaceMatch || !multiSpaceMatch[1] || !multiSpaceMatch[2]) {
        continue;
      }
      id = multiSpaceMatch[1].trim();
      rawDisplayName = multiSpaceMatch[2].trim();
    }

    if (!id || !rawDisplayName || seenIds.has(id)) {
      continue;
    }
    seenIds.add(id);

    // Never pass raw slug IDs as display labels when CLI returns id == label
    const displayName =
      rawDisplayName === id && /[-_]/.test(id)
        ? humanizeRawModelSlug(id)
        : rawDisplayName;
    const { family, effort, provider } = extractFamilyAndEffort(id, displayName);

    models.push({
      id,
      displayName,
      family,
      effort,
      provider,
      availableOnLiveAgy2: true,
      availableOnAcp: filterByObservedAcp ? acpAvailableModelIds.has(id) : true,
    });
  }
  return models;
}

export function parseAgyUsageJson(
  stdout: string,
  fetchedAtIso: string,
): QuotaSnapshot {
  const parsedJson: unknown = JSON.parse(stdout);
  const parsed = rawQuotaResponseSchema.parse(parsedJson);

  const groups: QuotaGroup[] = parsed.command.data.groups.map((group) => ({
    name: group.name,
    buckets: group.buckets.map((bucket) => ({
      id: bucket.id,
      name: bucket.name,
      window: bucket.window,
      remainingFraction: clampFraction(bucket.remaining_fraction),
      resetTime: normalizeResetTime(bucket.reset_time),
    })),
  }));

  return {
    fetchedAt: fetchedAtIso,
    groups,
  };
}

/**
 * TTL-cached wrapper around official `agy` CLI subcommands (`models`, `usage --json`, `--version`).
 */
export class AgyCliService {
  private readonly agyExecutable: string;
  private readonly execFileImpl: ExecFileImpl;
  private readonly modelsTtlMs: number;
  private readonly quotaTtlMs: number;
  private readonly versionTtlMs: number;
  private readonly swrMaxStaleMs: number;
  private readonly commandTimeoutMs: number;
  private readonly now: () => number;

  private modelsCache: CacheEntry<ModelOption[]> | null = null;
  private quotaCache: CacheEntry<QuotaSnapshot> | null = null;
  private versionCache: CacheEntry<string | null> | null = null;

  private modelsInFlight: Promise<ModelOption[]> | null = null;
  private quotaInFlight: Promise<QuotaSnapshot> | null = null;
  private versionInFlight: Promise<string | null> | null = null;

  public constructor(options: AgyCliServiceOptions = {}) {
    this.agyExecutable =
      options.agyExecutable ??
      (options.execFileImpl ? "agy" : resolveAgyExecutable("agy"));
    this.execFileImpl = options.execFileImpl ?? defaultExecFileImpl;
    this.modelsTtlMs = options.modelsTtlMs ?? 60_000;
    this.quotaTtlMs = options.quotaTtlMs ?? 30_000;
    this.versionTtlMs = options.versionTtlMs ?? 300_000;
    this.swrMaxStaleMs = options.swrMaxStaleMs ?? 0;
    this.commandTimeoutMs = options.commandTimeoutMs ?? 30_000;
    this.now = options.now ?? (() => Date.now());
  }

  public warmup(): void {
    void this.listModels().catch(() => undefined);
    void this.getQuota().catch(() => undefined);
    void this.getAgyVersion().catch(() => undefined);
  }

  private isFresh<T>(
    entry: CacheEntry<T> | null,
    ttlMs: number,
  ): entry is CacheEntry<T> {
    return entry !== null && this.now() - entry.fetchedAtMs < ttlMs;
  }

  private isUsableStale<T>(
    entry: CacheEntry<T> | null,
    ttlMs: number,
  ): entry is CacheEntry<T> {
    return (
      this.swrMaxStaleMs > 0 &&
      entry !== null &&
      this.now() - entry.fetchedAtMs < ttlMs + this.swrMaxStaleMs
    );
  }

  public async listModels(forceRefresh = false): Promise<ModelOption[]> {
    if (!forceRefresh && this.isFresh(this.modelsCache, this.modelsTtlMs)) {
      return this.modelsCache.value;
    }
    if (!forceRefresh && this.isUsableStale(this.modelsCache, this.modelsTtlMs)) {
      void this.refreshModels().catch(() => undefined);
      return this.modelsCache.value;
    }
    if (!forceRefresh && this.modelsInFlight) {
      return this.modelsInFlight;
    }
    return this.refreshModels(forceRefresh);
  }

  private async refreshModels(forceRefresh = false): Promise<ModelOption[]> {
    if (!forceRefresh && this.modelsInFlight) {
      return this.modelsInFlight;
    }

    const promise = (async () => {
      const { stdout } = await this.execFileImpl(
        this.agyExecutable,
        ["models"],
        {
          shell: false,
          timeout: this.commandTimeoutMs,
          windowsHide: true,
        },
      );
      const models = parseAgyModelsOutput(stdout);
      this.modelsCache = {
        value: models,
        fetchedAtMs: this.now(),
      };
      return models;
    })();

    if (!forceRefresh) {
      this.modelsInFlight = promise;
    }
    try {
      return await promise;
    } finally {
      if (this.modelsInFlight === promise) {
        this.modelsInFlight = null;
      }
    }
  }

  public async getQuota(forceRefresh = false): Promise<QuotaSnapshot> {
    if (!forceRefresh && this.isFresh(this.quotaCache, this.quotaTtlMs)) {
      return this.quotaCache.value;
    }
    if (!forceRefresh && this.isUsableStale(this.quotaCache, this.quotaTtlMs)) {
      void this.refreshQuota().catch(() => undefined);
      return this.quotaCache.value;
    }
    if (!forceRefresh && this.quotaInFlight) {
      return this.quotaInFlight;
    }
    return this.refreshQuota(forceRefresh);
  }

  private async refreshQuota(forceRefresh = false): Promise<QuotaSnapshot> {
    if (!forceRefresh && this.quotaInFlight) {
      return this.quotaInFlight;
    }

    const promise = (async () => {
      const { stdout } = await this.execFileImpl(
        this.agyExecutable,
        ["usage", "--json"],
        {
          shell: false,
          timeout: this.commandTimeoutMs,
          windowsHide: true,
        },
      );
      const fetchedAtMs = this.now();
      const snapshot = parseAgyUsageJson(
        stdout,
        new Date(fetchedAtMs).toISOString(),
      );
      this.quotaCache = {
        value: snapshot,
        fetchedAtMs,
      };
      return snapshot;
    })();

    if (!forceRefresh) {
      this.quotaInFlight = promise;
    }
    try {
      return await promise;
    } finally {
      if (this.quotaInFlight === promise) {
        this.quotaInFlight = null;
      }
    }
  }

  public async getAgyVersion(forceRefresh = false): Promise<string | null> {
    if (!forceRefresh && this.isFresh(this.versionCache, this.versionTtlMs)) {
      return this.versionCache.value;
    }
    if (!forceRefresh && this.versionInFlight) {
      return this.versionInFlight;
    }

    const promise = (async () => {
      try {
        const { stdout } = await this.execFileImpl(
          this.agyExecutable,
          ["--version"],
          {
            shell: false,
            timeout: this.commandTimeoutMs,
            windowsHide: true,
          },
        );
        const version = stdout.trim();
        const normalized = version.length > 0 ? version : null;
        this.versionCache = {
          value: normalized,
          fetchedAtMs: this.now(),
        };
        return normalized;
      } catch {
        // Negative-cache CLI version lookup failure briefly (60s) to avoid repeated spawns
        this.versionCache = {
          value: null,
          fetchedAtMs: this.now() - Math.max(0, this.versionTtlMs - 60_000),
        };
        return null;
      }
    })();

    if (!forceRefresh) {
      this.versionInFlight = promise;
    }
    try {
      return await promise;
    } finally {
      if (this.versionInFlight === promise) {
        this.versionInFlight = null;
      }
    }
  }
}
