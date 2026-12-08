import { describe, expect, it } from "vitest";
import { PairingManager } from "../src/auth/pairing.js";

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
});
