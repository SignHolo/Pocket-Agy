import crypto from "node:crypto";
import fs from "node:fs/promises";
import path from "node:path";
import type { AcpEngine } from "../engines/acp/index.js";
import {
  extractCleanUserText,
  foldToolResultSteps,
  readTranscript,
  type TranscriptStep,
} from "../engines/liveAgy2/transcriptReader.js";
import type { AkagiPulseService } from "./akagiPulseService.js";
import type { MessageQueueService } from "./messageQueueService.js";

export interface RawAkagiRoomEntry {
  name?: string | undefined;
  purpose?: string | undefined;
  tone?: string | undefined;
  last_active?: string | undefined;
  brief?: string | undefined;
}

export interface RawAkagiRoomsFile {
  version: number;
  current_room: string | null;
  heartbeat: {
    room_id: string | null;
  };
  rooms: Record<string, RawAkagiRoomEntry>;
}

export interface AkagiRoomInfo {
  readonly id: string;
  readonly conversationId: string;
  readonly name: string;
  readonly purpose: string;
  readonly tone: string;
  readonly lastActive: string | null;
  readonly brief: string;
}

export interface AkagiRoomsSnapshot {
  readonly version: number;
  readonly currentRoomId: string | null;
  readonly heartbeatRoomId: string | null;
  readonly nextHeartbeatFireAt: string | null;
  readonly rooms: readonly AkagiRoomInfo[];
}

export class AkagiUnsupportedEngineError extends Error {
  public constructor(message: string) {
    super(message);
    this.name = "AkagiUnsupportedEngineError";
  }
}

export class AkagiRoomNotFoundError extends Error {
  public constructor(message: string) {
    super(message);
    this.name = "AkagiRoomNotFoundError";
  }
}

export interface AkagiRoomsServiceOptions {
  readonly akagiHomeDir: string;
  readonly cliBrainDir: string;
  readonly acpEngine: AcpEngine;
  readonly pulseService: AkagiPulseService;
  readonly messageQueue?: MessageQueueService | undefined;
  readonly now?: (() => number) | undefined;
}

const MAX_TAIL_CHARS = 600;
const DEFAULT_TAIL_COUNT = 10;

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

function cleanTailMessage(text: string): string {
  let cleaned = extractCleanUserText(text);
  const metaIdx = cleaned.indexOf("<ADDITIONAL_METADATA>");
  if (metaIdx >= 0) {
    cleaned = cleaned.slice(0, metaIdx);
  }
  cleaned = cleaned.trim();
  if (cleaned.length <= MAX_TAIL_CHARS) {
    return cleaned;
  }
  return `${cleaned.slice(0, MAX_TAIL_CHARS)} ...[cut]`;
}

/**
 * Host-side manager for Akagi's rooms registry (`$AKAGI_HOME/state/rooms.json`),
 * cross-room transcript tailing (`state/last-room-tail.md`), heartbeat hop, and
 * user-initiated Interactive ACP Summon.
 *
 * Runs outside Akagi's sandbox so Akagi can trigger hops safely via localhost HTTP.
 */
export class AkagiRoomsService {
  private readonly akagiHomeDir: string;
  private readonly stateDir: string;
  private readonly roomsFilePath: string;
  private readonly tailFilePath: string;
  private readonly cliBrainDir: string;
  private readonly acpEngine: AcpEngine;
  private readonly pulseService: AkagiPulseService;
  private readonly messageQueue: MessageQueueService | undefined;
  private readonly now: () => number;
  private readonly listeners = new Set<(snapshot: AkagiRoomsSnapshot) => void>();
  private writeChain: Promise<void> = Promise.resolve();

  public constructor(options: AkagiRoomsServiceOptions) {
    this.akagiHomeDir = options.akagiHomeDir;
    this.stateDir = path.join(options.akagiHomeDir, "state");
    this.roomsFilePath = path.join(this.stateDir, "rooms.json");
    this.tailFilePath = path.join(this.stateDir, "last-room-tail.md");
    this.cliBrainDir = options.cliBrainDir;
    this.acpEngine = options.acpEngine;
    this.pulseService = options.pulseService;
    this.messageQueue = options.messageQueue;
    this.now = options.now ?? (() => Date.now());
  }

  public onRoomsUpdated(listener: (snapshot: AkagiRoomsSnapshot) => void): () => void {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  }

