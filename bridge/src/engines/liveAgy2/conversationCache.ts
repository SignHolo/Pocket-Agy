import crypto from "node:crypto";
import fs from "node:fs/promises";
import path from "node:path";
import type { ConversationSummary } from "../types.js";
import type {
  ConversationServiceClient,
  ListConversationsInput,
} from "./conversationClient.js";

export interface ConversationCacheOptions {
  readonly cacheFilePath: string;
  readonly pageSize?: number | undefined;
  readonly maxPages?: number | undefined;
  readonly staleAfterMs?: number | undefined;
  readonly backgroundIntervalMs?: number | undefined;
  readonly onLog?: ((level: "info" | "warn", msg: string, meta?: Record<string, unknown>) => void) | undefined;
}

interface DiskSnapshot {
  readonly updatedAtMs: number;
  readonly conversations: readonly ConversationSummary[];
}

const DEFAULT_PAGE_SIZE = 20;
const DEFAULT_MAX_PAGES = 8;
const DEFAULT_STALE_AFTER_MS = 30_000;
const DEFAULT_BACKGROUND_INTERVAL_MS = 60_000;

/**
 * Single-flight progressive cache for Antigravity 2.0 `ConversationService.ListConversations`.
 *
 * Antigravity's `ListConversations` can take ~12s per 20-item page on large workspaces.
 * This cache:
 * 1. Loads a disk snapshot at startup so mobile clients get instant (<5ms) session history.
 * 2. Runs a single-flight progressive sweep (`pageSize=20`, up to `maxPages` pages),
 *    updating memory after every page so cold starts return Page 1 quickly instead of timing out.
 * 3. Never issues overlapping concurrent `ListConversations` calls against the Language Server.
 */
export class ConversationCache {
  private readonly cacheFilePath: string;
  private readonly pageSize: number;
  private readonly maxPages: number;
  private readonly staleAfterMs: number;
  private readonly backgroundIntervalMs: number;
  private readonly onLog:
    | ((level: "info" | "warn", msg: string, meta?: Record<string, unknown>) => void)
    | undefined;

  private itemsById = new Map<string, ConversationSummary>();
  private lastRefreshedAtMs = 0;
  private hasLoadedAny = false;
  private lastError: unknown = null;

  private activeRefreshPromise: Promise<void> | null = null;
  private activeFirstPagePromise: Promise<void> | null = null;
  private intervalTimer: NodeJS.Timeout | null = null;
  private stopped = false;

  public constructor(
    private readonly client: ConversationServiceClient,
    options: ConversationCacheOptions,
  ) {
    this.cacheFilePath = options.cacheFilePath;
    this.pageSize = options.pageSize ?? DEFAULT_PAGE_SIZE;
    this.maxPages = options.maxPages ?? DEFAULT_MAX_PAGES;
    this.staleAfterMs = options.staleAfterMs ?? DEFAULT_STALE_AFTER_MS;
    this.backgroundIntervalMs =
      options.backgroundIntervalMs ?? DEFAULT_BACKGROUND_INTERVAL_MS;
    this.onLog = options.onLog;
  }

  public async loadFromDisk(): Promise<void> {
    try {
      const raw = await fs.readFile(this.cacheFilePath, "utf8");
      const parsed = JSON.parse(raw) as Partial<DiskSnapshot>;
      if (Array.isArray(parsed.conversations) && parsed.conversations.length > 0) {
        const nextMap = new Map<string, ConversationSummary>();
        for (const item of parsed.conversations) {
          if (item && typeof item.id === "string") {
            nextMap.set(item.id, item);
          }
        }
        if (nextMap.size > 0) {
          this.itemsById = nextMap;
          this.hasLoadedAny = true;
          this.lastRefreshedAtMs =
            typeof parsed.updatedAtMs === "number" ? parsed.updatedAtMs : 0;
          this.onLog?.("info", "Loaded conversation cache snapshot from disk", {
            count: nextMap.size,
          });
        }
      }
    } catch {
      // Missing or unreadable cache file is harmless on first boot
    }
  }

  public startBackgroundSync(): void {
    this.stopped = false;
    this.triggerBackgroundRefresh();
    if (this.intervalTimer === null) {
      this.intervalTimer = setInterval(() => {
        if (!this.stopped) {
          this.triggerBackgroundRefresh();
        }
      }, this.backgroundIntervalMs);
      this.intervalTimer.unref();
    }
  }

  public stopBackgroundSync(): void {
    this.stopped = true;
    if (this.intervalTimer !== null) {
      clearInterval(this.intervalTimer);
      this.intervalTimer = null;
    }
  }

