import crypto from "node:crypto";
import fs from "node:fs/promises";
import path from "node:path";
import type { AcpEngine } from "../engines/acp/index.js";
import type { AgyCliService, QuotaSnapshot } from "./agyCliService.js";

export type AkagiTimerKind = "heartbeat" | "alarm";
export type AkagiTimerOnLate = "deliver" | "skip";
export type AkagiTimerStatus =
  | "pending"
  | "delivered"
  | "skipped"
  | "cancelled"
  | "interrupted";

export interface AkagiTimer {
  readonly id: string;
  readonly kind: AkagiTimerKind;
  readonly roomId: string;
  readonly fireAt: string;
  readonly prompt: string;
  readonly label: string;
  readonly onLate: AkagiTimerOnLate;
  readonly maxLateMinutes: number | null;
  readonly status: AkagiTimerStatus;
  readonly createdAt: string;
  readonly deliveredAt: string | null;
  readonly resolvedAt?: string | null | undefined;
  readonly lateByMinutes?: number | null | undefined;
  readonly skipReason?: string | null | undefined;
  readonly interruptedReason?: string | null | undefined;
  readonly resetAt?: string | null | undefined;
}

export interface AkagiPulseOp {
  readonly opId: string;
  readonly seq: number;
  readonly cmd: "timer.set" | "timer.cancel" | "timer.move";
  readonly createdAt: string;
  readonly timer?: AkagiTimer | null | undefined;
  readonly id?: string | null | undefined;
  readonly roomId?: string | null | undefined;
}

export type AkagiTimerTriggerSource =
  | "exact_alarm"
  | "delayed_catchup"
  | "reconnect"
  | "manual";

export interface AkagiTimerDeliverInput {
  readonly timerId: string;
  readonly kind: AkagiTimerKind;
  readonly roomId: string;
  readonly fireAt: string;
  readonly prompt: string;
  readonly label?: string | undefined;
  readonly lateByMinutes: number;
  readonly deliveryKey: string;
  readonly manualRecover?: boolean | undefined;
  readonly recoveryReason?: string | null | undefined;
  readonly clientClockOffsetMs?: number | null | undefined;
  readonly lateBySeconds?: number | null | undefined;
  readonly triggerSource?: AkagiTimerTriggerSource | null | undefined;
}

export interface AkagiTimerDeliverResult {
  readonly status: "delivered" | "busy" | "quota_cooldown" | "room_not_found";
  readonly duplicate?: boolean | undefined;
  readonly deliveredAt?: string | null | undefined;
  readonly deliveredToRoomId?: string | null | undefined;
  readonly retryAfterSeconds?: number | null | undefined;
  readonly window?: string | null | undefined;
  readonly resetAt?: string | null | undefined;
  readonly groupName?: string | null | undefined;
  readonly message?: string | null | undefined;
  readonly fallbackNotified?: boolean | undefined;
}

export interface AkagiTimerInterruptedEvent {
  readonly timerId: string;
  readonly deliveryKey: string;
  readonly reason: string;
  readonly resetAt: string | null;
  readonly message: string | null;
}

export interface AkagiPulseCommandResult {
  readonly ok: boolean;
  readonly queued: boolean;
  readonly phoneConnected: boolean;
  readonly stale?: boolean | undefined;
  readonly opId?: string | undefined;
  readonly timers: readonly AkagiTimer[];
}

export interface AkagiPulseServiceOptions {
  readonly dataDir: string;
  readonly akagiHomeDir: string;
  readonly acpEngine: AcpEngine;
  readonly agyCli?: AgyCliService | undefined;
  readonly ackTimeoutMs?: number | undefined;
  readonly listRefreshTimeoutMs?: number | undefined;
  readonly now?: (() => number) | undefined;
  readonly hasConnectedPhone?: (() => boolean) | undefined;
  readonly getFallbackRoomId?: (() => Promise<string | null>) | undefined;
  readonly getRoomDisplayName?: ((roomId: string) => Promise<string | null>) | undefined;
  readonly onRoomTouched?: ((roomId: string) => Promise<void>) | undefined;
}

interface PendingNotice {
  readonly id: string;
  readonly createdAt: string;
  readonly text: string;
}

interface RecentDeliveryRecord {
  readonly timerId: string;
  readonly deliveryKey: string;
  readonly deliveredAtMs: number;
}

