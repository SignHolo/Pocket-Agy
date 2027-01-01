import crypto from "node:crypto";
import fs from "node:fs/promises";
import path from "node:path";
import type { AcpAttachmentInput } from "../engines/acp/index.js";
import type { QueuedMessageItem, StepQuote } from "../engines/types.js";

export interface MessageQueueServiceOptions {
  readonly storageFilePath?: string | undefined;
  readonly now?: (() => number) | undefined;
}

interface PersistedQueueEntry {
  readonly id: string;
  readonly conversationId: string;
  readonly content: string;
  readonly model: string | null;
  readonly effort: string | null;
  readonly attachments: readonly AcpAttachmentInput[];
  readonly quotes: readonly StepQuote[];
  readonly deliveryMode: "queue" | "delayed";
  readonly createdAt: string;
  readonly sendAt: string | null;
}

export interface EnqueueMessageInput {
  readonly conversationId: string;
  readonly content: string;
  readonly model?: string | undefined;
  readonly effort?: string | undefined;
  readonly attachments?: readonly AcpAttachmentInput[] | undefined;
  readonly quotes?: readonly StepQuote[] | undefined;
  readonly deliveryMode: "queue" | "delayed";
  readonly delaySeconds?: number | undefined;
}

export interface DispatchQueuedMessagePayload {
  readonly conversationId: string;
  readonly content: string;
  readonly model?: string | undefined;
  readonly effort?: string | undefined;
  readonly attachments?: readonly AcpAttachmentInput[] | undefined;
  readonly quotes?: readonly StepQuote[] | undefined;
}

interface InternalQueueEntry {
  readonly id: string;
  readonly conversationId: string;
  content: string;
  readonly model: string | null;
  readonly effort: string | null;
  readonly attachments: readonly AcpAttachmentInput[];
  readonly quotes: readonly StepQuote[];
  readonly deliveryMode: "queue" | "delayed";
  readonly createdAt: string;
  readonly sendAt: string | null;
  timer: NodeJS.Timeout | null;
}

export type QueueDispatcher = (
  payload: DispatchQueuedMessagePayload,
) => Promise<void>;

export type QueueUpdateListener = (
  conversationId: string,
  items: readonly QueuedMessageItem[],
) => void;

export class QueueItemNotFoundError extends Error {
  public constructor(message: string) {
    super(message);
    this.name = "QueueItemNotFoundError";
  }
}

/**
 * Host-owned FIFO queue & delayed-send scheduler shared across Interactive ACP
 * and Live Antigravity 2.0 conversations. Because timers run on the bridge host,
 * queued/delayed messages fire reliably even when the mobile phone sleeps.
 */
export class MessageQueueService {
  private readonly storageFilePath: string | undefined;
  private readonly now: () => number;
  private readonly queues = new Map<string, InternalQueueEntry[]>();
  private readonly listeners = new Set<QueueUpdateListener>();
  private readonly flushingConversations = new Set<string>();
  private readonly deferredOverdueDelayed: Array<{ conversationId: string; id: string }> = [];
  private dispatcher: QueueDispatcher | null = null;
  private writeChain: Promise<void> = Promise.resolve();
  private loaded = false;

  public constructor(options: MessageQueueServiceOptions = {}) {
    this.storageFilePath = options.storageFilePath;
    this.now = options.now ?? (() => Date.now());
  }

  public setDispatcher(dispatcher: QueueDispatcher): void {
    this.dispatcher = dispatcher;
    if (this.deferredOverdueDelayed.length > 0) {
      const pending = this.deferredOverdueDelayed.splice(0);
      for (const item of pending) {
        const timer = setTimeout(() => {
          void this.sendNow(item.conversationId, item.id).catch(() => undefined);
        }, 100);
        timer.unref();
      }
    }
  }

