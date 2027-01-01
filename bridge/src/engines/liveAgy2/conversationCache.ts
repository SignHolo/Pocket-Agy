import crypto from "node:crypto";
import fsSync from "node:fs";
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
  readonly brainDir?: string | undefined;
  readonly pageSize?: number | undefined;
  readonly maxPages?: number | undefined;
  readonly staleAfterMs?: number | undefined;
  readonly backgroundIntervalMs?: number | undefined;
  readonly deepRefreshIntervalMs?: number | undefined;
  readonly saveDebounceMs?: number | undefined;
  readonly hasActiveClients?: (() => boolean) | undefined;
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
const DEFAULT_MAX_PAGES = 4;
const DEFAULT_STALE_AFTER_MS = 60_000;
const DEFAULT_BACKGROUND_INTERVAL_MS = 90_000;
const DEFAULT_RUNNING_RECONCILE_INTERVAL_MS = 12_000;
const MAX_RUNNING_RECONCILE_PER_TICK = 4;
const MAX_RECENT_BRAIN_DISCOVERY = 8;
const MAX_BRAIN_STAT_CONCURRENCY = 8;
const BRAIN_FALLBACK_SCAN_EVERY_TICKS = 5;
const DEFAULT_DEEP_REFRESH_INTERVAL_MS = 20 * 60_000;
const DEFAULT_SAVE_DEBOUNCE_MS = 2_000;
const TOMBSTONE_TTL_MS = 5 * 60_000;
const LOCAL_CURSOR_PREFIX = "cache:";
const UUID_CONVO_ID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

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
  private readonly brainDir: string | undefined;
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

  private readonly itemsById = new Map<string, ConversationSummary>();
  private readonly localMutatedAtById = new Map<string, number>();
  private readonly deletedTombstones = new Map<string, number>();
  private readonly brainCheckedMtimeById = new Map<string, number>();
  private readonly dirtyBrainIds = new Set<string>();
  private hasActiveClientsFn: () => boolean;
  private brainWatcher: fsSync.FSWatcher | null = null;
  private brainInitialScanDone = false;
  private reconcileTickCount = 0;
  private reachedEndOnLastDeepSweep = false;

  private lastRefreshedAtMs = 0;
  private lastDeepRefreshedAtMs = 0;
  private hasLoadedAny = false;
  private lastError: unknown = null;
  private consecutiveListFailures = 0;

  private activeRefreshPromise: Promise<void> | null = null;
  private activeHeadRefreshPromise: Promise<void> | null = null;
  private activeFirstPagePromise: Promise<void> | null = null;
  private intervalTimer: NodeJS.Timeout | null = null;
  private runningReconcileTimer: NodeJS.Timeout | null = null;
  private runningReconcileInFlight = false;
  private saveDebounceTimer: NodeJS.Timeout | null = null;
  private diskDirty = false;
  private writeQueue: Promise<void> = Promise.resolve();
  private stopped = false;

  public constructor(
    private readonly client: ConversationServiceClient,
    options: ConversationCacheOptions,
  ) {
    this.cacheFilePath = options.cacheFilePath;
    this.brainDir = options.brainDir;
    this.pageSize = options.pageSize ?? DEFAULT_PAGE_SIZE;
    this.maxPages = options.maxPages ?? DEFAULT_MAX_PAGES;
    this.staleAfterMs = options.staleAfterMs ?? DEFAULT_STALE_AFTER_MS;
    this.backgroundIntervalMs =
      options.backgroundIntervalMs ?? DEFAULT_BACKGROUND_INTERVAL_MS;
    this.deepRefreshIntervalMs =
      options.deepRefreshIntervalMs ?? DEFAULT_DEEP_REFRESH_INTERVAL_MS;
    this.saveDebounceMs = options.saveDebounceMs ?? DEFAULT_SAVE_DEBOUNCE_MS;
    this.hasActiveClientsFn = options.hasActiveClients ?? (() => true);
    if (options.onDelta) {
      this.deltaListeners.add(options.onDelta);
    }
    this.onLog = options.onLog;
  }

  public setHasActiveClientsProvider(fn: () => boolean): void {
    this.hasActiveClientsFn = fn;
  }

  public isCompleteActiveSnapshot(): boolean {
    return this.reachedEndOnLastDeepSweep;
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
          this.itemsById.clear();
          for (const [k, v] of nextMap) {
            this.itemsById.set(k, v);
          }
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
    this.startBrainWatcher();
    // Fast targeted sync of recently modified brain conversations via lightweight single-ID GetConversation
    // first so today's Desktop sessions appear immediately without waiting for a heavy ListConversations scan.
    void this.reconcileRunningAndRecent().finally(() => {
      if (this.stopped) return;
      if (this.hasLoadedAny) {
        this.lastDeepRefreshedAtMs = Date.now();
        void this.triggerHeadRefresh().finally(() => this.scheduleNextListCycle());
      } else {
        void this.triggerBackgroundRefresh().finally(() => this.scheduleNextListCycle());
      }
    });

    if (this.runningReconcileTimer === null) {
      this.runningReconcileTimer = setInterval(() => {
        if (this.stopped) {
          return;
        }
        if (!this.hasActiveClientsFn() && !this.hasAnyRunningConversation()) {
          return;
        }
        void this.reconcileRunningAndRecent();
      }, DEFAULT_RUNNING_RECONCILE_INTERVAL_MS);
      this.runningReconcileTimer.unref();
    }
  }

  private hasAnyRunningConversation(): boolean {
    for (const item of this.itemsById.values()) {
      if (
        item.runState === "RUN_STATE_RUNNING" ||
        item.runState === "RUN_STATE_CANCELLING"
      ) {
        return true;
      }
    }
    return false;
  }

  private startBrainWatcher(): void {
    if (!this.brainDir || this.brainWatcher !== null) {
      return;
    }
    try {
      if (!fsSync.existsSync(this.brainDir)) {
        return;
      }
      const watchOptions: fsSync.WatchOptions =
        process.platform === "win32" || process.platform === "darwin"
          ? { persistent: false, recursive: true }
          : { persistent: false };
      this.brainWatcher = fsSync.watch(
        this.brainDir,
        watchOptions,
        (_eventType, filename) => {
          if (this.stopped || !filename) {
            return;
          }
          const topSegment = String(filename).split(/[\\/]+/)[0];
          if (topSegment && UUID_CONVO_ID_RE.test(topSegment)) {
            this.dirtyBrainIds.add(topSegment);
          }
        },
      );
      this.brainWatcher.on("error", () => {
        this.brainWatcher?.close();
        this.brainWatcher = null;
      });
    } catch {
      this.brainWatcher = null;
    }
  }

  private scheduleNextListCycle(): void {
    if (this.stopped) {
      return;
    }
    if (this.intervalTimer !== null) {
      clearTimeout(this.intervalTimer);
      this.intervalTimer = null;
    }
    const backoffMultiplier = Math.min(4, Math.pow(2, this.consecutiveListFailures));
    const delayMs = this.backgroundIntervalMs * backoffMultiplier;
    this.intervalTimer = setTimeout(() => {
      this.intervalTimer = null;
      if (this.stopped) {
        return;
      }
      const deepDue =
        this.lastDeepRefreshedAtMs === 0 ||
        Date.now() - this.lastDeepRefreshedAtMs >= this.deepRefreshIntervalMs;
      const job = deepDue
        ? this.triggerBackgroundRefresh()
        : this.triggerHeadRefresh();
      void job.finally(() => this.scheduleNextListCycle());
    }, delayMs);
    this.intervalTimer.unref();
  }

  public stopBackgroundSync(): void {
    this.stopped = true;
    if (this.intervalTimer !== null) {
      clearTimeout(this.intervalTimer);
      this.intervalTimer = null;
    }
    if (this.runningReconcileTimer !== null) {
      clearInterval(this.runningReconcileTimer);
      this.runningReconcileTimer = null;
    }
    if (this.saveDebounceTimer !== null) {
      clearTimeout(this.saveDebounceTimer);
      this.saveDebounceTimer = null;
    }
    if (this.brainWatcher !== null) {
      this.brainWatcher.close();
      this.brainWatcher = null;
    }
    this.dirtyBrainIds.clear();
  }

  /**
   * Fast single-ID verification using official ConversationService.GetConversation for:
   * 1) Recently active conversations spotted via read-only `brain/<id>/...transcript.jsonl` mtimes
   *    (missing from cache or newer than cached `updatedAt`), and
   * 2) Cached conversations still marked RUNNING/CANCELLING so finished sessions clear promptly.
   * Runs concurrently with slow ListConversations sweeps and stamps `localMutatedAtById` so
   * stale sweeps never overwrite fresher `GetConversation` snapshots.
   */
  public async reconcileRunningAndRecent(): Promise<void> {
    if (this.stopped || this.runningReconcileInFlight) {
      return;
    }

    this.runningReconcileInFlight = true;
    this.reconcileTickCount += 1;
    try {
      const candidateIds = new Set<string>();
      const candidateMtimes = new Map<string, number>();

      // 1. Discover recently touched conversation transcripts on disk via fs.watch dirty set
      //    (cold boot or periodic bounded-concurrency fallback scan of max 8 concurrent stats)
      if (this.brainDir) {
        try {
          const shouldFullScan =
            !this.brainInitialScanDone ||
            this.brainWatcher === null ||
            this.reconcileTickCount % BRAIN_FALLBACK_SCAN_EVERY_TICKS === 0;
          let dirsToStat: string[];
          if (shouldFullScan) {
            const entries = await fs.readdir(this.brainDir, { withFileTypes: true });
            dirsToStat = entries
              .filter((e) => e.isDirectory() && UUID_CONVO_ID_RE.test(e.name))
              .map((e) => e.name);
            this.brainInitialScanDone = true;
            this.dirtyBrainIds.clear();
          } else {
            dirsToStat = Array.from(this.dirtyBrainIds);
            this.dirtyBrainIds.clear();
          }

          if (dirsToStat.length > 0) {
            const recentDirs: Array<{ id: string; mtimeMs: number }> = [];
            let cursor = 0;
            const workerCount = Math.min(MAX_BRAIN_STAT_CONCURRENCY, dirsToStat.length);
            await Promise.all(
              Array.from({ length: workerCount }, async () => {
                while (cursor < dirsToStat.length) {
                  const id = dirsToStat[cursor]!;
                  cursor += 1;
                  const transcriptPath = path.join(
                    this.brainDir!,
                    id,
                    ".system_generated",
                    "logs",
                    "transcript.jsonl",
                  );
                  try {
                    const st = await fs.stat(transcriptPath);
                    recentDirs.push({ id, mtimeMs: st.mtimeMs });
                  } catch {
                    // Skip non-transcript brain dirs
                  }
                }
              }),
            );
            recentDirs.sort((a, b) => b.mtimeMs - a.mtimeMs);
            for (const rec of recentDirs.slice(0, MAX_RECENT_BRAIN_DISCOVERY)) {
              const existing = this.itemsById.get(rec.id);
              const lastChecked = this.brainCheckedMtimeById.get(rec.id) ?? 0;
              const cachedUpdatedMs = existing ? Date.parse(existing.updatedAt) || 0 : 0;
              const needsSync =
                !existing ||
                (rec.mtimeMs > cachedUpdatedMs + 2_000 && rec.mtimeMs > lastChecked);
              if (needsSync) {
                candidateIds.add(rec.id);
                candidateMtimes.set(rec.id, rec.mtimeMs);
              }
            }
          }
        } catch {
          // Missing brainDir in tests is harmless
        }
      }

      // 2. Also verify any cached RUNNING/CANCELLING sessions
      let runningAdded = 0;
      for (const item of this.itemsById.values()) {
        if (item.runState === "RUN_STATE_RUNNING" || item.runState === "RUN_STATE_CANCELLING") {
          candidateIds.add(item.id);
          runningAdded += 1;
          if (runningAdded >= MAX_RUNNING_RECONCILE_PER_TICK) {
            break;
          }
        }
      }

      if (candidateIds.size === 0) {
        return;
      }

      const upserted: ConversationSummary[] = [];
      for (const id of candidateIds) {
        if (this.stopped) {
          break;
        }
        try {
          const fresh =
            typeof this.client.getTopLevelConversation === "function"
              ? await this.client.getTopLevelConversation(id)
              : await this.client.getConversation(id);
          const mtime = candidateMtimes.get(id);
          if (mtime !== undefined) {
            this.brainCheckedMtimeById.set(id, mtime);
          }
          if (!fresh) {
            continue;
          }
          const prev = this.itemsById.get(id);
          if (fresh.archived && !prev) {
            continue;
          }
          if (!summariesEqual(prev, fresh)) {
            this.itemsById.set(id, fresh);
            // Guard fresher GetConversation snapshots against in-flight ListConversations sweeps
            this.localMutatedAtById.set(id, Date.now());
            upserted.push(fresh);
          }
        } catch {
          // Record checked mtime for 404/deleted subagent conversations so we don't re-probe endlessly
          const mtime = candidateMtimes.get(id);
          if (mtime !== undefined) {
            this.brainCheckedMtimeById.set(id, mtime);
          }
        }
      }

      if (upserted.length > 0 && !this.stopped) {
        this.hasLoadedAny = true;
        this.scheduleDiskSave();
        this.emitDelta({ upserted, deletedIds: [] });
        this.onLog?.("info", "Synced active/recent conversations via GetConversation", {
          upserted: upserted.length,
        });
      }
    } finally {
      this.runningReconcileInFlight = false;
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
   * with a multi-page crawl. Serialized with deep sweeps so LS never sees overlapping ListConversations.
   */
  public triggerHeadRefresh(): Promise<void> {
    if (this.activeHeadRefreshPromise) {
      return this.activeHeadRefreshPromise;
    }
    if (this.activeRefreshPromise) {
      return this.activeRefreshPromise;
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
        this.consecutiveListFailures = 0;
        this.lastRefreshedAtMs = Date.now();

        if (upserted.length > 0) {
          this.scheduleDiskSave();
          this.emitDelta({ upserted, deletedIds: [] });
        }
        this.onLog?.("info", "Conversation cache head refresh complete", {
          count: this.itemsById.size,
          upserted: upserted.length,
        });
      } catch (err) {
        this.lastError = err;
        this.consecutiveListFailures = Math.min(4, this.consecutiveListFailures + 1);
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
          this.consecutiveListFailures = 0;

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

          this.itemsById.clear();
          for (const [k, v] of collected) {
            this.itemsById.set(k, v);
          }
          this.reachedEndOnLastDeepSweep = reachedEnd;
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
        this.consecutiveListFailures = Math.min(4, this.consecutiveListFailures + 1);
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
      // Trigger fast brain+running single-ID reconcile first; periodic scheduler handles ListConversations gently
      void this.reconcileRunningAndRecent();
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