interface QuotaCooldownInfo {
  readonly onCooldown: boolean;
  readonly resetAt: string | null;
  readonly groupName: string | null;
  readonly retryAfterSeconds: number;
}

const DEFAULT_ACK_TIMEOUT_MS = 5_000;
const DEFAULT_LIST_REFRESH_TIMEOUT_MS = 2_000;
const DELIVERED_KEY_RETENTION_MS = 7 * 24 * 60 * 60 * 1000;
const RECENT_DELIVERY_WATCH_MS = 60_000;

async function writeFileAtomic(targetPath: string, content: string): Promise<void> {
  await fs.mkdir(path.dirname(targetPath), { recursive: true });
  const tmpPath = `${targetPath}.${process.pid}.${crypto.randomBytes(4).toString("hex")}.tmp`;
  try {
    await fs.writeFile(tmpPath, content, "utf8");
    await fs.rename(tmpPath, targetPath);
  } catch (err) {
    await fs.rm(tmpPath, { force: true }).catch(() => undefined);
    throw err;
  }
}

export function toSnakeCaseTimer(timer: AkagiTimer): Record<string, unknown> {
  return {
    id: timer.id,
    kind: timer.kind,
    room_id: timer.roomId,
    fire_at: timer.fireAt,
    prompt: timer.prompt,
    label: timer.label,
    on_late: timer.onLate,
    max_late_minutes: timer.maxLateMinutes,
    status: timer.status,
    created_at: timer.createdAt,
    delivered_at: timer.deliveredAt,
    ...(timer.resolvedAt !== undefined ? { resolved_at: timer.resolvedAt } : {}),
    ...(timer.lateByMinutes !== undefined ? { late_by_minutes: timer.lateByMinutes } : {}),
    ...(timer.skipReason !== undefined ? { skip_reason: timer.skipReason } : {}),
    ...(timer.interruptedReason !== undefined
      ? { interrupted_reason: timer.interruptedReason }
      : {}),
    ...(timer.resetAt !== undefined ? { reset_at: timer.resetAt } : {}),
  };
}

export function evaluateFiveHourQuotaCooldown(
  snapshot: QuotaSnapshot | null,
  modelId: string | null,
  nowMs: number = Date.now(),
): QuotaCooldownInfo {
  if (!snapshot || snapshot.groups.length === 0) {
    return {
      onCooldown: false,
      resetAt: null,
      groupName: null,
      retryAfterSeconds: 0,
    };
  }

  const normalizedModel = (modelId ?? "").toLowerCase();
  const fiveHourEntries: Array<{
    readonly groupName: string;
    readonly bucketName: string;
    readonly remainingFraction: number;
    readonly resetTime: string | null;
  }> = [];

  for (const group of snapshot.groups) {
    for (const bucket of group.buckets) {
      if (bucket.window === "5h") {
        fiveHourEntries.push({
          groupName: group.name,
          bucketName: bucket.name,
          remainingFraction: bucket.remainingFraction,
          resetTime: bucket.resetTime,
        });
      }
    }
  }

  if (fiveHourEntries.length === 0) {
    return {
      onCooldown: false,
      resetAt: null,
      groupName: null,
      retryAfterSeconds: 0,
    };
  }

  // Pick the group matching the room's model family when known; otherwise primary (first) 5h bucket
  let target = fiveHourEntries[0]!;
  if (normalizedModel) {
    const familyTokens = normalizedModel
      .split(/[-_/\s]+/)
      .filter((t) => t.length >= 3 && !/^\d+$/.test(t));
    const matched = fiveHourEntries.find((entry) => {
      const haystack = `${entry.groupName} ${entry.bucketName}`.toLowerCase();
      return familyTokens.some((token) => haystack.includes(token));
    });
    if (matched) {
      target = matched;
    }
  }

  if (target.remainingFraction > 0) {
    return {
      onCooldown: false,
      resetAt: target.resetTime,
      groupName: target.groupName,
      retryAfterSeconds: 0,
    };
  }

  let retryAfterSeconds = 900;
  if (target.resetTime) {
    const resetMs = Date.parse(target.resetTime);
    if (Number.isFinite(resetMs) && resetMs > nowMs) {
      retryAfterSeconds = Math.max(30, Math.ceil((resetMs - nowMs) / 1000) + 30);
    }
  }

  return {
    onCooldown: true,
    resetAt: target.resetTime,
    groupName: target.groupName,
    retryAfterSeconds,
  };
}