  public async load(): Promise<void> {
    if (this.loaded || !this.storageFilePath) {
      this.loaded = true;
      return;
    }
    this.loaded = true;
    try {
      const raw = await fs.readFile(this.storageFilePath, "utf8");
      const parsed = JSON.parse(raw) as { items?: PersistedQueueEntry[] };
      if (!Array.isArray(parsed.items)) {
        return;
      }
      const nowMs = this.now();
      for (const item of parsed.items) {
        if (
          !item ||
          typeof item.id !== "string" ||
          typeof item.conversationId !== "string" ||
          typeof item.content !== "string"
        ) {
          continue;
        }
        const entry: InternalQueueEntry = {
          id: item.id,
          conversationId: item.conversationId,
          content: item.content,
          model: item.model ?? null,
          effort: item.effort ?? null,
          attachments: Array.isArray(item.attachments) ? [...item.attachments] : [],
          quotes: Array.isArray(item.quotes) ? [...item.quotes] : [],
          deliveryMode: item.deliveryMode === "delayed" ? "delayed" : "queue",
          createdAt: item.createdAt || new Date(nowMs).toISOString(),
          sendAt: item.sendAt ?? null,
          timer: null,
        };
        const list = this.queues.get(entry.conversationId) ?? [];
        list.push(entry);
        this.queues.set(entry.conversationId, list);

        if (entry.deliveryMode === "delayed") {
          const sendAtMs = entry.sendAt ? Date.parse(entry.sendAt) : nowMs;
          const remainingMs = Number.isFinite(sendAtMs) ? sendAtMs - nowMs : 0;
          if (remainingMs <= 0) {
            if (this.dispatcher) {
              entry.timer = setTimeout(() => {
                entry.timer = null;
                void this.sendNow(entry.conversationId, entry.id).catch(() => undefined);
              }, 100);
              entry.timer.unref();
            } else {
              this.deferredOverdueDelayed.push({
                conversationId: entry.conversationId,
                id: entry.id,
              });
            }
          } else {
            entry.timer = setTimeout(() => {
              entry.timer = null;
              void this.sendNow(entry.conversationId, entry.id).catch(() => undefined);
            }, remainingMs);
            entry.timer.unref();
          }
        }
      }
    } catch {
      // Missing or malformed queue file on cold boot is harmless
    }
  }

  public hasPendingItems(conversationId: string): boolean {
    const list = this.queues.get(conversationId);
    return list !== undefined && list.length > 0;
  }

  public getQueuedConversationIds(): string[] {
    const ids: string[] = [];
    for (const [id, list] of this.queues) {
      if (list.length > 0) {
        ids.push(id);
      }
    }
    return ids;
  }

  public async flush(): Promise<void> {
    await this.writeChain;
  }

  public onQueueUpdated(listener: QueueUpdateListener): () => void {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  }

  public list(conversationId: string): QueuedMessageItem[] {
    const entries = this.queues.get(conversationId) ?? [];
    return entries.map((e) => this.toPublicItem(e));
  }

  public enqueue(input: EnqueueMessageInput): QueuedMessageItem {
    const id = crypto.randomUUID();
    const nowMs = this.now();
    const delaySec =
      input.deliveryMode === "delayed"
        ? Math.max(5, Math.min(86_400, Math.round(input.delaySeconds ?? 60)))
        : null;
    const sendAt =
      delaySec !== null ? new Date(nowMs + delaySec * 1000).toISOString() : null;

    const entry: InternalQueueEntry = {
      id,
      conversationId: input.conversationId,
      content: input.content,
      model: input.model ?? null,
      effort: input.effort ?? null,
      attachments: input.attachments ? [...input.attachments] : [],
      quotes: input.quotes ? [...input.quotes] : [],
      deliveryMode: input.deliveryMode,
      createdAt: new Date(nowMs).toISOString(),
      sendAt,
      timer: null,
    };

    const list = this.queues.get(input.conversationId) ?? [];
    list.push(entry);
    this.queues.set(input.conversationId, list);

    if (delaySec !== null) {
      entry.timer = setTimeout(() => {
        entry.timer = null;
        void this.sendNow(input.conversationId, id).catch(() => undefined);
      }, delaySec * 1000);
      entry.timer.unref();
    }

    this.schedulePersist();
    this.emitUpdate(input.conversationId);
    return this.toPublicItem(entry);
  }

  public updateContent(
    conversationId: string,
    itemId: string,
    newContent: string,
  ): QueuedMessageItem {
    const list = this.queues.get(conversationId);
    const entry = list?.find((item) => item.id === itemId);
    if (!entry) {
      throw new QueueItemNotFoundError(
        `Queued item '${itemId}' for conversation '${conversationId}' was not found.`,
      );
    }
    entry.content = newContent;
    this.schedulePersist();
    this.emitUpdate(conversationId);
    return this.toPublicItem(entry);
  }

  public cancel(conversationId: string, itemId: string): boolean {
    const list = this.queues.get(conversationId);
    if (!list) {
      return false;
    }
    const idx = list.findIndex((item) => item.id === itemId);
    if (idx < 0) {
      return false;
    }
    const [removed] = list.splice(idx, 1);
    if (removed?.timer) {
      clearTimeout(removed.timer);
      removed.timer = null;
    }
    if (list.length === 0) {
      this.queues.delete(conversationId);
    }
    this.schedulePersist();
    this.emitUpdate(conversationId);
    return true;
  }

