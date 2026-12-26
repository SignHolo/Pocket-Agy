import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { PairingManager } from "../src/auth/pairing.js";

const tempDirs: string[] = [];

async function makeTempDir(): Promise<string> {
  const dir = await fs.mkdtemp(path.join(os.tmpdir(), "pocket-agy-pairing-"));
  tempDirs.push(dir);
  return dir;
}

afterEach(async () => {
  while (tempDirs.length > 0) {
    const dir = tempDirs.pop();
    if (dir) {
      await fs.rm(dir, { recursive: true, force: true });
    }
  }
});

describe("PairingManager", () => {
  it("issues a 6-digit single-use PIN and mints verifiable Bearer tokens", () => {
    const manager = new PairingManager(60_000);
    const challenge = manager.getOrCreateChallenge(1_000);

    expect(challenge.pin).toMatch(/^\d{6}$/);
    expect(manager.getOrCreateChallenge(2_000).pin).toBe(challenge.pin);

    const exchange = manager.exchangePin(challenge.pin, "Pixel 9 Pro", 3_000);
    expect(exchange).not.toBeNull();
    expect(exchange?.accessToken.startsWith("pagy_")).toBe(true);

    // Reusing the same PIN fails immediately
    expect(manager.exchangePin(challenge.pin, "Replay Device", 4_000)).toBeNull();

    // Valid token verifies cleanly; wrong token fails
    const device = manager.verifyBearerToken(`Bearer ${exchange!.accessToken}`, 5_000);
    expect(device?.deviceName).toBe("Pixel 9 Pro");
    expect(manager.verifyBearerToken("Bearer pagy_invalid", 5_000)).toBeNull();
    expect(manager.verifyBearerToken(undefined, 5_000)).toBeNull();
  });

  it("rejects expired pairing PINs", () => {
    const manager = new PairingManager(1_000);
    const challenge = manager.getOrCreateChallenge(10_000);

    expect(manager.exchangePin(challenge.pin, "Late Device", 11_000)).toBeNull();
  });

  it("burns the active pairing PIN after repeated failed attempts", () => {
    const manager = new PairingManager({ pinTtlMs: 60_000, maxPinAttempts: 3 });
    const challenge = manager.getOrCreateChallenge(10_000);
    const wrongPin = challenge.pin === "000000" ? "111111" : "000000";

    expect(manager.exchangePin(wrongPin, "Guess 1", 10_100)).toBeNull();
    expect(manager.exchangePin(wrongPin, "Guess 2", 10_200)).toBeNull();
    expect(manager.exchangePin(wrongPin, "Guess 3", 10_300)).toBeNull();

    // Even the real PIN is rejected once attempts are exhausted
    expect(manager.exchangePin(challenge.pin, "Real Device", 10_400)).toBeNull();
    expect(manager.getOrCreateChallenge(10_500).expiresAt).toBe(70_500);
  });

  it("supports refreshChallenge and buildPairingUri", () => {
    const manager = new PairingManager({ pinTtlMs: 60_000 });
    const first = manager.getOrCreateChallenge(1_000);
    const refreshed = manager.refreshChallenge(2_000);

    expect(refreshed.pin).toMatch(/^\d{6}$/);
    expect(refreshed.expiresAt).toBe(62_000);

    if (refreshed.pin !== first.pin) {
      expect(manager.exchangePin(first.pin, "Old Pin Device", 3_000)).toBeNull();
    }
    expect(manager.exchangePin(refreshed.pin, "Refreshed Device", 3_000)).not.toBeNull();

    const uri = manager.buildPairingUri("http://192.168.1.6:7842", refreshed);
    expect(uri).toBe(
      `pocketagy://pair?host=${encodeURIComponent("http://192.168.1.6:7842")}&pin=${refreshed.pin}`,
    );
  });

  it("persists SHA-256 hashed devices across fresh instances and ignores ENOENT on load", async () => {
    const dir = await makeTempDir();
    const storageFilePath = path.join(dir, "nested", "devices.json");

    const manager1 = new PairingManager({ pinTtlMs: 60_000, storageFilePath });
    await expect(manager1.load()).resolves.toBeUndefined();

    const challenge = manager1.getOrCreateChallenge(10_000);
    const exchanged = await manager1.exchangePinAndPersist(challenge.pin, "Galaxy S25", 11_000);
    expect(exchanged).not.toBeNull();

    const persistedRaw = await fs.readFile(storageFilePath, "utf8");
    expect(persistedRaw).not.toContain(exchanged!.accessToken);
    expect(persistedRaw).not.toContain(challenge.pin);
    expect(persistedRaw).toContain("tokenHash");

    const manager2 = new PairingManager({ storageFilePath });
    await manager2.load();

    const verified = manager2.verifyBearerToken(`Bearer ${exchanged!.accessToken}`, 12_000);
    expect(verified).not.toBeNull();
    expect(verified?.deviceId).toBe(exchanged!.deviceId);
    expect(verified?.deviceName).toBe("Galaxy S25");

    const listed = manager2.listDevices();
    expect(listed).toHaveLength(1);
    expect(listed[0]?.deviceId).toBe(exchanged!.deviceId);
    expect("tokenHash" in (listed[0] as Record<string, unknown>)).toBe(false);
  });

  it("revokes paired devices and persists removal across reloads", async () => {
    const dir = await makeTempDir();
    const storageFilePath = path.join(dir, "devices.json");

    const manager = new PairingManager({ storageFilePath });
    const c1 = manager.getOrCreateChallenge(1_000);
    const d1 = await manager.exchangePinAndPersist(c1.pin, "Device One", 1_500);
    const c2 = manager.refreshChallenge(2_000);
    const d2 = await manager.exchangePinAndPersist(c2.pin, "Device Two", 2_500);

    expect(d1).not.toBeNull();
    expect(d2).not.toBeNull();

    expect(await manager.revokeDevice("non-existent-id")).toBe(false);
    expect(await manager.revokeDevice(d1!.deviceId)).toBe(true);

    expect(manager.verifyBearerToken(`Bearer ${d1!.accessToken}`, 3_000)).toBeNull();
    expect(manager.verifyBearerToken(`Bearer ${d2!.accessToken}`, 3_000)).not.toBeNull();

    const reloaded = new PairingManager({ storageFilePath });
    await reloaded.load();
    expect(reloaded.verifyBearerToken(`Bearer ${d1!.accessToken}`, 4_000)).toBeNull();
    expect(reloaded.verifyBearerToken(`Bearer ${d2!.accessToken}`, 4_000)?.deviceName).toBe(
      "Device Two",
    );
    expect(reloaded.listDevices()).toHaveLength(1);
  });
});