/**
 * Bridge-side coordinator for Akagi's phone-owned persistent timers:
 * - Durable disk outbox (`akagi-pulse-outbox.jsonl`) with idempotent `opId` ACKs
 * - Mirrored timer snapshot (`akagi-timers-mirror.json`) for offline `timer.list` & hop `fire_at`
 * - Bounded 7-day `deliveryKey` dedup (`akagi-delivered-keys.json`)
 * - 5h Quota cooldown check + reactive ACP quota interruption detection for manual 1-click recover
 * - Persistent notices (`akagi-notices.json`) when a target room no longer exists
 */
export class AkagiPulseService {
  private readonly outboxPath: string;
  private readonly mirrorPath: string;
  private readonly deliveredKeysPath: string;
  private readonly noticesPath: string;
  private readonly akagiHomeDir: string;
  private readonly acpEngine: AcpEngine;
  private readonly agyCli: AgyCliService | undefined;
  private readonly ackTimeoutMs: number;
  private readonly listRefreshTimeoutMs: number;
  private readonly now: () => number;
  private hasConnectedPhoneFn: () => boolean;
  private getFallbackRoomIdFn: (() => Promise<string | null>) | undefined;
  private getRoomDisplayNameFn: ((roomId: string) => Promise<string | null>) | undefined;
  private onRoomTouchedFn: ((roomId: string) => Promise<void>) | undefined;

  private outbox: AkagiPulseOp[] = [];
  private nextSeq = 1;
  private mirrorTimers: AkagiTimer[] = [];
  private readonly deliveredKeys = new Map<string, string>();
  private notices: PendingNotice[] = [];
  private readonly recentDeliveriesByRoom = new Map<string, RecentDeliveryRecord>();

  private readonly pendingAckWaiters = new Map<
    string,
    { readonly resolve: () => void; readonly timer: NodeJS.Timeout }
  >();
  private readonly pendingListWaiters = new Set<{
    readonly resolve: () => void;
    readonly timer: NodeJS.Timeout;
  }>();
  private readonly pulseOpsListeners = new Set<(ops: readonly AkagiPulseOp[]) => void>();
  private readonly refreshRequestListeners = new Set<(requestId: string) => void>();
  private readonly interruptedListeners = new Set<
    (event: AkagiTimerInterruptedEvent) => void
  >();

  private writeChain: Promise<void> = Promise.resolve();
  private unsubscribeTurnError: (() => void) | null = null;
  private loaded = false;

  public constructor(options: AkagiPulseServiceOptions) {
    this.outboxPath = path.join(options.dataDir, "akagi-pulse-outbox.jsonl");
    this.mirrorPath = path.join(options.dataDir, "akagi-timers-mirror.json");
    this.deliveredKeysPath = path.join(options.dataDir, "akagi-delivered-keys.json");
    this.noticesPath = path.join(options.dataDir, "akagi-notices.json");
    this.akagiHomeDir = options.akagiHomeDir;
    this.acpEngine = options.acpEngine;
    this.agyCli = options.agyCli;
    this.ackTimeoutMs = options.ackTimeoutMs ?? DEFAULT_ACK_TIMEOUT_MS;
    this.listRefreshTimeoutMs =
      options.listRefreshTimeoutMs ?? DEFAULT_LIST_REFRESH_TIMEOUT_MS;
    this.now = options.now ?? (() => Date.now());
    this.hasConnectedPhoneFn = options.hasConnectedPhone ?? (() => false);
    this.getFallbackRoomIdFn = options.getFallbackRoomId;
    this.getRoomDisplayNameFn = options.getRoomDisplayName;
    this.onRoomTouchedFn = options.onRoomTouched;

    this.unsubscribeTurnError = this.acpEngine.onTurnError((event) => {
      if (!event.isQuotaError) {
        return;
      }
      const canonicalId =
        this.acpEngine.resolveConversationId(event.conversationId) ??
        event.conversationId;
      const recent =
        this.recentDeliveriesByRoom.get(canonicalId) ??
        this.recentDeliveriesByRoom.get(event.conversationId);
      if (!recent) {
        return;
      }
      if (this.now() - recent.deliveredAtMs > RECENT_DELIVERY_WATCH_MS) {
        this.recentDeliveriesByRoom.delete(canonicalId);
        this.recentDeliveriesByRoom.delete(event.conversationId);
        return;
      }
      this.recentDeliveriesByRoom.delete(canonicalId);
      this.recentDeliveriesByRoom.delete(event.conversationId);
      // Clear deliveryKey so manual 1-click recover can resend cleanly
      this.deliveredKeys.delete(recent.deliveryKey);
      this.schedulePersistDeliveredKeys();

      void this.emitReactiveQuotaInterruption(
        recent.timerId,
        recent.deliveryKey,
        canonicalId,
        event.message,
      );
    });
  }

