import crypto from "node:crypto";
import fs from "node:fs/promises";
import path from "node:path";
import { z } from "zod";

export interface PairedDevice {
  readonly deviceId: string;
  readonly deviceName: string;
  readonly platform: "android";
  readonly tokenHash: string;
  readonly createdAt: string;
  lastSeenAt: string;
}

export interface PairingChallenge {
  readonly pin: string;
  readonly expiresAt: number;
}

export interface ExchangeResult {
  readonly deviceId: string;
  readonly accessToken: string;
}

export interface PairingManagerOptions {
  readonly pinTtlMs?: number | undefined;
  readonly maxPinAttempts?: number | undefined;
  readonly storageFilePath?: string | undefined;
}

const DEFAULT_PIN_TTL_MS = 5 * 60 * 1000;
const DEFAULT_MAX_PIN_ATTEMPTS = 5;

const persistedDeviceSchema = z.object({
  deviceId: z.string().min(1),
  deviceName: z.string().min(1),
  platform: z.literal("android"),
  tokenHash: z.string().regex(/^[a-f0-9]{64}$/i),
  createdAt: z.string().min(1),
  lastSeenAt: z.string().min(1),
});

const persistedStoreSchema = z.object({
  version: z.literal(1),
  devices: z.array(persistedDeviceSchema),
});

function sha256Hex(value: string): string {
  return crypto.createHash("sha256").update(value, "utf8").digest("hex");
}

function timingSafeEqualString(a: string, b: string): boolean {
  const bufA = Buffer.from(a, "utf8");
  const bufB = Buffer.from(b, "utf8");
  if (bufA.length !== bufB.length) {
    return false;
  }
  return crypto.timingSafeEqual(bufA, bufB);
}

/**
 * Pairing challenge and SHA-256 device token store with optional atomic JSON persistence.
 */
export class PairingManager {
  private readonly pinTtlMs: number;
  private readonly maxPinAttempts: number;
  private readonly storageFilePath: string | undefined;
  private activeChallenge: PairingChallenge | null = null;
  private failedPinAttempts = 0;
  private readonly devicesByHash = new Map<string, PairedDevice>();
  private writeQueue: Promise<void> = Promise.resolve();
  private lastSeenPersistedAtMs = 0;

  public constructor(optionsOrPinTtlMs?: number | PairingManagerOptions) {
    if (typeof optionsOrPinTtlMs === "number") {
      this.pinTtlMs = optionsOrPinTtlMs;
      this.maxPinAttempts = DEFAULT_MAX_PIN_ATTEMPTS;
      this.storageFilePath = undefined;
    } else if (optionsOrPinTtlMs) {
      this.pinTtlMs = optionsOrPinTtlMs.pinTtlMs ?? DEFAULT_PIN_TTL_MS;
      this.maxPinAttempts = Math.max(1, optionsOrPinTtlMs.maxPinAttempts ?? DEFAULT_MAX_PIN_ATTEMPTS);
      this.storageFilePath = optionsOrPinTtlMs.storageFilePath;
    } else {
      this.pinTtlMs = DEFAULT_PIN_TTL_MS;
      this.maxPinAttempts = DEFAULT_MAX_PIN_ATTEMPTS;
      this.storageFilePath = undefined;
    }
  }

  public async load(): Promise<void> {
    if (!this.storageFilePath) {
      return;
    }

    let raw: string;
    try {
      raw = await fs.readFile(this.storageFilePath, "utf8");
    } catch (error) {
      if ((error as NodeJS.ErrnoException).code === "ENOENT") {
        return;
      }
      throw error;
    }

    const parsed = persistedStoreSchema.parse(JSON.parse(raw));
    this.devicesByHash.clear();
    for (const device of parsed.devices) {
      this.devicesByHash.set(device.tokenHash, { ...device });
    }
  }

  public async save(): Promise<void> {
    if (!this.storageFilePath) {
      return;
    }

    const targetPath = this.storageFilePath;
    const nextWrite = this.writeQueue.then(async () => {
      await fs.mkdir(path.dirname(targetPath), { recursive: true });
      const payload = JSON.stringify(
        {
          version: 1,
          devices: Array.from(this.devicesByHash.values()),
        },
        null,
        2,
      );
      const tempPath = `${targetPath}.${process.pid}.${crypto.randomUUID()}.tmp`;
      try {
        await fs.writeFile(tempPath, `${payload}\n`, { encoding: "utf8", mode: 0o600 });
        await fs.rename(tempPath, targetPath);
      } catch (error) {
        await fs.rm(tempPath, { force: true }).catch(() => undefined);
        throw error;
      }
    });

    this.writeQueue = nextWrite.catch(() => undefined);
    await nextWrite;
  }

