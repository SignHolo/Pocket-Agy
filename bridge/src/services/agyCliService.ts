import { execFile } from "node:child_process";
import { promisify } from "node:util";
import { z } from "zod";

const execFileAsync = promisify(execFile);

export interface ModelOption {
  readonly id: string;
  readonly displayName: string;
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

export function parseAgyModelsOutput(stdout: string): ModelOption[] {
  const models: ModelOption[] = [];
  for (const rawLine of stdout.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line) {
      continue;
    }
    const tabIndex = line.indexOf("\t");
    if (tabIndex <= 0) {
      continue;
    }
    const id = line.slice(0, tabIndex).trim();
    const displayName = line.slice(tabIndex + 1).trim();
    if (!id || !displayName) {
      continue;
    }
    models.push({
      id,
      displayName,
      availableOnLiveAgy2: true,
      availableOnAcp: !id.startsWith("claude-"),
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
  private readonly commandTimeoutMs: number;
  private readonly now: () => number;

  private modelsCache: CacheEntry<ModelOption[]> | null = null;
  private quotaCache: CacheEntry<QuotaSnapshot> | null = null;
  private versionCache: CacheEntry<string | null> | null = null;

  private modelsInFlight: Promise<ModelOption[]> | null = null;
  private quotaInFlight: Promise<QuotaSnapshot> | null = null;
  private versionInFlight: Promise<string | null> | null = null;

  public constructor(options: AgyCliServiceOptions = {}) {
    this.agyExecutable = options.agyExecutable ?? "agy";
    this.execFileImpl = options.execFileImpl ?? defaultExecFileImpl;
    this.modelsTtlMs = options.modelsTtlMs ?? 60_000;
    this.quotaTtlMs = options.quotaTtlMs ?? 30_000;
    this.versionTtlMs = options.versionTtlMs ?? 300_000;
    this.commandTimeoutMs = options.commandTimeoutMs ?? 30_000;
    this.now = options.now ?? (() => Date.now());
  }

  private isFresh<T>(
    entry: CacheEntry<T> | null,
    ttlMs: number,
  ): entry is CacheEntry<T> {
    return entry !== null && this.now() - entry.fetchedAtMs < ttlMs;
  }

  public async listModels(forceRefresh = false): Promise<ModelOption[]> {
    if (!forceRefresh && this.isFresh(this.modelsCache, this.modelsTtlMs)) {
      return this.modelsCache.value;
    }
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