  public setPhoneConnectedProvider(fn: () => boolean): void {
    this.hasConnectedPhoneFn = fn;
  }

  public setRoomHooks(hooks: {
    readonly getFallbackRoomId?: (() => Promise<string | null>) | undefined;
    readonly getRoomDisplayName?: ((roomId: string) => Promise<string | null>) | undefined;
    readonly onRoomTouched?: ((roomId: string) => Promise<void>) | undefined;
  }): void {
    this.getFallbackRoomIdFn = hooks.getFallbackRoomId;
    this.getRoomDisplayNameFn = hooks.getRoomDisplayName;
    this.onRoomTouchedFn = hooks.onRoomTouched;
  }

  public onPulseOps(listener: (ops: readonly AkagiPulseOp[]) => void): () => void {
    this.pulseOpsListeners.add(listener);
    return () => {
      this.pulseOpsListeners.delete(listener);
    };
  }

  public onRefreshRequested(listener: (requestId: string) => void): () => void {
    this.refreshRequestListeners.add(listener);
    return () => {
      this.refreshRequestListeners.delete(listener);
    };
  }

  public onTimerInterrupted(
    listener: (event: AkagiTimerInterruptedEvent) => void,
  ): () => void {
    this.interruptedListeners.add(listener);
    return () => {
      this.interruptedListeners.delete(listener);
    };
  }

  public async load(): Promise<void> {
    if (this.loaded) {
      return;
    }
    this.loaded = true;

    // 1. Load outbox JSONL
    try {
      const raw = await fs.readFile(this.outboxPath, "utf8");
      const ops: AkagiPulseOp[] = [];
      let maxSeq = 0;
      for (const line of raw.split(/\r?\n/)) {
        const trimmed = line.trim();
        if (!trimmed) continue;
        try {
          const parsed = JSON.parse(trimmed) as AkagiPulseOp;
          if (parsed && typeof parsed.opId === "string" && typeof parsed.cmd === "string") {
            ops.push(parsed);
            if (typeof parsed.seq === "number" && parsed.seq > maxSeq) {
              maxSeq = parsed.seq;
            }
          }
        } catch {
          // Ignore malformed tail lines
        }
      }
      this.outbox = ops;
      this.nextSeq = maxSeq + 1;
    } catch {
      this.outbox = [];
    }

    // 2. Load timer mirror
    try {
      const raw = await fs.readFile(this.mirrorPath, "utf8");
      const parsed = JSON.parse(raw) as { timers?: AkagiTimer[] };
      if (Array.isArray(parsed.timers)) {
        this.mirrorTimers = parsed.timers;
      }
    } catch {
      this.mirrorTimers = [];
    }

    // 3. Load delivered keys
    try {
      const raw = await fs.readFile(this.deliveredKeysPath, "utf8");
      const parsed = JSON.parse(raw) as { entries?: Record<string, string> };
      const cutoff = this.now() - DELIVERED_KEY_RETENTION_MS;
      if (parsed.entries && typeof parsed.entries === "object") {
        for (const [k, iso] of Object.entries(parsed.entries)) {
          const ts = Date.parse(iso);
          if (Number.isFinite(ts) && ts >= cutoff) {
            this.deliveredKeys.set(k, iso);
          }
        }
      }
    } catch {
      // Fresh ledger
    }

    // 4. Load pending notices
    try {
      const raw = await fs.readFile(this.noticesPath, "utf8");
      const parsed = JSON.parse(raw) as { notices?: PendingNotice[] };
      if (Array.isArray(parsed.notices)) {
        this.notices = parsed.notices;
      }
    } catch {
      this.notices = [];
    }
  }