  public async readRawFile(): Promise<RawAkagiRoomsFile> {
    try {
      const raw = await fs.readFile(this.roomsFilePath, "utf8");
      const parsed = JSON.parse(raw) as Partial<RawAkagiRoomsFile>;
      return {
        version: typeof parsed.version === "number" ? parsed.version : 1,
        current_room: typeof parsed.current_room === "string" ? parsed.current_room : null,
        heartbeat: {
          room_id:
            typeof parsed.heartbeat?.room_id === "string"
              ? parsed.heartbeat.room_id
              : null,
        },
        rooms:
          parsed.rooms && typeof parsed.rooms === "object" && !Array.isArray(parsed.rooms)
            ? { ...parsed.rooms }
            : {},
      };
    } catch {
      return {
        version: 1,
        current_room: null,
        heartbeat: { room_id: null },
        rooms: {},
      };
    }
  }

  public async getSnapshot(): Promise<AkagiRoomsSnapshot> {
    const raw = await this.readRawFile();
    return this.toSnapshot(raw);
  }

  public async getCurrentRoomId(): Promise<string | null> {
    const raw = await this.readRawFile();
    return raw.current_room ?? raw.heartbeat.room_id;
  }

  public async getRoomDisplayName(roomId: string): Promise<string | null> {
    const raw = await this.readRawFile();
    const matchedKey = this.findMatchingRoomKey(raw, roomId);
    return matchedKey ? raw.rooms[matchedKey]?.name ?? null : null;
  }

  public async syncRoomName(conversationId: string, name: string): Promise<boolean> {
    const trimmedName = name.trim();
    if (!trimmedName) {
      return false;
    }
    try {
      await fs.access(this.roomsFilePath);
    } catch {
      return false;
    }
    const raw = await this.readRawFile();
    const matchedKey = this.findMatchingRoomKey(raw, conversationId);
    if (!matchedKey) {
      return false;
    }
    if (raw.rooms[matchedKey]?.name === trimmedName) {
      return false;
    }
    await this.mutateRoomsFile((data) => {
      const key = this.findMatchingRoomKey(data, conversationId);
      if (key && data.rooms[key]) {
        data.rooms[key] = { ...data.rooms[key], name: trimmedName };
      }
    });
    return true;
  }

  public async registerRoom(input: {
    readonly id: string;
    readonly name: string;
    readonly purpose?: string | undefined;
    readonly tone?: string | undefined;
  }): Promise<AkagiRoomsSnapshot> {
    const nowIso = new Date(this.now()).toISOString();
    const updated = await this.mutateRoomsFile((data) => {
      const existing = data.rooms[input.id] ?? {};
      data.rooms[input.id] = {
        ...existing,
        name: input.name,
        purpose: input.purpose ?? existing.purpose ?? "",
        tone: input.tone ?? existing.tone ?? "",
        last_active: nowIso,
        brief: existing.brief ?? "",
      };
    });
    return updated;
  }

  public async updateBrief(input: {
    readonly roomId: string;
    readonly text: string;
  }): Promise<AkagiRoomsSnapshot> {
    const nowIso = new Date(this.now()).toISOString();
    return this.mutateRoomsFile((data) => {
      const existing = data.rooms[input.roomId] ?? { name: input.roomId };
      data.rooms[input.roomId] = {
        ...existing,
        name: existing.name ?? input.roomId,
        brief: input.text,
        last_active: nowIso,
      };
    });
  }

  public async touchRoomActive(roomId: string): Promise<void> {
    try {
      await fs.access(this.roomsFilePath);
    } catch {
      return;
    }
    const raw = await this.readRawFile();
    if (!this.findMatchingRoomKey(raw, roomId)) {
      return;
    }
    const nowIso = new Date(this.now()).toISOString();
    await this.mutateRoomsFile((data) => {
      const key = this.findMatchingRoomKey(data, roomId);
      if (key && data.rooms[key]) {
        data.rooms[key] = { ...data.rooms[key], last_active: nowIso };
      }
    });
  }

