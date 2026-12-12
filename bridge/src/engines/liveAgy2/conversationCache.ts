import crypto from "node:crypto";
import fs from "node:fs/promises";
import path from "node:path";
import type { ConversationSummary } from "../types.js";
import type {
  ConversationServiceClient,
  ListConversationsInput,
} from "./conversationClient.js";

export interface ConversationDeltaEvent {
  readonly upserted: readonly ConversationSummary[];
  readonly deletedIds: readonly string[];
}

export interface ConversationCacheOptions {
  readonly cacheFilePath: string;
  readonly pageSize?: number | undefined;
  readonly maxPages?: number | undefined;
  readonly staleAfterMs?: number | undefined;
  readonly backgroundIntervalMs?: number | undefined;
  readonly deepRefreshIntervalMs?: number | undefined;
  readonly saveDebounceMs?: number | undefined;
  readonly onDelta?: ((delta: ConversationDeltaEvent) => void) | undefined;
  readonly onLog?:
    | ((level: "info" | "warn", msg: string, meta?: Record<string, unknown>) => void)
    | undefined;
}

interface DiskSnapshot {
  readonly updatedAtMs: number;
  readonly conversations: readonly ConversationSummary[];
}

const DEFAULT_PAGE_SIZE = 20;
const DEFAULT_MAX_PAGES = 8;
const DEFAULT_STALE_AFTER_MS = 15_000;
const DEFAULT_BACKGROUND_INTERVAL_MS = 25_000;
const DEFAULT_DEEP_REFRESH_INTERVAL_MS = 10 * 60_000;
const DEFAULT_SAVE_DEBOUNCE_MS = 2_000;
const TOMBSTONE_TTL_MS = 5 * 60_000;
const LOCAL_CURSOR_PREFIX = "cache:";

function summariesEqual(a: ConversationSummary | undefined, b: ConversationSummary): boolean {
  if (!a) {
    return false;
  }
  return (
    a.id === b.id &&
    a.engine === b.engine &&
    a.projectId === b.projectId &&
    a.title === b.title &&
    a.summary === b.summary &&
    a.runState === b.runState &&
    a.pinned === b.pinned &&
    a.starred === b.starred &&
    a.archived === b.archived &&
    a.createdAt === b.createdAt &&
    a.updatedAt === b.updatedAt
  );
}

/**
 * Single-flight progressive cache for Antigravity 2.0 `ConversationService.ListConversations`.
 *
 * Key optimizations over naive polling:
 * 1. Decouples fast Page-1 Head Refresh (every 25s / on-demand) from rare Deep Backfill (startup + 10m),
 *    reducing Language Server RPC pressure by ~8x while surfacing new Desktop chats promptly.
 * 2. Protects concurrent local mutations (`upsert`/`remove`) with timestamps & tombstones so slow sweeps
 *    never revert renames/pins or resurrect deleted conversations.
 * 3. Diffs every `upsert()` and serializes/debounces atomic disk writes with `.tmp` cleanup.
 * 4. Emits structural `onDelta` callbacks whenever entries change, powering live WS sidebar sync.
 */
export class ConversationCache {
  private readonly cacheFilePath: string;
  private readonly pageSize: number;
  private readonly maxPages: number;
  private readonly staleAfterMs: number;
  private readonly backgroundIntervalMs: number;
  private readonly deepRefreshIntervalMs: number;
  private readonly saveDebounceMs: number;
  private readonly deltaListeners = new Set<(delta: ConversationDeltaEvent) => void>();
  private readonly onLog:
    | ((level: "info" | "warn", msg: string, meta?: Record<string, unknown>) => void)
    | undefined;

  private itemsById = new Map<string, ConversationSummary>();
  private readonly localMutatedAtById = new Map<string, number>();
  private readonly deletedTombstones = new Map<string, number>();

  private lastRefreshedAtMs = 0;
  private lastDeepRefreshedAtMs = 0;
  private hasLoadedAny = false;
  private lastError: unknown = null;