  public getPendingOps(): readonly AkagiPulseOp[] {
    return [...this.outbox];
  }

  public getProjectedTimers(statusFilter?: string): AkagiTimer[] {
    const map = new Map<string, AkagiTimer>();
    for (const t of this.mirrorTimers) {
      map.set(t.id, t);
    }
    for (const op of this.outbox) {
      if (op.cmd === "timer.set" && op.timer) {
        map.set(op.timer.id, op.timer);
      } else if (op.cmd === "timer.cancel" && op.id) {
        const existing = map.get(op.id);
        if (existing) {
          map.set(op.id, {
            ...existing,
            status: "cancelled",
            resolvedAt: op.createdAt,
          });
        }
      } else if (op.cmd === "timer.move" && op.id && op.roomId) {
        const existing = map.get(op.id);
        if (existing && existing.status === "pending") {
          map.set(op.id, { ...existing, roomId: op.roomId });
        }
      }
    }
    let list = Array.from(map.values());
    if (statusFilter) {
      list = list.filter((t) => t.status === statusFilter);
    }
    list.sort((a, b) => {
      if (a.kind !== b.kind) return a.kind === "heartbeat" ? -1 : 1;
      return a.fireAt.localeCompare(b.fireAt);
    });
    return list;
  }

  public getNextHeartbeatFireAt(): string | null {
    const hb = this.getProjectedTimers().find(
      (t) => t.id === "heartbeat" && (t.status === "pending" || t.status === "interrupted"),
    );
    return hb?.fireAt ?? null;
  }

  public getTimersForRoom(roomId: string): AkagiTimer[] {
    const targetCanonical = this.acpEngine.resolveConversationId(roomId) ?? roomId;
    return this.getProjectedTimers().filter((t) => {
      if (t.roomId === roomId || t.roomId === targetCanonical) {
        return true;
      }
      const timerCanonical = this.acpEngine.resolveConversationId(t.roomId);
      return timerCanonical !== null && timerCanonical === targetCanonical;
    });
  }

  public async enqueueMutation(input: {
    readonly cmd: "timer.set" | "timer.cancel" | "timer.move";
    readonly timer?: AkagiTimer | undefined;
    readonly id?: string | undefined;
    readonly roomId?: string | undefined;
  }): Promise<AkagiPulseCommandResult> {
    const op: AkagiPulseOp = {
      opId: crypto.randomUUID(),
      seq: this.nextSeq,
      cmd: input.cmd,
      createdAt: new Date(this.now()).toISOString(),
      ...(input.timer ? { timer: input.timer } : {}),
      ...(input.id ? { id: input.id } : {}),
      ...(input.roomId ? { roomId: input.roomId } : {}),
    };
    this.nextSeq += 1;
    this.outbox.push(op);
    await this.persistOutbox();

    const phoneConnected = this.hasConnectedPhoneFn();
    if (!phoneConnected) {
      return {
        ok: true,
        queued: true,
        phoneConnected: false,
        opId: op.opId,
        timers: this.getProjectedTimers(),
      };
    }

    const acked = await this.waitForAck(op.opId, () => {
      for (const listener of this.pulseOpsListeners) {
        try {
          listener([op]);
        } catch {
          // Isolate listener errors
        }
      }
    });

    return {
      ok: true,
      queued: !acked,
      phoneConnected: acked ? true : this.hasConnectedPhoneFn(),
      ...(acked ? {} : { opId: op.opId }),
      timers: this.getProjectedTimers(),
    };
  }

  public async listTimers(statusFilter?: string): Promise<AkagiPulseCommandResult> {
    const phoneConnected = this.hasConnectedPhoneFn();
    if (phoneConnected && this.refreshRequestListeners.size > 0) {
      const requestId = crypto.randomUUID();
      await this.waitForListSync(() => {
        for (const listener of this.refreshRequestListeners) {
          try {
            listener(requestId);
          } catch {
            // Isolate listener errors
          }
        }
      });
      return {
        ok: true,
        queued: false,
        phoneConnected: true,
        stale: false,
        timers: this.getProjectedTimers(statusFilter),
      };
    }

    return {
      ok: true,
      queued: false,
      phoneConnected,
      stale: !phoneConnected,
      timers: this.getProjectedTimers(statusFilter),
    };
  }

