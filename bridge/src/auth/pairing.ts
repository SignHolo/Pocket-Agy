import crypto from "node:crypto";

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

const DEFAULT_PIN_TTL_MS = 5 * 60 * 1000;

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
 * In-memory pairing challenge and device token store.
 * Phase 1 adds atomic JSON persistence into ANTIGRAVITY_EXECUTABLE_DATA_DIR/devices.json.
 */
export class PairingManager {
  private activeChallenge: PairingChallenge | null = null;
  private readonly devicesByHash = new Map<string, PairedDevice>();

  public constructor(private readonly pinTtlMs: number = DEFAULT_PIN_TTL_MS) {}

  public getOrCreateChallenge(nowMs: number = Date.now()): PairingChallenge {
    if (this.activeChallenge && this.activeChallenge.expiresAt > nowMs) {
      return this.activeChallenge;
    }
    const pin = String(crypto.randomInt(0, 1_000_000)).padStart(6, "0");
    this.activeChallenge = {
      pin,
      expiresAt: nowMs + this.pinTtlMs,
    };
    return this.activeChallenge;
  }

  public exchangePin(
    pin: string,
    deviceName: string,
    nowMs: number = Date.now(),
  ): ExchangeResult | null {
    const challenge = this.activeChallenge;
    if (!challenge || challenge.expiresAt <= nowMs) {
      this.activeChallenge = null;
      return null;
    }

    if (!timingSafeEqualString(pin.trim(), challenge.pin)) {
      return null;
    }

    // Single-use PIN: burn immediately on successful exchange
    this.activeChallenge = null;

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
    return device;
  }

  public listDevices(): readonly Omit<PairedDevice, "tokenHash">[] {
    return Array.from(this.devicesByHash.values()).map(({ tokenHash: _ignored, ...rest }) => rest);
  }
}
