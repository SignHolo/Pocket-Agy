import { describe, expect, it, vi } from "vitest";
import {
  AgyCliService,
  humanizeRawModelSlug,
  parseAgyModelsOutput,
  type ExecFileImpl,
} from "../src/services/agyCliService.js";

const SAMPLE_MODELS_OUTPUT = [
  "Fetching available models...",
  "gemini-4-hydrogen-high\tGemini 4 Hydrogen (High)",
  "gemini-4-carbon-high\tGemini 4 Carbon (High)",
  "gemini-pro-orchestrator-neon\tOrchestrator (Neon)",
  "claude-sonnet-5-5-high\tClaude Sonnet 5.5 (High)",
  "",
].join("\n");

const SAMPLE_USAGE_JSON = JSON.stringify({
  conversation_id: "",
  status: "SUCCESS",
  command: {
    name: "usage",
    data: {
      groups: [
        {
          name: "Gemini Models",
          buckets: [
            {
              id: "gemini-weekly",
              name: "Weekly Limit Remaining",
              window: "weekly",
              remaining_fraction: 0.339,
              reset_time: "2026-12-14T10:30:24Z",
            },
            {
              id: "gemini-5h",
              name: "Five Hour Limit Remaining",
              window: "5h",
              remaining_fraction: 0.95,
              reset_time: "2026-12-08T21:09:14Z",
            },
          ],
        },
        {
          name: "Claude and GPT models",
          buckets: [
            {
              id: "3p-weekly",
              name: "Weekly Limit Remaining",
              window: "weekly",
              remaining_fraction: 1,
              reset_time: "1970-01-01T00:00:00Z",
            },
          ],
        },
      ],
    },
  },
});