  private activeRefreshPromise: Promise<void> | null = null;
  private activeHeadRefreshPromise: Promise<void> | null = null;
  private activeFirstPagePromise: Promise<void> | null = null;
  private intervalTimer: NodeJS.Timeout | null = null;
  private saveDebounceTimer: NodeJS.Timeout | null = null;
  private diskDirty = false;
  private writeQueue: Promise<void> = Promise.resolve();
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
    this.deepRefreshIntervalMs =
      options.deepRefreshIntervalMs ?? DEFAULT_DEEP_REFRESH_INTERVAL_MS;
    this.saveDebounceMs = options.saveDebounceMs ?? DEFAULT_SAVE_DEBOUNCE_MS;
    if (options.onDelta) {
      this.deltaListeners.add(options.onDelta);
    }
    this.onLog = options.onLog;
  }

  public onDelta(listener: (delta: ConversationDeltaEvent) => void): () => void {
    this.deltaListeners.add(listener);
    return () => {
      this.deltaListeners.delete(listener);
    };
  }

  public async loadFromDisk(): Promise<void> {
    try {
      const raw = await fs.readFile(this.cacheFilePath, "utf8");
      const parsed = JSON.parse(raw) as Partial<DiskSnapshot>;
      if (Array.isArray(parsed.conversations) && parsed.conversations.length > 0) {
        const nextMap = new Map<string, ConversationSummary>();
        for (const item of parsed.conversations) {
          if (item && typeof item.id === "string") {
            // Normalize stale persisted RUNNING states on cold boot until verified live
            const normalized: ConversationSummary =
              item.runState === "RUN_STATE_RUNNING" || item.runState === "RUN_STATE_CANCELLING"
                ? { ...item, runState: "RUN_STATE_IDLE" }
                : item;
            nextMap.set(normalized.id, normalized);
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
    // Initial cold/warm deep sweep to fill full workspace history once
    void this.triggerBackgroundRefresh();
    if (this.intervalTimer === null) {
      this.intervalTimer = setInterval(() => {
        if (this.stopped) {
          return;
        }
        const deepDue =
          this.lastDeepRefreshedAtMs === 0 ||
          Date.now() - this.lastDeepRefreshedAtMs >= this.deepRefreshIntervalMs;
        if (deepDue) {
          void this.triggerBackgroundRefresh();
        } else {
          void this.triggerHeadRefresh();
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
    if (this.saveDebounceTimer !== null) {
      clearTimeout(this.saveDebounceTimer);
      this.saveDebounceTimer = null;
    }
  }

  public async flush(): Promise<void> {
    if (this.saveDebounceTimer !== null) {
      clearTimeout(this.saveDebounceTimer);
      this.saveDebounceTimer = null;
    }
    if (this.diskDirty) {
      await this.enqueueDiskSave();
    } else {
      await this.writeQueue;
    }
  }

  /**
   * Fast Page-1 refresh that surfaces new/updated Desktop chats without saturating LS
   * with an 8-page crawl. Runs independently of rare deep backfills.
   */
  public triggerHeadRefresh(): Promise<void> {
    if (this.activeHeadRefreshPromise) {
      return this.activeHeadRefreshPromise;
    }

    const startedAtMs = Date.now();
    const run = (async () => {
      try {
        const response = await this.client.listConversations({
          includeArchived: false,
          pageSize: this.pageSize,
        });

        if (this.stopped) {
          return;
        }

        const upserted: ConversationSummary[] = [];
        for (const item of response.conversations) {
          if (this.shouldSkipRemoteOverLocal(item.id, startedAtMs)) {
            continue;
          }
          const prev = this.itemsById.get(item.id);
          if (!summariesEqual(prev, item)) {
            this.itemsById.set(item.id, item);
            upserted.push(item);
          }
        }

        this.hasLoadedAny = true;
        this.lastError = null;
        this.lastRefreshedAtMs = Date.now();

        if (upserted.length > 0) {
          this.scheduleDiskSave();
          this.emitDelta({ upserted, deletedIds: [] });
        }
      } catch (err) {
        this.lastError = err;
        this.onLog?.("warn", "Conversation cache head refresh failed", {
          error: err instanceof Error ? err.message : String(err),
        });
      } finally {
        this.activeHeadRefreshPromise = null;
      }
    })();

    this.activeHeadRefreshPromise = run;
    return run;
  }

  /**
   * Full multi-page progressive sweep (used on startup backfill and periodic deep reconciliation).
   */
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
    this.activeFirstPagePromise.catch(() => undefined);

    const sweepStartedAtMs = Date.now();
    const run = (async () => {
      const collected = new Map<string, ConversationSummary>();
      let pageToken: string | undefined;
      let reachedEnd = false;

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

          const pageUpserted: ConversationSummary[] = [];
          for (const item of response.conversations) {
            if (this.shouldSkipRemoteOverLocal(item.id, sweepStartedAtMs)) {
              const local = this.itemsById.get(item.id);
              if (local) {
                collected.set(item.id, local);
              }
              continue;
            }
            collected.set(item.id, item);
            const prev = this.itemsById.get(item.id);
            if (!summariesEqual(prev, item)) {
              this.itemsById.set(item.id, item);
              pageUpserted.push(item);
            }
          }

          this.hasLoadedAny = true;
          this.lastError = null;

          if (pageUpserted.length > 0) {
            this.emitDelta({ upserted: pageUpserted, deletedIds: [] });
          }

          if (page === 0) {
            this.lastRefreshedAtMs = Date.now();
            this.scheduleDiskSave();
            resolveFirstPage();
            this.onLog?.("info", "Conversation cache Page 1 ready", {
              count: this.itemsById.size,
            });
          }

          if (!response.nextPageToken || response.conversations.length === 0) {
            reachedEnd = true;
            break;
          }
          pageToken = response.nextPageToken;
        }

        // Reconcile deletions and concurrent mutations cleanly without clobbering local state
        if (collected.size > 0 && !this.stopped) {
          const deletedIds: string[] = [];
          for (const [id, existing] of this.itemsById) {
            const mutatedAt = this.localMutatedAtById.get(id) ?? 0;
            if (collected.has(id)) {
              if (mutatedAt >= sweepStartedAtMs && !this.deletedTombstones.has(id)) {
                collected.set(id, existing);
              }
              continue;
            }
            const preserveLocal =
              mutatedAt >= sweepStartedAtMs ||
              existing.runState === "RUN_STATE_RUNNING" ||
              !reachedEnd;
            if (preserveLocal && !this.deletedTombstones.has(id)) {
              collected.set(id, existing);
            } else {
              deletedIds.push(id);
            }
          }

          // Re-check any tombstone added while sweep ran
          for (const [deletedId, deletedAt] of this.deletedTombstones) {
            if (deletedAt >= sweepStartedAtMs && collected.delete(deletedId)) {
              if (!deletedIds.includes(deletedId)) {
                deletedIds.push(deletedId);
              }
            }
          }

          this.itemsById = collected;
          this.lastRefreshedAtMs = Date.now();
          this.lastDeepRefreshedAtMs = this.lastRefreshedAtMs;
          this.pruneOldTracking();
          await this.enqueueDiskSave();

          if (deletedIds.length > 0) {
            this.emitDelta({ upserted: [], deletedIds });
          }
          this.onLog?.("info", "Conversation cache sweep complete", {
            count: this.itemsById.size,
            deleted: deletedIds.length,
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
    // Pass-through for explicit archived views or upstream (non-cache) pagination tokens
    if (
      input.includeArchived === true ||
      (input.pageToken && !input.pageToken.startsWith(LOCAL_CURSOR_PREFIX))
    ) {
      return this.client.listConversations(input);
    }

    const isStale = Date.now() - this.lastRefreshedAtMs > this.staleAfterMs;
    if (!this.hasLoadedAny) {
      void this.triggerBackgroundRefresh();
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
      // Fast Page-1 head refresh even if a deep sweep ran earlier
      void this.triggerHeadRefresh();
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

    // If a specific project has zero items in our bounded cache and we haven't seen it,
    // query upstream directly once so older project conversations are never invisible.
    if (input.projectId && all.length === 0 && !input.pageToken && this.lastDeepRefreshedAtMs === 0) {
      try {
        const direct = await this.client.listConversations({
          projectId: input.projectId,
          includeArchived: false,
          pageSize: input.pageSize ?? 30,
        });
        for (const item of direct.conversations) {
          this.itemsById.set(item.id, item);
        }
        return direct;
      } catch {
        // Fall back to cached empty result if upstream fails
      }
    }

    const limit = input.pageSize ?? 50;
    const offset = input.pageToken?.startsWith(LOCAL_CURSOR_PREFIX)
      ? Math.max(0, Number.parseInt(input.pageToken.slice(LOCAL_CURSOR_PREFIX.length), 10) || 0)
      : 0;
    const slice = all.slice(offset, offset + limit);
    const nextOffset = offset + slice.length;
    const nextPageToken =
      nextOffset < all.length ? `${LOCAL_CURSOR_PREFIX}${nextOffset}` : null;

    return {
      conversations: slice,
      nextPageToken,
    };
  }

  public getCached(conversationId: string): ConversationSummary | undefined {
    return this.itemsById.get(conversationId);
  }

  public upsert(summary: ConversationSummary, options?: { readonly localMutation?: boolean }): boolean {
    const prev = this.itemsById.get(summary.id);
    if (options?.localMutation) {
      this.deletedTombstones.delete(summary.id);
      this.localMutatedAtById.set(summary.id, Date.now());
    }
    if (summariesEqual(prev, summary)) {
      return false;
    }
    this.itemsById.set(summary.id, summary);
    this.hasLoadedAny = true;
    this.scheduleDiskSave();
    this.emitDelta({ upserted: [summary], deletedIds: [] });
    return true;
  }

  public remove(conversationId: string): void {
    const now = Date.now();
    this.deletedTombstones.set(conversationId, now);
    this.localMutatedAtById.delete(conversationId);
    if (this.itemsById.delete(conversationId)) {
      this.scheduleDiskSave();
      this.emitDelta({ upserted: [], deletedIds: [conversationId] });
    }
  }

  public getLastError(): unknown {
    return this.lastError;
  }

  public size(): number {
    return this.itemsById.size;
  }

  private shouldSkipRemoteOverLocal(conversationId: string, sweepStartedAtMs: number): boolean {
    const deletedAt = this.deletedTombstones.get(conversationId);
    if (deletedAt !== undefined && deletedAt >= sweepStartedAtMs) {
      return true;
    }
    const mutatedAt = this.localMutatedAtById.get(conversationId);
    if (mutatedAt !== undefined && mutatedAt >= sweepStartedAtMs) {
      return true;
    }
    return false;
  }

  private pruneOldTracking(): void {
    const cutoff = Date.now() - TOMBSTONE_TTL_MS;
    for (const [id, ts] of this.deletedTombstones) {
      if (ts < cutoff) {
        this.deletedTombstones.delete(id);
      }
    }
    for (const [id, ts] of this.localMutatedAtById) {
      if (ts < cutoff) {
        this.localMutatedAtById.delete(id);
      }
    }
  }

  private scheduleDiskSave(): void {
    this.diskDirty = true;
    if (this.stopped) {
      return;
    }
    if (this.saveDebounceTimer !== null) {
      return;
    }
    this.saveDebounceTimer = setTimeout(() => {
      this.saveDebounceTimer = null;
      if (!this.stopped && this.diskDirty) {
        void this.enqueueDiskSave().catch(() => undefined);
      }
    }, this.saveDebounceMs);
    this.saveDebounceTimer.unref();
  }

  private enqueueDiskSave(): Promise<void> {
    this.diskDirty = false;
    const nextWrite = this.writeQueue.then(async () => {
      await this.saveToDiskNow();
    });
    this.writeQueue = nextWrite.catch(() => undefined);
    return nextWrite;
  }

  private async saveToDiskNow(): Promise<void> {
    const snapshot: DiskSnapshot = {
      updatedAtMs: this.lastRefreshedAtMs || Date.now(),
      conversations: Array.from(this.itemsById.values()),
    };
    await fs.mkdir(path.dirname(this.cacheFilePath), { recursive: true });
    const tmpPath = `${this.cacheFilePath}.${process.pid}.${crypto.randomBytes(6).toString("hex")}.tmp`;
    try {
      await fs.writeFile(tmpPath, JSON.stringify(snapshot), "utf8");
      await fs.rename(tmpPath, this.cacheFilePath);
    } catch (err) {
      await fs.rm(tmpPath, { force: true }).catch(() => undefined);
      throw err;
    }
  }

  private emitDelta(delta: ConversationDeltaEvent): void {
    if (delta.upserted.length === 0 && delta.deletedIds.length === 0) {
      return;
    }
    for (const listener of this.deltaListeners) {
      try {
        listener(delta);
      } catch {
        // Isolate subscriber errors
      }
    }
  }
}