  public async writeTail(
    roomId: string,
    count: number = DEFAULT_TAIL_COUNT,
    roomName?: string,
  ): Promise<{ readonly messageCount: number; readonly tailPath: string }> {
    const clampedN = Math.max(1, Math.min(50, Math.round(count)));
    const steps = await this.loadRoomSteps(roomId);
    const messages: Array<{ readonly createdAt: string; readonly who: string; readonly body: string }> = [];

    for (const step of steps) {
      if (step.role !== "user" && step.role !== "assistant") {
        continue;
      }
      if (!step.content) {
        continue;
      }
      const body = cleanTailMessage(step.content);
      if (!body) {
        continue;
      }
      messages.push({
        createdAt: step.createdAt || "",
        who: step.role === "user" ? "Shine" : "Akagi",
        body,
      });
    }

    const tail = messages.slice(-clampedN);
    const label = roomName ?? (await this.getRoomDisplayName(roomId)) ?? roomId;
    const nowIso = new Date(this.now()).toISOString();
    const lines = [
      `# Last room tail: ${label} (${roomId})`,
      `_written ${nowIso}, last ${tail.length} messages_`,
      "",
    ];
    for (const msg of tail) {
      lines.push(`**${msg.who}** (${msg.createdAt}):`, msg.body, "");
    }

    await this.enqueueWrite(() => writeFileAtomic(this.tailFilePath, lines.join("\n")));
    return {
      messageCount: tail.length,
      tailPath: "state/last-room-tail.md",
    };
  }

  public async hop(input: {
    readonly toRoomId: string;
    readonly fromRoomId?: string | undefined;
    readonly tailCount?: number | undefined;
    readonly dryRun?: boolean | undefined;
  }): Promise<{
    readonly ok: boolean;
    readonly fromRoomId: string | null;
    readonly toRoomId: string;
    readonly tailCount: number;
    readonly queuedTimerMove: boolean;
    readonly nextHeartbeatFireAt: string | null;
    readonly message: string;
    readonly dispatched: boolean;
  }> {
    const currentData = await this.readRawFile();
    const srcId = input.fromRoomId || currentData.current_room || currentData.heartbeat.room_id;
    const n = input.tailCount ?? DEFAULT_TAIL_COUNT;

    // Ensure destination Interactive ACP room exists (unless dry-run)
    if (!input.dryRun) {
      const dstTitle = currentData.rooms[input.toRoomId]?.name;
      const dstReady = await this.acpEngine.ensureRoomSession(
        input.toRoomId,
        this.akagiHomeDir,
        dstTitle,
      );
      if (dstReady !== "ready") {
        throw new AkagiRoomNotFoundError(
          `Target Interactive ACP room '${input.toRoomId}' was not found.`,
        );
      }
    }

    const resolvedSrcId = srcId ? this.resolveCanonicalRoomId(srcId) : null;
    const resolvedDstId = this.resolveCanonicalRoomId(input.toRoomId);

    let writtenTailCount = 0;
    if (!input.dryRun && srcId && resolvedSrcId !== resolvedDstId) {
      const srcName = currentData.rooms[srcId]?.name ?? srcId;
      const tailResult = await this.writeTail(srcId, n, srcName);
      writtenTailCount = tailResult.messageCount;
    }

    const nowIso = new Date(this.now()).toISOString();
    let updatedData = currentData;
    if (!input.dryRun) {
      await this.mutateRoomsFile((data) => {
        if (srcId && data.rooms[srcId]) {
          data.rooms[srcId] = { ...data.rooms[srcId], last_active: nowIso };
        }
        const dstSummary = this.acpEngine.getConversation(input.toRoomId);
        const existingDst = data.rooms[input.toRoomId];
        data.rooms[input.toRoomId] = {
          name: existingDst?.name ?? dstSummary?.title ?? input.toRoomId,
          purpose: existingDst?.purpose ?? "",
          tone: existingDst?.tone ?? "",
          brief: existingDst?.brief ?? "",
          last_active: nowIso,
        };
        data.current_room = input.toRoomId;
        data.heartbeat.room_id = input.toRoomId;
      });
      updatedData = await this.readRawFile();
    }

    let queuedTimerMove = false;
    let nextHeartbeatFireAt = this.pulseService.getNextHeartbeatFireAt();
    if (!input.dryRun) {
      const moveRes = await this.pulseService.enqueueMutation({
        cmd: "timer.move",
        id: "heartbeat",
        roomId: input.toRoomId,
      });
      queuedTimerMove = moveRes.queued;
      const hb = moveRes.timers.find(
        (t) => t.id === "heartbeat" && (t.status === "pending" || t.status === "interrupted"),
      );
      nextHeartbeatFireAt = hb?.fireAt ?? this.pulseService.getNextHeartbeatFireAt();
    }

    const message = this.buildHopMessage({
      data: updatedData,
      srcId,
      dstId: input.toRoomId,
      tailCount: writtenTailCount,
      nextFireAt: nextHeartbeatFireAt,
    });

    let dispatched = false;
    if (!input.dryRun) {
      await this.dispatchToRoom(resolvedDstId, message);
      dispatched = true;
    }

    return {
      ok: true,
      fromRoomId: srcId,
      toRoomId: input.toRoomId,
      tailCount: writtenTailCount,
      queuedTimerMove,
      nextHeartbeatFireAt,
      message,
      dispatched,
    };
  }