describe("AgyCliService", () => {
  it("parses agy models output with family/effort/provider metadata, syncs all account models, and respects TTL + forceRefresh", async () => {
    let clock = 1_000;
    const execMock = vi.fn<ExecFileImpl>(async () => ({
      stdout: SAMPLE_MODELS_OUTPUT,
      stderr: "",
    }));

    const service = new AgyCliService({
      execFileImpl: execMock,
      modelsTtlMs: 60_000,
      now: () => clock,
    });

    const models1 = await service.listModels();
    expect(models1).toEqual([
      {
        id: "gemini-4-hydrogen-high",
        displayName: "Gemini 4 Hydrogen (High)",
        family: "Gemini 4 Hydrogen",
        effort: "high",
        provider: "Gemini",
        availableOnLiveAgy2: true,
        availableOnAcp: true,
      },
      {
        id: "gemini-4-carbon-high",
        displayName: "Gemini 4 Carbon (High)",
        family: "Gemini 4 Carbon",
        effort: "high",
        provider: "Gemini",
        availableOnLiveAgy2: true,
        availableOnAcp: true,
      },
      {
        id: "gemini-pro-orchestrator-neon",
        displayName: "Orchestrator (Neon)",
        family: "Orchestrator (Neon)",
        effort: null,
        provider: "Orchestrator",
        availableOnLiveAgy2: true,
        availableOnAcp: true,
      },
      {
        id: "claude-sonnet-5-5-high",
        displayName: "Claude Sonnet 5.5 (High)",
        family: "Claude Sonnet 5.5",
        effort: "high",
        provider: "Claude",
        availableOnLiveAgy2: true,
        availableOnAcp: true,
      },
    ]);
    expect(execMock).toHaveBeenCalledTimes(1);
    expect(execMock).toHaveBeenCalledWith(
      "agy",
      ["models"],
      expect.objectContaining({ shell: false }),
    );

    // Within 60s TTL -> cached
    clock += 30_000;
    const models2 = await service.listModels();
    expect(models2).toEqual(models1);
    expect(execMock).toHaveBeenCalledTimes(1);

    // forceRefresh bypasses cache
    const models3 = await service.listModels(true);
    expect(models3).toEqual(models1);
    expect(execMock).toHaveBeenCalledTimes(2);

    // After TTL expires -> refreshes
    clock += 60_001;
    await service.listModels();
    expect(execMock).toHaveBeenCalledTimes(3);
  });

  it("humanizes raw slug fallbacks and respects observed ACP availability sets", () => {
    expect(humanizeRawModelSlug("gemini-4-neon-xhigh")).toBe("Gemini 4 Neon (XHigh)");
    expect(humanizeRawModelSlug("claude-opus-5-5-medium")).toBe("Claude Opus 5.5 (Medium)");
    expect(humanizeRawModelSlug("models/gpt-5-2-high")).toBe("GPT 5.2 (High)");

    const parsed = parseAgyModelsOutput(
      [
        "custom-fast-low\tcustom-fast-low",
        "gemini-4-neon-high\tGemini 4 Neon (High)",
        "claude-opus-5-5-high\tClaude Opus 5.5 (High)",
      ].join("\n"),
      new Set(["gemini-4-neon-high"]),
    );

    expect(parsed[0]?.displayName).toBe("Custom Fast (Low)");
    expect(parsed[0]?.effort).toBe("low");
    expect(parsed[0]?.availableOnAcp).toBe(false);
    expect(parsed[1]?.availableOnAcp).toBe(true);
    expect(parsed[2]?.availableOnAcp).toBe(false);
  });

  it("parses agy usage --json, converts epoch reset_time to null, and caches with TTL", async () => {
    let clock = 10_000;
    const execMock = vi.fn<ExecFileImpl>(async () => ({
      stdout: SAMPLE_USAGE_JSON,
      stderr: "",
    }));

    const service = new AgyCliService({
      execFileImpl: execMock,
      quotaTtlMs: 30_000,
      now: () => clock,
    });

    const quota1 = await service.getQuota();
    expect(quota1).toEqual({
      fetchedAt: new Date(10_000).toISOString(),
      groups: [
        {
          name: "Gemini Models",
          buckets: [
            {
              id: "gemini-weekly",
              name: "Weekly Limit Remaining",
              window: "weekly",
              remainingFraction: 0.339,
              resetTime: "2026-12-14T10:30:24Z",
            },
            {
              id: "gemini-5h",
              name: "Five Hour Limit Remaining",
              window: "5h",
              remainingFraction: 0.95,
              resetTime: "2026-12-08T21:09:14Z",
            },
          ],
        },
        {
          name: "Claude and GPT models",
          buckets: [
            {
              id: "3p-weekly",
              name: "Weekly Limit Remaining",
              window: "weekly",
              remainingFraction: 1,
              resetTime: null,
            },
          ],
        },
      ],
    });
    expect(execMock).toHaveBeenCalledTimes(1);
    expect(execMock).toHaveBeenCalledWith(
      "agy",
      ["usage", "--json"],
      expect.objectContaining({ shell: false }),
    );

    // Within 30s TTL -> cached
    clock += 15_000;
    const quota2 = await service.getQuota();
    expect(quota2).toEqual(quota1);
    expect(execMock).toHaveBeenCalledTimes(1);

    // Expired -> refreshes
    clock += 20_000;
    const quota3 = await service.getQuota();
    expect(quota3.fetchedAt).toBe(new Date(45_000).toISOString());
    expect(execMock).toHaveBeenCalledTimes(2);

    // forceRefresh -> refreshes immediately
    await service.getQuota(true);
    expect(execMock).toHaveBeenCalledTimes(3);
  });

  it("caches agy --version and returns null if CLI fails", async () => {
    let clock = 1_000;
    const execOk = vi.fn<ExecFileImpl>(async () => ({
      stdout: "1.5.26\n",
      stderr: "",
    }));

    const okService = new AgyCliService({
      execFileImpl: execOk,
      versionTtlMs: 300_000,
      now: () => clock,
    });

    expect(await okService.getAgyVersion()).toBe("1.5.26");
    clock += 10_000;
    expect(await okService.getAgyVersion()).toBe("1.5.26");
    expect(execOk).toHaveBeenCalledTimes(1);

    const failService = new AgyCliService({
      execFileImpl: async () => {
        throw new Error("ENOENT");
      },
    });
    expect(await failService.getAgyVersion()).toBeNull();
  });
});