  public async sendNow(conversationId: string, itemId: string): Promise<void> {
    const list = this.queues.get(conversationId);
    const idx = list?.findIndex((item) => item.id === itemId) ?? -1;
    if (!list || idx < 0) {
      throw new QueueItemNotFoundError(
        `Queued item '${itemId}' for conversation '${conversationId}' was not found.`,
      );
    }
    const [entry] = list.splice(idx, 1);
    if (!entry) {
      return;
    }
    if (entry.timer) {
      clearTimeout(entry.timer);
      entry.timer = null;
    }
    if (list.length === 0) {
      this.queues.delete(conversationId);
    }
    this.schedulePersist();
    this.emitUpdate(conversationId);

    if (!this.dispatcher) {
      return;
    }
    await this.dispatcher({
      conversationId: entry.conversationId,
      content: entry.content,
      model: entry.model ?? undefined,
      effort: entry.effort ?? undefined,
      attachments: entry.attachments.length > 0 ? entry.attachments : undefined,
      quotes: entry.quotes.length > 0 ? entry.quotes : undefined,
    });
  }

  /**
   * Auto-dispatches the next FIFO `deliveryMode: "queue"` item when a conversation
   * transitions to `idle` OR `background_only` (so queued messages never block behind
   * long-running background `schedule` timers).
   */
  public onConversationReady(conversationId: string): void {
    if (this.flushingConversations.has(conversationId)) {
      return;
    }
    const list = this.queues.get(conversationId);
    if (!list || list.length === 0) {
      return;
    }
    const nextQueueItem = list.find((item) => item.deliveryMode === "queue");
    if (!nextQueueItem) {
      return;
    }
    this.flushingConversations.add(conversationId);
    void this.sendNow(conversationId, nextQueueItem.id)
      .catch(() => undefined)
      .finally(() => {
        this.flushingConversations.delete(conversationId);
      });
  }

  public clearConversation(conversationId: string): void {
    const list = this.queues.get(conversationId);
    if (!list) {
      return;
    }
    for (const entry of list) {
      if (entry.timer) {
        clearTimeout(entry.timer);
        entry.timer = null;
      }
    }
    this.queues.delete(conversationId);
    this.schedulePersist();
    this.emitUpdate(conversationId);
  }

  public close(): void {
    this.deferredOverdueDelayed.length = 0;
    for (const list of this.queues.values()) {
      for (const entry of list) {
        if (entry.timer) {
          clearTimeout(entry.timer);
          entry.timer = null;
        }
      }
    }
    this.queues.clear();
  }

  private schedulePersist(): void {
    if (!this.storageFilePath) {
      return;
    }
    const targetPath = this.storageFilePath;
    const items: PersistedQueueEntry[] = [];
    for (const list of this.queues.values()) {
      for (const entry of list) {
        items.push({
          id: entry.id,
          conversationId: entry.conversationId,
          content: entry.content,
          model: entry.model,
          effort: entry.effort,
          attachments: entry.attachments,
          quotes: entry.quotes,
          deliveryMode: entry.deliveryMode,
          createdAt: entry.createdAt,
          sendAt: entry.sendAt,
        });
      }
    }
    const payload = JSON.stringify({ version: 1, items });
    this.writeChain = this.writeChain
      .then(async () => {
        await fs.mkdir(path.dirname(targetPath), { recursive: true });
        const tmpPath = `${targetPath}.${process.pid}.${crypto.randomBytes(4).toString("hex")}.tmp`;
        try {
          await fs.writeFile(tmpPath, payload, "utf8");
          await fs.rename(tmpPath, targetPath);
        } catch (err) {
          await fs.rm(tmpPath, { force: true }).catch(() => undefined);
          throw err;
        }
      })
      .catch(() => undefined);
  }

  private toPublicItem(entry: InternalQueueEntry): QueuedMessageItem {
    return {
      id: entry.id,
      conversationId: entry.conversationId,
      content: entry.content,
      model: entry.model,
      effort: entry.effort,
      attachmentCount: entry.attachments.length,
      deliveryMode: entry.deliveryMode,
      createdAt: entry.createdAt,
      sendAt: entry.sendAt,
    };
  }

  private emitUpdate(conversationId: string): void {
    const items = this.list(conversationId);
    for (const listener of this.listeners) {
      try {
        listener(conversationId, items);
      } catch {
        // Isolate listener failures
      }
    }
  }
}