  public async summon(input: {
    readonly roomId: string;
    readonly name?: string | undefined;
    readonly tailCount?: number | undefined;
  }): Promise<{
    readonly accepted: boolean;
    readonly roomId: string;
    readonly tailCount: number;
    readonly message: string;
  }> {
    const ready = await this.acpEngine.ensureRoomSession(
      input.roomId,
      this.akagiHomeDir,
      input.name,
    );
    if (ready !== "ready") {
      throw new AkagiUnsupportedEngineError(
        `Summon Akagi requires an Interactive ACP session ('${input.roomId}' is not an ACP session).`,
      );
    }

    const currentData = await this.readRawFile();
    const srcId = currentData.current_room ?? currentData.heartbeat.room_id;
    const n = input.tailCount ?? DEFAULT_TAIL_COUNT;

    const resolvedSrcId = srcId ? this.resolveCanonicalRoomId(srcId) : null;
    const resolvedDstId = this.resolveCanonicalRoomId(input.roomId);

    let tailCount = 0;
    if (srcId && resolvedSrcId !== resolvedDstId) {
      const srcName = currentData.rooms[srcId]?.name ?? srcId;
      const tailRes = await this.writeTail(srcId, n, srcName);
      tailCount = tailRes.messageCount;
    }

    const convTitle = this.acpEngine.getConversation(input.roomId)?.title;
    const roomName = input.name?.trim() || convTitle || input.roomId;
    const nowIso = new Date(this.now()).toISOString();

    await this.mutateRoomsFile((data) => {
      const existing = data.rooms[input.roomId];
      if (!existing) {
        data.rooms[input.roomId] = {
          name: roomName,
          purpose: "",
          tone: "",
          brief: "",
          last_active: nowIso,
        };
      } else {
        data.rooms[input.roomId] = {
          ...existing,
          name: existing.name || roomName,
          last_active: nowIso,
        };
      }
      // Deliberately DO NOT modify data.heartbeat.room_id on summon!
    });

    const updatedData = await this.readRawFile();
    const message = this.buildSummonMessage({
      data: updatedData,
      srcId,
      dstId: input.roomId,
    });

    await this.dispatchToRoom(resolvedDstId, message);

    return {
      accepted: true,
      roomId: input.roomId,
      tailCount,
      message,
    };
  }

  private buildHopMessage(params: {
    readonly data: RawAkagiRoomsFile;
    readonly srcId: string | null;
    readonly dstId: string;
    readonly tailCount: number;
    readonly nextFireAt: string | null;
  }): string {
    const src = params.srcId ? params.data.rooms[params.srcId] : undefined;
    const dst = params.data.rooms[params.dstId];
    const nowIso = new Date(this.now()).toISOString();
    const header = `[AKAGI-HOP from="${src?.name ?? "unknown"}" from_id=${params.srcId ?? "none"} to="${dst?.name ?? params.dstId}" to_id=${params.dstId} at=${nowIso}]`;
    const briefLine = `Brief: ${src?.brief?.trim() || "(no brief written)"}`;
    const tailLine =
      params.tailCount > 0
        ? `Tail: state/last-room-tail.md (last ${params.tailCount} messages of the source room)`
        : "Tail: state/last-room-tail.md";
    const hbLine = params.nextFireAt
      ? `Heartbeat: moved to this room. Next beat at ${params.nextFireAt}.`
      : "Heartbeat: moved to this room. Next beat is not currently armed.";
    return [header, briefLine, tailLine, hbLine].join("\n");
  }