  public triggerBackgroundRefresh(): Promise<void> {
    if (this.activeRefreshPromise) {
      return this.activeRefreshPromise;
    }

    let resolveFirstPage!: () => void;
    let rejectFirstPage!: (err: unknown) => void;
    let firstPageSettled = false;

    this.activeFirstPagePromise = new Promise<void>((resolve, reject) => {
      resolveFirstPage = () => {
        if (!firstPageSettled) {
          firstPageSettled = true;
          resolve();
        }
      };
      rejectFirstPage = (err: unknown) => {
        if (!firstPageSettled) {
          firstPageSettled = true;
          reject(err);
        }
      };
    });
    // Prevent unhandled rejection when caller does not await firstPagePromise directly
    this.activeFirstPagePromise.catch(() => undefined);

    const run = (async () => {
      const collected = new Map<string, ConversationSummary>();
      let pageToken: string | undefined;

      try {
        for (let page = 0; page < this.maxPages; page += 1) {
          if (this.stopped) {
            break;
          }
          const response = await this.client.listConversations({
            includeArchived: false,
            pageSize: this.pageSize,
            pageToken,
          });

          for (const item of response.conversations) {
            collected.set(item.id, item);
            this.itemsById.set(item.id, item);
          }

          this.hasLoadedAny = true;
          this.lastError = null;

          if (page === 0) {
            this.lastRefreshedAtMs = Date.now();
            resolveFirstPage();
            this.onLog?.("info", "Conversation cache Page 1 ready", {
              count: this.itemsById.size,
            });
          }

          if (!response.nextPageToken || response.conversations.length === 0) {
            break;
          }
          pageToken = response.nextPageToken;
        }

        // Replace stale entries only when we completed at least Page 1 cleanly
        if (collected.size > 0 && !this.stopped) {
          // Keep any conversations still newer or explicitly created during the sweep
          for (const [id, existing] of this.itemsById) {
            if (!collected.has(id) && existing.runState === "RUN_STATE_RUNNING") {
              collected.set(id, existing);
            }
          }
          this.itemsById = collected;
          this.lastRefreshedAtMs = Date.now();
          await this.saveToDisk();
          this.onLog?.("info", "Conversation cache sweep complete", {
            count: this.itemsById.size,
          });
        }

        resolveFirstPage();
      } catch (err) {
        this.lastError = err;
        this.onLog?.("warn", "Conversation cache refresh failed", {
          error: err instanceof Error ? err.message : String(err),
        });
        rejectFirstPage(err);
      } finally {
        this.activeRefreshPromise = null;
        this.activeFirstPagePromise = null;
      }
    })();

    this.activeRefreshPromise = run;
    return run;
  }

  public async listConversations(
    input: ListConversationsInput = {},
  ): Promise<{ conversations: ConversationSummary[]; nextPageToken: string | null }> {
    // Pass-through for explicit archived views or explicit upstream pagination tokens
    if (input.includeArchived === true || input.pageToken) {
      return this.client.listConversations(input);
    }

    const isStale = Date.now() - this.lastRefreshedAtMs > this.staleAfterMs;
    if (!this.hasLoadedAny) {
      this.triggerBackgroundRefresh();
      if (this.activeFirstPagePromise) {
        try {
          await this.activeFirstPagePromise;
        } catch (err) {
          if (!this.hasLoadedAny) {
            throw err;
          }
        }
      }
    } else if (isStale) {
      this.triggerBackgroundRefresh();
    }

    const all = Array.from(this.itemsById.values())
      .filter((item) => !item.archived)
      .filter((item) => (input.projectId ? item.projectId === input.projectId : true))
      .sort((a, b) => {
        if (a.pinned !== b.pinned) {
          return a.pinned ? -1 : 1;
        }
        return b.updatedAt.localeCompare(a.updatedAt);
      });

    const limit = input.pageSize ?? 50;
    return {
      conversations: all.slice(0, limit),
      nextPageToken: null,
    };
  }

  public upsert(summary: ConversationSummary): void {
    this.itemsById.set(summary.id, summary);
    this.hasLoadedAny = true;
    void this.saveToDisk().catch(() => undefined);
  }

  public remove(conversationId: string): void {
    if (this.itemsById.delete(conversationId)) {
      void this.saveToDisk().catch(() => undefined);
    }
  }

  public getLastError(): unknown {
    return this.lastError;
  }

  public size(): number {
    return this.itemsById.size;
  }

  private async saveToDisk(): Promise<void> {
    const snapshot: DiskSnapshot = {
      updatedAtMs: this.lastRefreshedAtMs || Date.now(),
      conversations: Array.from(this.itemsById.values()),
    };
    await fs.mkdir(path.dirname(this.cacheFilePath), { recursive: true });
    const tmpPath = `${this.cacheFilePath}.${crypto.randomBytes(6).toString("hex")}.tmp`;
    await fs.writeFile(tmpPath, JSON.stringify(snapshot), "utf8");
    await fs.rename(tmpPath, this.cacheFilePath);
  }
}