  public async flush(): Promise<void> {
    await this.writeQueue;
  }

  public getOrCreateChallenge(nowMs: number = Date.now()): PairingChallenge {
    if (this.activeChallenge && this.activeChallenge.expiresAt > nowMs) {
      return this.activeChallenge;
    }
    return this.refreshChallenge(nowMs);
  }

  public refreshChallenge(nowMs: number = Date.now()): PairingChallenge {
    const pin = String(crypto.randomInt(0, 1_000_000)).padStart(6, "0");
    this.activeChallenge = {
      pin,
      expiresAt: nowMs + this.pinTtlMs,
    };
    this.failedPinAttempts = 0;
    return this.activeChallenge;
  }

  public buildPairingUri(baseUrl: string, challenge: PairingChallenge): string {
    return `pocketagy://pair?host=${encodeURIComponent(baseUrl)}&pin=${encodeURIComponent(challenge.pin)}`;
  }

  public exchangePin(
    pin: string,
    deviceName: string,
    nowMs: number = Date.now(),
  ): ExchangeResult | null {
    const result = this.exchangePinInternal(pin, deviceName, nowMs);
    if (result && this.storageFilePath) {
      void this.save().catch(() => undefined);
    }
    return result;
  }

  public async exchangePinAndPersist(
    pin: string,
    deviceName: string,
    nowMs: number = Date.now(),
  ): Promise<ExchangeResult | null> {
    const result = this.exchangePinInternal(pin, deviceName, nowMs);
    if (!result) {
      return null;
    }
    await this.save();
    return result;
  }

  public async revokeDevice(deviceId: string): Promise<boolean> {
    let targetHash: string | undefined;
    for (const [tokenHash, device] of this.devicesByHash.entries()) {
      if (device.deviceId === deviceId) {
        targetHash = tokenHash;
        break;
      }
    }
    if (!targetHash) {
      return false;
    }
    this.devicesByHash.delete(targetHash);
    await this.save();
    return true;
  }

  public verifyBearerToken(
    authorizationHeader: string | undefined,
    nowMs: number = Date.now(),
  ): PairedDevice | null {
    if (!authorizationHeader || !authorizationHeader.startsWith("Bearer ")) {
      return null;
    }
    const token = authorizationHeader.slice("Bearer ".length).trim();
    if (!token) {
      return null;
    }
    const device = this.devicesByHash.get(sha256Hex(token));
    if (!device) {
      return null;
    }
    device.lastSeenAt = new Date(nowMs).toISOString();
    if (this.storageFilePath && nowMs - this.lastSeenPersistedAtMs >= 5 * 60_000) {
      this.lastSeenPersistedAtMs = nowMs;
      void this.save().catch(() => undefined);
    }
    return device;
  }

  public listDevices(): readonly Omit<PairedDevice, "tokenHash">[] {
    return Array.from(this.devicesByHash.values()).map(({ tokenHash: _ignored, ...rest }) => rest);
  }

  private exchangePinInternal(
    pin: string,
    deviceName: string,
    nowMs: number,
  ): ExchangeResult | null {
    const challenge = this.activeChallenge;
    if (!challenge || challenge.expiresAt <= nowMs) {
      this.activeChallenge = null;
      this.failedPinAttempts = 0;
      return null;
    }

    if (!timingSafeEqualString(pin.trim(), challenge.pin)) {
      this.failedPinAttempts += 1;
      if (this.failedPinAttempts >= this.maxPinAttempts) {
        this.activeChallenge = null;
        this.failedPinAttempts = 0;
      }
      return null;
    }

    // Single-use PIN: burn immediately on successful exchange
    this.activeChallenge = null;
    this.failedPinAttempts = 0;

    const deviceId = crypto.randomUUID();
    const accessToken = `pagy_${crypto.randomBytes(32).toString("base64url")}`;
    const tokenHash = sha256Hex(accessToken);
    const isoNow = new Date(nowMs).toISOString();

    this.devicesByHash.set(tokenHash, {
      deviceId,
      deviceName: deviceName.trim(),
      platform: "android",
      tokenHash,
      createdAt: isoNow,
      lastSeenAt: isoNow,
    });

    return { deviceId, accessToken };
  }
}