  public async ackOperations(
    ackedOpIds: readonly string[],
    timers: readonly AkagiTimer[],
  ): Promise<{ readonly remainingOps: number }> {
    const ackedSet = new Set(ackedOpIds);
    if (ackedSet.size > 0) {
      this.outbox = this.outbox.filter((op) => !ackedSet.has(op.opId));
    }
    this.mirrorTimers = [...timers];
    await Promise.all([this.persistOutbox(), this.persistMirror()]);

    for (const opId of ackedSet) {
      const waiter = this.pendingAckWaiters.get(opId);
      if (waiter) {
        clearTimeout(waiter.timer);
        this.pendingAckWaiters.delete(opId);
        waiter.resolve();
      }
    }
    this.resolveAllListWaiters();
    return { remainingOps: this.outbox.length };
  }

  public async syncTimers(timers: readonly AkagiTimer[]): Promise<void> {
    this.mirrorTimers = [...timers];
    await this.persistMirror();
    this.resolveAllListWaiters();
  }

  public async deliverTimer(
    input: AkagiTimerDeliverInput,
  ): Promise<AkagiTimerDeliverResult> {
    const nowIso = new Date(this.now()).toISOString();

    // 1. Idempotency guard (bypassed only on explicit manual 1-click recover)
    if (!input.manualRecover) {
      const prevDelivered = this.deliveredKeys.get(input.deliveryKey);
      if (prevDelivered) {
        const canonicalExisting =
          this.acpEngine.resolveConversationId(input.roomId) ?? input.roomId;
        return {
          status: "delivered",
          duplicate: true,
          deliveredAt: prevDelivered,
          deliveredToRoomId: canonicalExisting,
        };
      }
    }

    // 2. Ensure target Interactive ACP room exists (with post-restart auto-recovery)
    const fallbackTitle = (await this.getRoomDisplayNameFn?.(input.roomId).catch(() => null)) ?? undefined;
    const roomState = await this.acpEngine.ensureRoomSession(
      input.roomId,
      this.akagiHomeDir,
      fallbackTitle,
    );
    if (roomState === "not_found") {
      const noticeText = `Timer '${input.timerId}' (${input.kind}, due ${input.fireAt}) was skipped because room '${input.roomId}' no longer exists.`;
      const fallbackNotified = await this.recordOrDeliverMissingRoomNotice(
        input.roomId,
        noticeText,
      );
      return {
        status: "room_not_found",
        fallbackNotified,
        message: noticeText,
      };
    }

    const canonicalRoomId =
      this.acpEngine.resolveConversationId(input.roomId) ?? input.roomId;

    // 3. Never steer or interrupt Akagi mid-turn
    if (this.acpEngine.isForegroundBusy(canonicalRoomId)) {
      return {
        status: "busy",
        retryAfterSeconds: 10,
        message: "Target room is currently mid-turn; waiting until idle.",
      };
    }

    // 4. Check 5h quota limit cooldown before dispatching
    if (this.agyCli) {
      try {
        const snapshot = await this.agyCli.getQuota(input.manualRecover === true);
        const roomModel = this.acpEngine.getLastModel(canonicalRoomId);
        const cooldown = evaluateFiveHourQuotaCooldown(snapshot, roomModel, this.now());
        if (cooldown.onCooldown) {
          return {
            status: "quota_cooldown",
            window: "5h",
            resetAt: cooldown.resetAt,
            groupName: cooldown.groupName,
            retryAfterSeconds: cooldown.retryAfterSeconds,
            message: cooldown.resetAt
              ? `5h quota limit on cooldown${cooldown.groupName ? ` (${cooldown.groupName})` : ""}; resets at ${cooldown.resetAt}.`
              : `5h quota limit on cooldown${cooldown.groupName ? ` (${cooldown.groupName})` : ""}.`,
          };
        }
      } catch {
        // If `agy usage --json` is temporarily unavailable, proceed and rely on reactive ACP error hook
      }
    }

    // 5. Build prompt with standardized [AKAGI-TIMER ...] header & any pending notices
    const effectiveLateMinutes = Math.max(
      0,
      Math.floor(input.lateByMinutes),
      typeof input.lateBySeconds === "number" && Number.isFinite(input.lateBySeconds)
        ? Math.floor(Math.max(0, input.lateBySeconds) / 60)
        : 0,
    );
    const headerAttrs = [
      `kind=${input.kind}`,
      `id=${input.timerId}`,
      `due=${input.fireAt}`,
      `late_by=${effectiveLateMinutes}m`,
    ];
    if (input.manualRecover) {
      headerAttrs.push("recovered=manual");
      if (input.recoveryReason) {
        headerAttrs.push(`recovery_reason=${input.recoveryReason}`);
      }
    }
    if (
      typeof input.lateBySeconds === "number" &&
      Number.isFinite(input.lateBySeconds) &&
      input.lateBySeconds > 0
    ) {
      headerAttrs.push(`late_sec=${Math.floor(input.lateBySeconds)}s`);
    }
    if (input.triggerSource) {
      headerAttrs.push(`trigger=${input.triggerSource}`);
    }
    if (
      typeof input.clientClockOffsetMs === "number" &&
      Number.isFinite(input.clientClockOffsetMs) &&
      Math.abs(input.clientClockOffsetMs) >= 1_000
    ) {
      headerAttrs.push(`clock_offset_ms=${Math.round(input.clientClockOffsetMs)}`);
    }
    const header = `[AKAGI-TIMER ${headerAttrs.join(" ")}]`;
    const noticeBlock =
      this.notices.length > 0
        ? `${this.notices.map((n) => `[AKAGI-NOTICE ${n.createdAt}] ${n.text}`).join("\n")}\n\n`
        : "";
    const fullContent = `${header}\n${noticeBlock}${input.prompt}`;

    await this.acpEngine.sendMessage({
      conversationId: canonicalRoomId,
      content: fullContent,
    });

    // Clear notices now that Akagi has received them
    if (this.notices.length > 0) {
      this.notices = [];
      this.schedulePersistNotices();
    }

    this.deliveredKeys.set(input.deliveryKey, nowIso);
    this.pruneDeliveredKeys();
    this.schedulePersistDeliveredKeys();

    this.recentDeliveriesByRoom.set(canonicalRoomId, {
      timerId: input.timerId,
      deliveryKey: input.deliveryKey,
      deliveredAtMs: this.now(),
    });

    if (this.onRoomTouchedFn) {
      await this.onRoomTouchedFn(input.roomId).catch(() => undefined);
    }

    return {
      status: "delivered",
      duplicate: false,
      deliveredAt: nowIso,
      deliveredToRoomId: canonicalRoomId,
    };
  }