  private buildSummonMessage(params: {
    readonly data: RawAkagiRoomsFile;
    readonly srcId: string | null;
    readonly dstId: string;
  }): string {
    const src = params.srcId ? params.data.rooms[params.srcId] : undefined;
    const dst = params.data.rooms[params.dstId];
    const hbId = params.data.heartbeat.room_id;
    const hbRoom = hbId ? params.data.rooms[hbId] : undefined;
    const nowIso = new Date(this.now()).toISOString();

    const header = `[AKAGI-SUMMON room="${dst?.name ?? params.dstId}" room_id=${params.dstId} at=${nowIso}]`;
    const lastRoomLine = params.srcId
      ? `Last room: "${src?.name ?? params.srcId}" (${params.srcId}), last active ${src?.last_active ?? "unknown"}.`
      : "Last room: none recorded yet.";
    const briefLine = `Brief: ${src?.brief?.trim() || "(no brief written)"}`;
    const tailLine = "Tail: state/last-room-tail.md";
    const hbLine = hbId
      ? `Heartbeat: still in "${hbRoom?.name ?? hbId}" (${hbId}). Decide whether to hop here.`
      : "Heartbeat: not currently assigned to a room. Decide whether to hop here.";
    return [header, lastRoomLine, briefLine, tailLine, hbLine].join("\n");
  }

  private resolveCanonicalRoomId(roomId: string): string {
    return this.acpEngine.resolveConversationId(roomId) ?? roomId;
  }

  private findMatchingRoomKey(
    data: RawAkagiRoomsFile,
    idOrAlias: string,
  ): string | null {
    if (data.rooms[idOrAlias]) {
      return idOrAlias;
    }
    const canonicalId = this.resolveCanonicalRoomId(idOrAlias);
    if (data.rooms[canonicalId]) {
      return canonicalId;
    }
    const acpSessionId = this.acpEngine.getAcpSessionId(canonicalId);
    if (acpSessionId && data.rooms[acpSessionId]) {
      return acpSessionId;
    }
    for (const key of Object.keys(data.rooms)) {
      if (this.acpEngine.resolveConversationId(key) === canonicalId) {
        return key;
      }
    }
    return null;
  }

  private async dispatchToRoom(roomId: string, content: string): Promise<void> {
    const canonicalId = this.resolveCanonicalRoomId(roomId);
    if (this.acpEngine.isForegroundBusy(canonicalId) && this.messageQueue) {
      this.messageQueue.enqueue({
        conversationId: canonicalId,
        content,
        deliveryMode: "queue",
      });
      return;
    }
    await this.acpEngine.sendMessage({
      conversationId: canonicalId,
      content,
    });
  }

  private async loadRoomSteps(roomId: string): Promise<TranscriptStep[]> {
    const canonicalId = this.resolveCanonicalRoomId(roomId);
    if (this.acpEngine.hasSession(canonicalId)) {
      const inMemory = this.acpEngine.getTranscript(canonicalId);
      if (inMemory.length > 0) {
        return inMemory;
      }
    }
    const acpSessionId = this.acpEngine.getAcpSessionId(canonicalId) ?? roomId;
    try {
      const rawSteps = await readTranscript(this.cliBrainDir, acpSessionId);
      return foldToolResultSteps(rawSteps);
    } catch {
      return [];
    }
  }

  private toSnapshot(raw: RawAkagiRoomsFile): AkagiRoomsSnapshot {
    const rooms: AkagiRoomInfo[] = Object.entries(raw.rooms).map(([id, info]) => ({
      id,
      conversationId: this.resolveCanonicalRoomId(id),
      name: info.name ?? id,
      purpose: info.purpose ?? "",
      tone: info.tone ?? "",
      lastActive: info.last_active ?? null,
      brief: info.brief ?? "",
    }));
    rooms.sort((a, b) => (b.lastActive ?? "").localeCompare(a.lastActive ?? ""));
    return {
      version: raw.version,
      currentRoomId: raw.current_room,
      heartbeatRoomId: raw.heartbeat.room_id,
      nextHeartbeatFireAt: this.pulseService.getNextHeartbeatFireAt(),
      rooms,
    };
  }

  private async mutateRoomsFile(
    mutator: (data: RawAkagiRoomsFile) => void,
  ): Promise<AkagiRoomsSnapshot> {
    let snapshot!: AkagiRoomsSnapshot;
    await this.enqueueWrite(async () => {
      const data = await this.readRawFile();
      mutator(data);
      await writeFileAtomic(
        this.roomsFilePath,
        `${JSON.stringify(data, null, 2)}\n`,
      );
      snapshot = this.toSnapshot(data);
    });
    for (const listener of this.listeners) {
      try {
        listener(snapshot);
      } catch {
        // Isolate subscriber errors
      }
    }
    return snapshot;
  }

  private enqueueWrite(fn: () => Promise<void>): Promise<void> {
    const next = this.writeChain.then(fn);
    this.writeChain = next.catch(() => undefined);
    return next;
  }
}