  public async flush(): Promise<void> {
    await this.writeChain;
  }

  public close(): void {
    this.unsubscribeTurnError?.();
    this.unsubscribeTurnError = null;
    for (const waiter of this.pendingAckWaiters.values()) {
      clearTimeout(waiter.timer);
      waiter.resolve();
    }
    this.pendingAckWaiters.clear();
    this.resolveAllListWaiters();
  }

  private async emitReactiveQuotaInterruption(
    timerId: string,
    deliveryKey: string,
    roomId: string,
    errorMessage: string,
  ): Promise<void> {
    let resetAt: string | null = null;
    if (this.agyCli) {
      try {
        const snapshot = await this.agyCli.getQuota(true);
        const cooldown = evaluateFiveHourQuotaCooldown(
          snapshot,
          this.acpEngine.getLastModel(roomId),
          this.now(),
        );
        resetAt = cooldown.resetAt;
      } catch {
        // Ignore quota probe error
      }
    }
    const event: AkagiTimerInterruptedEvent = {
      timerId,
      deliveryKey,
      reason: "quota_5h_cooldown",
      resetAt,
      message: errorMessage,
    };
    for (const listener of this.interruptedListeners) {
      try {
        listener(event);
      } catch {
        // Isolate listener failures
      }
    }
  }

  private async recordOrDeliverMissingRoomNotice(
    deadRoomId: string,
    noticeText: string,
  ): Promise<boolean> {
    const fallbackRoomId = await this.getFallbackRoomIdFn?.().catch(() => null);
    if (fallbackRoomId && fallbackRoomId !== deadRoomId) {
      const state = await this.acpEngine.ensureRoomSession(
        fallbackRoomId,
        this.akagiHomeDir,
      );
      const fallbackCanonical =
        this.acpEngine.resolveConversationId(fallbackRoomId) ?? fallbackRoomId;
      if (state === "ready" && !this.acpEngine.isForegroundBusy(fallbackCanonical)) {
        try {
          await this.acpEngine.sendMessage({
            conversationId: fallbackCanonical,
            content: `[AKAGI-NOTICE ${new Date(this.now()).toISOString()}]\n${noticeText}`,
          });
          return true;
        } catch {
          // Fall through and store notice for next turn
        }
      }
    }
    this.notices.push({
      id: crypto.randomUUID(),
      createdAt: new Date(this.now()).toISOString(),
      text: noticeText,
    });
    if (this.notices.length > 20) {
      this.notices = this.notices.slice(-20);
    }
    await this.persistNotices();
    return false;
  }

  private waitForAck(opId: string, trigger: () => void): Promise<boolean> {
    return new Promise<boolean>((resolve) => {
      let settled = false;
      const done = (acked: boolean) => {
        if (settled) return;
        settled = true;
        const entry = this.pendingAckWaiters.get(opId);
        if (entry) {
          clearTimeout(entry.timer);
          this.pendingAckWaiters.delete(opId);
        }
        resolve(acked);
      };
      const timer = setTimeout(() => done(false), this.ackTimeoutMs);
      timer.unref();
      this.pendingAckWaiters.set(opId, {
        resolve: () => done(true),
        timer,
      });
      trigger();
    });
  }

  private waitForListSync(trigger: () => void): Promise<void> {
    return new Promise<void>((resolve) => {
      let settled = false;
      const entry = {
        resolve: () => {
          if (settled) return;
          settled = true;
          clearTimeout(entry.timer);
          this.pendingListWaiters.delete(entry);
          resolve();
        },
        timer: setTimeout(() => {
          if (settled) return;
          settled = true;
          this.pendingListWaiters.delete(entry);
          resolve();
        }, this.listRefreshTimeoutMs),
      };
      entry.timer.unref();
      this.pendingListWaiters.add(entry);
      trigger();
    });
  }

  private resolveAllListWaiters(): void {
    for (const waiter of Array.from(this.pendingListWaiters)) {
      waiter.resolve();
    }
  }

  private pruneDeliveredKeys(): void {
    const cutoff = this.now() - DELIVERED_KEY_RETENTION_MS;
    for (const [k, iso] of this.deliveredKeys) {
      const ts = Date.parse(iso);
      if (!Number.isFinite(ts) || ts < cutoff) {
        this.deliveredKeys.delete(k);
      }
    }
  }

  private enqueueWrite(fn: () => Promise<void>): Promise<void> {
    const next = this.writeChain.then(fn);
    this.writeChain = next.catch(() => undefined);
    return next;
  }

  private persistOutbox(): Promise<void> {
    const lines = this.outbox.map((op) => JSON.stringify(op)).join("\n");
    const payload = lines.length > 0 ? `${lines}\n` : "";
    return this.enqueueWrite(() => writeFileAtomic(this.outboxPath, payload));
  }

  private persistMirror(): Promise<void> {
    const payload = JSON.stringify(
      {
        version: 1,
        updatedAt: new Date(this.now()).toISOString(),
        timers: this.mirrorTimers,
      },
      null,
      2,
    );
    return this.enqueueWrite(() => writeFileAtomic(this.mirrorPath, `${payload}\n`));
  }

  private schedulePersistDeliveredKeys(): void {
    const entries: Record<string, string> = {};
    for (const [k, v] of this.deliveredKeys) {
      entries[k] = v;
    }
    const payload = JSON.stringify({ version: 1, entries }, null, 2);
    void this.enqueueWrite(() =>
      writeFileAtomic(this.deliveredKeysPath, `${payload}\n`),
    );
  }

  private persistNotices(): Promise<void> {
    const payload = JSON.stringify({ version: 1, notices: this.notices }, null, 2);
    return this.enqueueWrite(() => writeFileAtomic(this.noticesPath, `${payload}\n`));
  }

  private schedulePersistNotices(): void {
    void this.persistNotices();
  }
}
